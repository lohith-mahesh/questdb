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

package io.questdb.test.griffin.engine.functions.regex;

import io.questdb.cairo.sql.RecordCursor;
import io.questdb.cairo.sql.RecordCursorFactory;
import io.questdb.std.Chars;
import io.questdb.test.AbstractCairoTest;
import org.junit.Assert;
import org.junit.Test;

public class LikeVarcharFunctionFactoryTest extends AbstractCairoTest {

    @Test
    public void testBindVariableConcatIndexed() throws Exception {
        assertMemoryLeak(() -> {
            execute("create table x as (select rnd_varchar('H','E','L','L','O') name from long_sequence(2000))");

            bindVariableService.setStr(0, "H");
            try (RecordCursorFactory factory = select("select * from x where name like '%' || $1 || '%'")) {
                try (RecordCursor cursor = factory.getCursor(sqlExecutionContext)) {
                    println(factory, cursor);
                    Assert.assertNotEquals(-1, sink.toString().indexOf('H'));
                }
            }
        });
    }

    @Test
    public void testBindVariableConcatNamed() throws Exception {
        assertMemoryLeak(() -> {
            execute("create table x as (select rnd_varchar('H','E','L','L','O') name from long_sequence(2000))");

            bindVariableService.setStr("str", "H");
            try (RecordCursorFactory factory = select("select * from x where name like '%' || :str || '%'")) {
                try (RecordCursor cursor = factory.getCursor(sqlExecutionContext)) {
                    println(factory, cursor);
                    Assert.assertNotEquals(-1, sink.toString().indexOf('H'));
                }
            }
        });
    }

    @Test
    public void testEmptyLike() throws Exception {
        assertMemoryLeak(() -> {
            execute(
                    """
                            create table x as (
                            select cast('ABCGE' as varchar) as name from long_sequence(1)
                            union
                            select cast('SBDHDJ' as varchar) as name from long_sequence(1)
                            union
                            select cast('BDGDGGG' as varchar) as name from long_sequence(1)
                            union
                            select cast('AAAAVVV' as varchar) as name from long_sequence(1)
                            )"""
            );

            assertQuery("select * from x where name like ''")
                    .noLeakCheck()
                    .returns("name\n");
        });
    }

    @Test
    public void testInvalidRegex() throws Exception {
        assertMemoryLeak(() -> {
            execute(
                    """
                            create table x as (
                            select cast('ABCGE' as varchar) as name from long_sequence(1)
                            union
                            select cast('SBDHDJ' as varchar) as name from long_sequence(1)
                            union
                            select cast('BDGDGGG' as varchar) as name from long_sequence(1)
                            union
                            select cast('AAAAVVV' as varchar) as name from long_sequence(1)
                            )"""
            );

            assertQuery("select * from x where name like '[][n'")
                    .noLeakCheck()
                    .returns("name\n");
        });
    }

    @Test
    public void testLikeCharacterNoMatch() throws Exception {
        assertMemoryLeak(() -> {
            execute("create table x as (select rnd_varchar() name from long_sequence(2000))");
            try (RecordCursorFactory factory = select("select * from x where name like 'H'")) {
                try (RecordCursor cursor = factory.getCursor(sqlExecutionContext)) {
                    println(factory, cursor);
                    Assert.assertEquals(-1, Chars.indexOf(sink, 'H'));
                }
            }
        });
    }

    @Test
    public void testLikeEscapeAtEndRegConstFunc() throws Exception {
        String createTable = "CREATE TABLE myTable (name varchar)";
        String query = "SELECT * FROM myTable WHERE name LIKE '%docs\\';";
        assertQuery(query)
                .ddl(createTable)
                .fails(5, "found [tok='%docs\\', len=6] LIKE pattern must not end with escape character");
    }

    @Test
    public void testLikeEscapeAtEndRegExpFunc() throws Exception {
        String createTable = "CREATE TABLE myTable (name varchar)";
        String query = "SELECT * FROM myTable WHERE name LIKE '_%docs\\';";
        assertQuery(query)
                .ddl(createTable)
                .fails(6, "found [tok='_%docs\\', len=7] LIKE pattern must not end with escape character");
    }

