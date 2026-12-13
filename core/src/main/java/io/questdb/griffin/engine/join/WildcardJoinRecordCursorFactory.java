/*+*****************************************************************************
 *     ___                  _   ____  ____
 *    / _ \ _   _  ___  ___| |_|  _ \| __ )
 *   | | | | | | |/ _ \/ __| __| | | |  _ \
 *   | |_| | |_| |  __/\__ \ |_| |_| | |_) |
 *    \__\_\\__,_|\___||___/\__|____/|____/
 *
 *  Copyright (c) 2014-2019 Appsicle
 *  Copyright (c) 2019-2026 QuestDB
 *
 *  Licensed under the Apache License, Version 2.0 (the "License");
 *  you may not use this file except in compliance with the License.
 *  You may obtain a copy of the License at
 *
 *  http://www.apache.org/licenses/LICENSE-2.0
 *
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 *
 ******************************************************************************/
package io.questdb.griffin.engine.join;

import io.questdb.cairo.CairoException;
import io.questdb.cairo.TableToken;
import io.questdb.cairo.sql.ParquetDecodeHint;
import io.questdb.cairo.sql.Record;
import io.questdb.cairo.sql.RecordCursor;
import io.questdb.cairo.sql.RecordCursorFactory;
import io.questdb.cairo.sql.RecordMetadata;
import io.questdb.cairo.sql.SqlExecutionCircuitBreaker;
import io.questdb.griffin.PlanSink;
import io.questdb.griffin.SqlException;
import io.questdb.griffin.SqlExecutionContext;
import io.questdb.std.IntIntHashMap;
import io.questdb.std.IntList;
import io.questdb.std.LongList;
import io.questdb.std.Misc;
import io.questdb.std.ObjList;
import io.questdb.std.str.Utf8Sequence;

import java.util.BitSet;

/**
 * Finds candidates for a positive VARCHAR LIKE predicate. Each indexed rule contributes one
 * required literal to an Aho-Corasick automaton. The filter above this cursor still verifies
 * every candidate's complete pattern, including its anchors and wildcard positions.
 */
public class WildcardJoinRecordCursorFactory extends AbstractJoinRecordCursorFactory {
    private final WildcardJoinCursor cursor;

    public WildcardJoinRecordCursorFactory(
            RecordMetadata metadata,
            RecordCursorFactory masterFactory,
            RecordCursorFactory slaveFactory,
            int textColumn,
            int patternColumn
    ) {
        super(metadata, null, masterFactory, slaveFactory);
        cursor = new WildcardJoinCursor(masterFactory.getMetadata().getColumnCount(), textColumn, patternColumn);
    }

    @Override
    public boolean followedOrderByAdvice() {
        return masterFactory.followedOrderByAdvice();
    }

    @Override
    public RecordCursor getCursor(SqlExecutionContext executionContext) throws SqlException {
        final RecordCursor master = masterFactory.getCursor(executionContext);
        RecordCursor slave = null;
        try {
            slave = slaveFactory.getCursor(executionContext);
            slave.setParquetDecodeHint(ParquetDecodeHint.SCATTERED);
            cursor.of(master, slave, executionContext.getCircuitBreaker());
            return cursor;
        } catch (Throwable e) {
            Misc.free(slave, e);
            Misc.free(master, e);
            throw e;
        }
    }

    @Override
    public int getScanDirection() {
        return masterFactory.getScanDirection();
    }

    @Override
    public boolean recordCursorSupportsRandomAccess() {
        return false;
    }

    @Override
    public boolean supportsUpdateRowId(TableToken tableToken) {
        return masterFactory.supportsUpdateRowId(tableToken);
    }

    @Override
    public void toPlan(PlanSink sink) {
        sink.type("Adaptive Wildcard Join");
        sink.child(masterFactory);
        sink.child(slaveFactory);
    }

    @Override
    protected void _close() {
        CairoException.rethrowCleanupFailure(closeJoinOwnersBestEffort());
    }

