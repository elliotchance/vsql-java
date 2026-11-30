package io.github.elliotchance.vsql;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import org.junit.jupiter.api.Test;

class PrototypeTest {
    @Test
    void parameters() {
        Prototype p = Prototype.parse("CREATE FUNCTION f(INTEGER, n NUMERIC(5, 2), \"Quoted Name\" DATE, "
                + "date TIME(3) WITH TIME ZONE) RETURNS BOOLEAN LANGUAGE C NO SQL EXTERNAL");
        assertEquals(4, p.parameters());
        assertEquals(Native.SQL_BOOLEAN, p.result().dataType());

        assertEquals(0, Prototype.parse("CREATE FUNCTION f() RETURNS INTEGER").parameters());
        assertEquals(0, Prototype.parse("CREATE FUNCTION f( ) RETURNS INTEGER").parameters());
    }

    @Test
    void result() {
        // The return type ends at the first characteristic, or EXTERNAL.
        String[][] cases = {
            {"RETURNS NUMERIC(5, 2) LANGUAGE C NO SQL EXTERNAL", "NUMERIC 5 2"},
            {"returns time(3) with time zone no sql language c external", "TIME WITH TIME ZONE 3 0"},
            {"RETURNS DOUBLE PRECISION\nCALLED ON NULL INPUT", "DOUBLE PRECISION 0 0"},
            {"RETURNS TIMESTAMP WITHOUT TIME ZONE RETURNS NULL ON NULL INPUT", "TIMESTAMP 0 0"},
            {"RETURNS DATE NOT DETERMINISTIC", "DATE 0 0"},
            {"RETURNS BIGINT DETERMINISTIC", "BIGINT 0 0"},
            {"RETURNS VARCHAR(10) PARAMETER STYLE SQL", "VARCHAR 10 0"},
            {"RETURNS SMALLINT EXTERNAL NAME x", "SMALLINT 0 0"},
            {"RETURNS REAL SPECIFIC s", "REAL 0 0"},
            {"RETURNS DECIMAL CONTAINS SQL", "DECIMAL 0 0"},
            {"RETURNS DECFLOAT(16) READS SQL DATA", "DECFLOAT 16 0"},
            {"RETURNS BOOLEAN MODIFIES SQL DATA", "BOOLEAN 0 0"},
            {"RETURNS INTEGER", "INTEGER 0 0"},
        };
        String[] names = {"NUMERIC", "TIME WITH TIME ZONE", "DOUBLE PRECISION", "TIMESTAMP", "DATE", "BIGINT",
            "VARCHAR", "SMALLINT", "REAL", "DECIMAL", "DECFLOAT", "BOOLEAN", "INTEGER"};
        for (int i = 0; i < cases.length; i++) {
            Column c = Prototype.parse("CREATE FUNCTION f(x INTEGER) " + cases[i][0]).result();
            assertEquals(Prototype.type(names[i]).dataType(), c.dataType(), cases[i][0]);
            assertEquals(cases[i][1], names[i] + " " + c.size() + " " + c.digits(), cases[i][0]);
        }
    }

    @Test
    void everyType() {
        String[] names = {"SMALLINT", "INT", "INTEGER", "BIGINT", "REAL", "DOUBLE PRECISION", "FLOAT", "DECIMAL",
            "NUMERIC", "DECFLOAT", "CHARACTER", "CHAR", "CHARACTER VARYING", "CHAR VARYING", "VARCHAR",
            "CHARACTER LARGE OBJECT", "CHAR LARGE OBJECT", "CLOB", "BINARY", "BINARY VARYING", "VARBINARY",
            "BINARY LARGE OBJECT", "BLOB", "BOOLEAN", "DATE", "TIME", "TIME WITHOUT TIME ZONE", "TIME WITH TIME ZONE",
            "TIMESTAMP", "TIMESTAMP WITHOUT TIME ZONE", "TIMESTAMP WITH TIME ZONE"};
        short[] expected = {Native.SQL_SMALLINT, Native.SQL_INTEGER, Native.SQL_INTEGER, Native.SQL_BIGINT,
            Native.SQL_REAL, Native.SQL_DOUBLE, Native.SQL_DOUBLE, Native.SQL_DECIMAL, Native.SQL_NUMERIC,
            Native.SQL_DECFLOAT, Native.SQL_CHAR, Native.SQL_CHAR, Native.SQL_VARCHAR, Native.SQL_VARCHAR,
            Native.SQL_VARCHAR, Native.SQL_CLOB, Native.SQL_CLOB, Native.SQL_CLOB, Native.SQL_BINARY,
            Native.SQL_VARBINARY, Native.SQL_VARBINARY, Native.SQL_BLOB, Native.SQL_BLOB, Native.SQL_BOOLEAN,
            Native.SQL_TYPE_DATE, Native.SQL_TYPE_TIME, Native.SQL_TYPE_TIME, Native.SQL_TYPE_TIME_WITH_TIMEZONE,
            Native.SQL_TYPE_TIMESTAMP, Native.SQL_TYPE_TIMESTAMP, Native.SQL_TYPE_TIMESTAMP_WITH_TIMEZONE};
        for (int i = 0; i < names.length; i++) {
            assertEquals(expected[i], Prototype.type(names[i].toLowerCase()).dataType(), names[i]);
        }
        assertEquals(10, Prototype.type("varchar ( 10 )").size());
    }

    @Test
    void intervals() {
        short[] types = {Native.SQL_INTERVAL_YEAR, Native.SQL_INTERVAL_MONTH, Native.SQL_INTERVAL_DAY,
            Native.SQL_INTERVAL_HOUR, Native.SQL_INTERVAL_MINUTE, Native.SQL_INTERVAL_SECOND,
            Native.SQL_INTERVAL_YEAR_TO_MONTH, Native.SQL_INTERVAL_DAY_TO_HOUR, Native.SQL_INTERVAL_DAY_TO_MINUTE,
            Native.SQL_INTERVAL_DAY_TO_SECOND, Native.SQL_INTERVAL_HOUR_TO_MINUTE, Native.SQL_INTERVAL_HOUR_TO_SECOND,
            Native.SQL_INTERVAL_MINUTE_TO_SECOND};
        for (short type : types) {
            String name = "interval " + Interval.qualifier(type).toLowerCase();
            assertEquals(type, Prototype.type(name).dataType(), name);
        }
        // The precisions don't change the type.
        assertEquals(Native.SQL_INTERVAL_DAY_TO_SECOND, Prototype.type("INTERVAL DAY(2) TO SECOND(3)").dataType());
        assertEquals(Native.SQL_INTERVAL_SECOND, Prototype.type("INTERVAL SECOND (2, 3)").dataType());
        assertEquals(Native.SQL_INTERVAL_YEAR_TO_MONTH,
                Prototype.parse("CREATE FUNCTION f(x INTERVAL SECOND(2, 3)) RETURNS INTERVAL YEAR(3) TO MONTH "
                        + "LANGUAGE C NO SQL EXTERNAL").result().dataType());
        assertNull(Prototype.type("INTERVAL"));
        assertNull(Prototype.type("INTERVAL YEAR TO DAY"));
    }

    @Test
    void invalid() {
        // libvsql rejects these, so they only have to not fail: an unknown
        // return type is a CHARACTER VARYING.
        for (String s : new String[] {"f", "f(", "f(INTEGER", "f(x) INTEGER", "f(x) RETURNS NOTHING",
            "f(x) RETURNS"}) {
            assertEquals(Native.SQL_VARCHAR, Prototype.parse(s).result().dataType(), s);
        }
    }
}