    @Test
    public void testLikeEscapeOneSlashes() throws Exception {
        String createTable = "CREATE TABLE myTable (name varchar)";
        String insertRow = "INSERT INTO myTable  (name) VALUES ('The path is \\_ignore');";

        String query = "SELECT * FROM myTable WHERE name LIKE 'The path is \\_ignore';";
        String expected1 = "name\n";
        String expected2 = "name\n";

        assertQuery(query)
                .ddl(createTable)
                .mutateWith(insertRow)
                .expectSize()
                .sizeMayVary()
                .returns(expected1, expected2);
    }

    @Test
    public void testLikeEscapeThreeSlashes() throws Exception {
        String createTable = "CREATE TABLE myTable (name varchar)";
        String insertRow = "INSERT INTO myTable  (name) VALUES ('The path is \\_ignore');";

        String query = "SELECT * FROM myTable WHERE name LIKE 'The path is \\\\\\_ignore';";
        String expected1 = "name\n";
        String expected2 = "name\nThe path is \\_ignore\n";

        assertQuery(query)
                .ddl(createTable)
                .mutateWith(insertRow)
                .expectSize()
                .sizeMayVary()
                .returns(expected1, expected2);
    }

    @Test
    public void testLikeEscapeTwoSlashes() throws Exception {
        String createTable = "CREATE TABLE myTable (name varchar)";
        String insertRow = "INSERT INTO myTable  (name) VALUES ('The path is \\_ignore');";

        String query = "SELECT * FROM myTable WHERE name LIKE 'The path is \\\\_ignore';";
        String expected1 = "name\n";
        String expected2 = "name\nThe path is \\_ignore\n";

        assertQuery(query)
                .ddl(createTable)
                .mutateWith(insertRow)
                .expectSize()
                .sizeMayVary()
                .returns(expected1, expected2);
    }

    @Test
    public void testLikeNotRealEscape() throws Exception {
        String createTable = "CREATE TABLE myTable (name varchar)";
        String insertRow = "INSERT INTO myTable  (name) VALUES ('\\\\?\\D:\\path');";

        String query = "SELECT * FROM myTable WHERE name LIKE '\\\\\\\\_\\\\%';";
        String expected1 = "name\n";
        String expected2 = "name\n\\\\?\\D:\\path\n";

        assertQuery(query)
                .ddl(createTable)
                .mutateWith(insertRow)
                .expectSize()
                .sizeMayVary()
                .returns(expected1, expected2);
    }

    @Test
    public void testLikePercentageAtEnd() throws Exception {
        assertMemoryLeak(() -> {
            execute(
                    """
                            create table x as (
                            select cast('ABCGE' as varchar) as name from long_sequence(1)
                            union
                            select cast('SBDHDJ' as varchar) as name from long_sequence(1)
                            union
                            select cast('BDGDGGG' as varchar) as name from long_sequence(1)
                            union
                            select cast('AAAAVVV' as varchar) as name from long_sequence(1)
                            )"""
            );
            assertQuery("select * from x where name like 'ABC%'")
                    .noLeakCheck()
                    .returns("""
                            name
                            ABCGE
                            """);
        });
    }

    @Test
    public void testLikePercentageAtEndNonAscii() throws Exception {
        assertMemoryLeak(() -> {
            execute(
                    """
                            create table x as (
                            select cast('фу' as varchar) as name from long_sequence(1)
                            union
                            select cast('бар' as varchar) as name from long_sequence(1)
                            union
                            select cast('баз' as varchar) as name from long_sequence(1)
                            )"""
            );
            assertQuery("select * from x where name like 'фу%'")
                    .noLeakCheck()
                    .returns("""
                            name
                            фу
                            """);
        });
    }