    private static class WildcardJoinCursor extends AbstractJoinCursor {
        private static final int MAX_LITERAL_BYTES = 65_536;
        private static final int MAX_RULES = 4_096;
        private static final int MIN_INDEXED_RULES = 16;
        private final BitSet alwaysCheck = new BitSet();
        private final BitSet candidates = new BitSet();
        private final IntIntHashMap edges = new IntIntHashMap();
        private final ObjList<Node> nodes = new ObjList<>();
        private final int patternColumn;
        private final JoinRecord record;
        private final LongList rowIds = new LongList();
        private final int textColumn;
        private final BitSet visited = new BitSet();
        private SqlExecutionCircuitBreaker circuitBreaker;
        private boolean isIndexReady;
        private boolean isDenseProbe;
        private boolean isIndexed;
        private boolean isMasterPending;
        private Record masterRecord;
        private int nextCandidate;
        private Record slaveRecord;

        private WildcardJoinCursor(int columnSplit, int textColumn, int patternColumn) {
            super(columnSplit);
            this.textColumn = textColumn;
            this.patternColumn = patternColumn;
            record = new JoinRecord(columnSplit);
        }

        @Override
        public void close() {
            clearIndex();
            record.of(null, null);
            masterRecord = null;
            slaveRecord = null;
            circuitBreaker = null;
            super.close();
        }

        @Override
        public Record getRecord() {
            return record;
        }

        @Override
        public boolean hasNext() {
            while (true) {
                circuitBreaker.statefulThrowExceptionIfTrippedOrYield();
                if (isMasterPending) {
                    if (!masterCursor.hasNext()) {
                        return false;
                    }
                    isMasterPending = false;
                    if (!isIndexReady) {
                        buildIndex();
                    }
                    if (isIndexed) {
                        probe(masterRecord.getVarcharA(textColumn));
                    }
                }
                if (isIndexed) {
                    final int candidate = isDenseProbe
                            ? (nextCandidate < rowIds.size() ? nextCandidate : -1)
                            : candidates.nextSetBit(nextCandidate);
                    if (candidate >= 0) {
                        nextCandidate = candidate + 1;
                        slaveCursor.recordAt(slaveRecord, rowIds.getQuick(candidate));
                        return true;
                    }
                } else if (slaveCursor.hasNext()) {
                    return true;
                } else {
                    slaveCursor.toTop();
                }
                isMasterPending = true;
            }
        }

        @Override
        public long preComputedStateSize() {
            return rowIds.size() + nodes.size();
        }

        @Override
        public long size() {
            return -1;
        }

        @Override
        public void toTop() {
            masterCursor.toTop();
            if (!isIndexed) {
                slaveCursor.toTop();
            }
            isMasterPending = true;
        }

        private static int edgeKey(int node, int b) {
            return (node << 8) | b;
        }

        private void buildIndex() {
            isIndexReady = true;
            final long size = slaveCursor.size();
            if ((size >= 0 && size < MIN_INDEXED_RULES) || size > MAX_RULES) {
                return;
            }
            nodes.add(new Node());
            int indexed = 0;
            int literalBytes = 0;
            boolean isTooLarge = false;
            while (slaveCursor.hasNext()) {
                circuitBreaker.statefulThrowExceptionIfTrippedOrYield();
                final int ordinal = rowIds.size();
                if (ordinal >= MAX_RULES) {
                    isTooLarge = true;
                    break;
                }
                rowIds.add(slaveRecord.getRowId());
                final Utf8Sequence pattern = slaveRecord.getVarcharA(patternColumn);
                if (pattern == null || pattern.size() == 0) {
                    continue;
                }
                // Escapes and non-ASCII rules go through the exact matcher without pruning.
                // ASCII literals are safe to find in raw UTF-8 without decoding the text.
                if (!pattern.isAscii() || pattern.size() > MAX_LITERAL_BYTES) {
                    alwaysCheck.set(ordinal);
                    continue;
                }
                int bestStart = 0;
                int bestLength = 0;
                int start = 0;
                boolean hasEscape = false;
                for (int i = 0, n = pattern.size(); i <= n; i++) {
                    if (i == n || pattern.byteAt(i) == '%' || pattern.byteAt(i) == '_') {
                        if (i - start > bestLength) {
                            bestStart = start;
                            bestLength = i - start;
                        }
                        start = i + 1;
                    } else if (pattern.byteAt(i) == '\\') {
                        hasEscape = true;
                        break;
                    }
                }
                if (hasEscape || bestLength == 0) {
                    alwaysCheck.set(ordinal);
                    continue;
                }
                literalBytes += bestLength;
                if (literalBytes > MAX_LITERAL_BYTES) {
                    isTooLarge = true;
                    break;
                }
                int state = 0;
                for (int i = bestStart, end = bestStart + bestLength; i < end; i++) {
                    final int b = pattern.byteAt(i) & 0xff;
                    final int key = edgeKey(state, b);
                    int child = edges.get(key);
                    if (child < 0) {
                        child = nodes.size();
                        edges.put(key, child);
                        final Node parent = nodes.getQuick(state);
                        final Node node = new Node();
                        node.incoming = b;
                        node.nextSibling = parent.firstChild;
                        parent.firstChild = child;
                        nodes.add(node);
                    }
                    state = child;
                }
                final Node leaf = nodes.getQuick(state);
                if (leaf.rules == null) {
                    leaf.rules = new IntList();
                }
                leaf.rules.add(ordinal);
                indexed++;
            }
            if (isTooLarge || indexed < MIN_INDEXED_RULES || indexed <= alwaysCheck.cardinality()) {
                clearIndex();
                slaveCursor.toTop();
                return;
            }
            linkFailures();
            slaveRecord = slaveCursor.getRecordB();
            record.of(masterRecord, slaveRecord);
            isIndexed = true;
        }