    @Test
    public void testLongPatternLike() throws Exception {
        assertMemoryLeak(() -> {
            execute("create table x ( s varchar )");
            execute("insert into x values ( 'foobar' ), ( 'foobarbaz' ), ( 'foobarfoo' ), ( 'bazbarfoo foobarbaz' ), ( 'bazbarfoo foobarbaz bazbarfoo' ), ( null ) ");

            assertLike("s\n", "select * from x where s like '%yyy%'");
            assertLike("s\nfoobar\nfoobarbaz\nfoobarfoo\n", "select * from x where s like 'foobar%'");
            assertLike("s\nfoobarbaz\nbazbarfoo foobarbaz\n", "select * from x where s like '%barbaz'");
            assertLike("s\nfoobar\nfoobarbaz\nfoobarfoo\nbazbarfoo foobarbaz\nbazbarfoo foobarbaz bazbarfoo\n", "select * from x where s like '%f%'");
            assertLike("s\nfoobar\nfoobarbaz\nfoobarfoo\nbazbarfoo foobarbaz\nbazbarfoo foobarbaz bazbarfoo\n", "select * from x where s like '%o%'");
            assertLike("s\nfoobar\nfoobarbaz\nfoobarfoo\nbazbarfoo foobarbaz\nbazbarfoo foobarbaz bazbarfoo\n", "select * from x where s like '%ob%'");
            assertLike("s\nfoobar\nfoobarbaz\nfoobarfoo\nbazbarfoo foobarbaz\nbazbarfoo foobarbaz bazbarfoo\n", "select * from x where s like '%foo%'");
            assertLike("s\nfoobar\nfoobarbaz\nfoobarfoo\nbazbarfoo foobarbaz\nbazbarfoo foobarbaz bazbarfoo\n", "select * from x where s like '%foobar%'");
            assertLike("s\nfoobarbaz\nbazbarfoo foobarbaz\nbazbarfoo foobarbaz bazbarfoo\n", "select * from x where s like '%foobarb%'");
            assertLike("s\nfoobarbaz\nbazbarfoo foobarbaz\nbazbarfoo foobarbaz bazbarfoo\n", "select * from x where s like '%foobarba%'");
            assertLike("s\nfoobarbaz\nbazbarfoo foobarbaz\nbazbarfoo foobarbaz bazbarfoo\n", "select * from x where s like '%foobarbaz%'");
            assertLike("s\n", "select * from x where s like 'foofoofoo%'");
            assertLike("s\n", "select * from x where s like '%foofoofoo'");
            assertLike("s\n", "select * from x where s like '%foofoofoo%'");
        });
    }

    @Test
    public void testLongPatternLikeNonAscii() throws Exception {
        assertMemoryLeak(() -> {
            execute("create table x ( s varchar )");
            execute("insert into x values ( 'фубар' ), ( 'фубарбаз' ), ( 'фубарфу' ), ( 'базбарфу фубарбаз' ), ( 'базбарфу фубарбаз базбарфу' ), ( null ) ");

            assertLike("s\nфубар\nфубарбаз\nфубарфу\n", "select * from x where s like 'фубар%'");
            assertLike("s\nфубарбаз\nбазбарфу фубарбаз\n", "select * from x where s like '%барбаз'");
            assertLike("s\nфубар\nфубарбаз\nфубарфу\nбазбарфу фубарбаз\nбазбарфу фубарбаз базбарфу\n", "select * from x where s like '%ф%'");
            assertLike("s\nфубар\nфубарбаз\nфубарфу\nбазбарфу фубарбаз\nбазбарфу фубарбаз базбарфу\n", "select * from x where s like '%фу%'");
            assertLike("s\nфубар\nфубарбаз\nфубарфу\nбазбарфу фубарбаз\nбазбарфу фубарбаз базбарфу\n", "select * from x where s like '%фуб%'");
            assertLike("s\nфубар\nфубарбаз\nфубарфу\nбазбарфу фубарбаз\nбазбарфу фубарбаз базбарфу\n", "select * from x where s like '%фуба%'");
            assertLike("s\nфубар\nфубарбаз\nфубарфу\nбазбарфу фубарбаз\nбазбарфу фубарбаз базбарфу\n", "select * from x where s like '%фубар%'");
            assertLike("s\nфубарбаз\nбазбарфу фубарбаз\nбазбарфу фубарбаз базбарфу\n", "select * from x where s like '%фубарба%'");
            assertLike("s\nфубарбаз\nбазбарфу фубарбаз\nбазбарфу фубарбаз базбарфу\n", "select * from x where s like '%фубарбаз%'");
            assertLike("s\n", "select * from x where s like 'фуфуфу%'");
            assertLike("s\n", "select * from x where s like '%фуфуфу'");
            assertLike("s\n", "select * from x where s like '%фуфуфу%'");
        });
    }

    @Test
    public void testColumnPattern() throws Exception {
        assertMemoryLeak(() -> {
            execute("create table x (id int, name varchar, pattern varchar)");
            execute("""
                    insert into x values (1, 'abc', 'a%'), (2, 'abc', 'b%'),
                    (3, 'a😂c', 'a_c'), (4, 'a%z', 'a\\%z'),
                    (5, null, '%'), (6, 'abc', null), (7, '', ''),
                    (8, 'ABC', 'abc'), (9, 'abcabc', '%bc%bc')
                    """);
            assertQuery("select id from x where name like pattern order by id")
                    .noLeakCheck()
                    .returns("id\n1\n3\n4\n9\n");
        });
    }

    @Test
    public void testWildcardInnerJoin() throws Exception {
        assertMemoryLeak(() -> {
            execute("create table logs (id int, msg varchar)");
            execute("insert into logs values (1, 'err:α'), (2, 'warning'), (3, 'err:😂'), (4, null)");
            execute("create table rules (rule_id int, pattern varchar)");
            execute("insert into rules values (1, 'err:%'), (2, '%:_'), (3, 'WARNING'), (4, null), (5, 'err:%')");
            assertQuery("select l.id, r.rule_id from logs l join rules r on l.msg like r.pattern order by l.id, r.rule_id")
                    .noLeakCheck()
                    .returns("id\trule_id\n1\t1\n1\t2\n1\t5\n3\t1\n3\t2\n3\t5\n");
        });
    }

    @Test
    public void testIndexedWildcardInnerJoin() throws Exception {
        assertMemoryLeak(() -> {
            execute("create table logs (id int, msg varchar)");
            execute("""
                    insert into logs values (1, 'she'), (2, 'he'), (3, 'hehe'), (4, '😀'),
                    (5, 'a%z'), (6, null), (7, ''), (8, 'no-match')
                    """);
            execute("create table rules (rule_id int, pattern varchar)");
            execute("insert into rules select (100 + x)::int, concat('unused', x, '%')::varchar from long_sequence(40)");
            execute("""
                    insert into rules values (1, '%she%'), (2, '%he%'), (3, 'he'), (4, '_'),
                    (5, 'a\\%z'), (6, '%he%'), (7, '😀'), (8, ''), (9, null), (10, 'xhe%'),
                    (11, '%'), (12, '%he%he%')
                    """);
            final String sql = "select l.id, r.rule_id from logs l join rules r on l.msg like r.pattern order by l.id, r.rule_id";
            printSql("explain " + sql);
            Assert.assertTrue(sink.toString(), sink.toString().contains("Adaptive Wildcard Join"));
            assertQuery(sql).noLeakCheck().returns("""
                    id	rule_id
                    1	1
                    1	2
                    1	6
                    1	11
                    2	2
                    2	3
                    2	6
                    2	11
                    3	2
                    3	6
                    3	11
                    3	12
                    4	4
                    4	7
                    4	11
                    5	5
                    5	11
                    7	11
                    8	11
                    """);
            // Force a cross product and the scalar LIKE path without a direct RHS column.
            assertSqlCursors(sql.replace("like r.pattern", "like case when r.rule_id > 0 then r.pattern else null end"), sql);
        });
    }