        private void clearIndex() {
            alwaysCheck.clear();
            candidates.clear();
            edges.clear();
            nodes.clear();
            rowIds.clear();
            visited.clear();
        }

        private void linkFailures() {
            final IntList queue = new IntList();
            for (int child = nodes.getQuick(0).firstChild; child != 0; child = nodes.getQuick(child).nextSibling) {
                queue.add(child);
            }
            for (int i = 0; i < queue.size(); i++) {
                circuitBreaker.statefulThrowExceptionIfTrippedOrYield();
                final Node parent = nodes.getQuick(queue.getQuick(i));
                for (int child = parent.firstChild; child != 0; child = nodes.getQuick(child).nextSibling) {
                    final Node node = nodes.getQuick(child);
                    node.failure = transition(parent.failure, node.incoming);
                    final Node failure = nodes.getQuick(node.failure);
                    node.output = failure.rules != null ? node.failure : failure.output;
                    queue.add(child);
                }
            }
        }

        private void of(RecordCursor master, RecordCursor slave, SqlExecutionCircuitBreaker breaker) {
            masterCursor = master;
            slaveCursor = slave;
            masterRecord = master.getRecord();
            slaveRecord = slave.getRecord();
            record.of(masterRecord, slaveRecord);
            circuitBreaker = breaker;
            isIndexReady = false;
            isIndexed = false;
            isMasterPending = true;
        }

        private void probe(Utf8Sequence text) {
            candidates.clear();
            nextCandidate = 0;
            isDenseProbe = false;
            if (text == null) {
                return;
            }
            candidates.or(alwaysCheck);
            visited.clear();
            int state = 0;
            int count = alwaysCheck.cardinality();
            for (int i = 0, n = text.size(); i < n; i++) {
                if ((i & 255) == 0) {
                    circuitBreaker.statefulThrowExceptionIfTrippedOrYield();
                }
                state = transition(state, text.byteAt(i) & 0xff);
                Node node = nodes.getQuick(state);
                for (int output = node.rules != null ? state : node.output;
                     output != 0 && !visited.get(output);
                     output = node.output) {
                    visited.set(output);
                    node = nodes.getQuick(output);
                    final IntList rules = node.rules;
                    // When most rules are already candidates, stop probing and evaluate
                    // the exact predicate for all rows instead.
                    count += rules.size();
                    if (count * 4 >= rowIds.size() * 3) {
                        isDenseProbe = true;
                        return;
                    }
                    for (int j = 0, ruleCount = rules.size(); j < ruleCount; j++) {
                        candidates.set(rules.getQuick(j));
                    }
                }
            }
        }

        private int transition(int state, int b) {
            int child = edges.get(edgeKey(state, b));
            while (child < 0 && state != 0) {
                state = nodes.getQuick(state).failure;
                child = edges.get(edgeKey(state, b));
            }
            return child < 0 ? 0 : child;
        }

        private static class Node {
            private int failure;
            private int firstChild;
            private int incoming;
            private int nextSibling;
            private int output;
            private IntList rules;
        }
    }
}