    @Test
    public void testDenseWildcardJoinAndReversedInputs() throws Exception {
        assertMemoryLeak(() -> {
            execute("create table logs (msg varchar)");
            execute("insert into logs values ('abc'), ('ABC'), (null), ('a')");
            execute("create table rules (pattern varchar)");
            execute("insert into rules select 'a%'::varchar from long_sequence(32)");
            for (String from : new String[]{"logs l join rules r", "rules r join logs l"}) {
                assertQuery("select count() from " + from + " on l.msg like r.pattern")
                        .noRandomAccess()
                        .expectSize()
                        .noLeakCheck()
                        .returns("count\n64\n");
            }
        });
    }

    @Test
    public void testNotLikeCharacterMatch() throws Exception {
        assertMemoryLeak(() -> {
            execute("create table x as (select rnd_varchar('H', 'A', 'ZK') name from long_sequence(20))");
            assertQuery("select * from x where not name like 'H'")
                    .noLeakCheck()
                    .returns("""
                            name
                            A
                            ZK
                            ZK
                            ZK
                            ZK
                            A
                            A
                            A
                            ZK
                            A
                            A
                            A
                            A
                            A
                            """);
        });
    }

    @Test
    public void testNotLikeStringMatch() throws Exception {
        assertMemoryLeak(() -> {
            execute("create table x as (select rnd_varchar('KL', 'VK', 'XJ', 'TTT') name from long_sequence(30))");
            assertQuery("select * from x where not name like 'XJ'")
                    .noLeakCheck()
                    .returns("""
                            name
                            KL
                            VK
                            TTT
                            VK
                            TTT
                            TTT
                            KL
                            KL
                            KL
                            TTT
                            VK
                            KL
                            KL
                            VK
                            VK
                            TTT
                            TTT
                            KL
                            VK
                            TTT
                            KL
                            KL
                            TTT
                            KL
                            """);
        });
    }

    @Test
    public void testSimpleLikeNonAscii() throws Exception {
        assertMemoryLeak(() -> {
            execute("create table x ( s varchar ) ");
            execute("insert into x values ( 'ф' ), ( 'фф' ), ( null ) ");

            assertLike("s\nф\n", "select * from x where s like 'ф'");
            assertLike("s\nф\n", "select * from x where s like '_'");
            assertLike("s\nф\nфф\n", "select * from x where s like '%'");
            assertLike("s\nф\nфф\n", "select * from x where s like 'ф%'");
            assertLike("s\nф\nфф\n", "select * from x where s like '%ф'");
            assertLike("s\nф\nфф\n", "select * from x where s like '%ф%'");
            assertLike("s\n", "select * from x where s like 'ы%'");
            assertLike("s\n", "select * from x where s like '%ы'");
        });
    }

    @Test
    public void testSimplePatternLike() throws Exception {
        assertMemoryLeak(() -> {
            execute("create table x ( s varchar ) ");
            execute("insert into x values ( 'v' ), ( 'vv' ), ( null ) ");

            assertLike("s\nv\n", "select * from x where s like 'v'");
            assertLike("s\nv\n", "select * from x where s like '_'");
            assertLike("s\nv\nvv\n", "select * from x where s like '%'");
            assertLike("s\nv\nvv\n", "select * from x where s like 'v%'");
            assertLike("s\nv\nvv\n", "select * from x where s like '%v'");
            assertLike("s\nv\nvv\n", "select * from x where s like '%v%'");
            assertLike("s\n", "select * from x where s like 'w%'");
            assertLike("s\n", "select * from x where s like '%w'");
            assertLike("s\nv\nvv\n", "select * from x where s like '%%'");
            assertLike("s\n", "select * from x where s like '%\\%'");
            assertLike("s\n", "select * from x where s like '\\_'");
        });
    }

    private void assertLike(String expected, String query) throws Exception {
        assertQuery(query)
                .noLeakCheck()
                .returns(expected);
        assertQuery(query.replace("like", "ilike"))
                .noLeakCheck()
                .returns(expected);
    }
}
