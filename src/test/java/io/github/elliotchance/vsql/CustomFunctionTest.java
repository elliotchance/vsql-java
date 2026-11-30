package io.github.elliotchance.vsql;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.foreign.Linker;
import java.lang.foreign.ValueLayout;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.OffsetTime;
import java.time.Period;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Custom functions, see VsqlConnection.createFunction. */
class CustomFunctionTest {
    Connection conn;
    VsqlConnection vsql;

    @BeforeEach
    void open() throws SQLException {
        conn = DriverManager.getConnection("jdbc:vsql::memory:");
        vsql = conn.unwrap(VsqlConnection.class);
    }

    @AfterEach
    void close() throws SQLException {
        conn.close();
    }

    /** The value of the first column of the first row of a query. */
    Object query(String sql) throws SQLException {
        try (Statement s = conn.createStatement(); ResultSet rs = s.executeQuery(sql)) {
            rs.next();
            return rs.getObject(1);
        }
    }

    /** The SQLException of a query that fails. */
    SQLException fails(String sql) {
        return assertThrows(SQLException.class, () -> query(sql));
    }

    /**
     * Registers a function from "name(parameters) type", which is a CREATE
     * FUNCTION with that name, parameters and return type.
     */
    void create(String prototype, VsqlFunction function) throws SQLException {
        int depth = 0;
        int close = prototype.indexOf('(');
        do {
            char c = prototype.charAt(close++);
            depth += c == '(' ? 1 : c == ')' ? -1 : 0;
        } while (depth > 0);
        vsql.createFunction("CREATE FUNCTION " + prototype.substring(0, close) + " RETURNS"
                + prototype.substring(close) + " LANGUAGE C NO SQL EXTERNAL", function);
    }

    @Test
    void noPennies() throws SQLException {
        vsql.createFunction("CREATE FUNCTION no_pennies(amount DOUBLE PRECISION) RETURNS DOUBLE PRECISION "
                + "LANGUAGE C NO SQL EXTERNAL", args -> {
            double amount = args.getDouble(1);
            if (args.wasNull()) {
                return null;
            }
            if (amount < 0) {
                throw new SQLException("amount is negative", "22003");
            }
            return Math.round(amount / 0.05) * 0.05;
        });

        assertEquals(1.25, (double) query("VALUES no_pennies(1.23)"), 1e-9);
        assertNull(query("VALUES no_pennies(CAST(NULL AS DOUBLE PRECISION))"));

        SQLException e = fails("VALUES no_pennies(-1)");
        assertEquals("22003", e.getSQLState());
        assertTrue(e.getMessage().contains("amount is negative"), e.getMessage());
        assertEquals("amount is negative", e.getCause().getMessage());
    }

    @Test
    void getters() throws SQLException {
        List<Object> got = new ArrayList<>();
        create("f(a INTEGER, b DOUBLE PRECISION, c REAL, d VARCHAR(10), e VARBINARY(10), "
                + "f NUMERIC(10, 2), g BOOLEAN, h BOOLEAN, i DATE, j TIME(3), k TIME(0) WITH TIME ZONE, "
                + "l TIMESTAMP(6), m TIMESTAMP(0) WITH TIME ZONE, n SMALLINT) INTEGER", args -> {
            got.add(args.size());
            got.add(args.getLong(1));
            got.add(args.getInt(1));
            got.add(args.getShort(14));
            got.add(args.getDouble(2));
            got.add(args.getFloat(3));
            got.add(args.getString(4));
            got.add(args.getBytes(5));
            got.add(args.getBigDecimal(6));
            got.add(args.getBoolean(7));
            got.add(args.getBoolean(8));
            got.add(args.getObject(9, LocalDate.class));
            got.add(args.getObject(10, LocalTime.class));
            got.add(args.getObject(11, OffsetTime.class));
            got.add(args.getObject(12, LocalDateTime.class));
            got.add(args.getObject(13, OffsetDateTime.class));
            got.add(args.wasNull());
            return 0;
        });

        query("VALUES f(12, CAST(1.5 AS DOUBLE PRECISION), CAST(2.5 AS REAL), CAST('hi' AS VARCHAR(10)), "
                + "CAST(X'0102' AS VARBINARY(10)), CAST(123.45 AS NUMERIC(10, 2)), TRUE, FALSE, DATE '2026-11-28', "
                + "CAST(TIME '10:20:30.5' AS TIME(3)), TIME '10:20:30+05:30', TIMESTAMP '2026-11-28 10:20:30.123456', "
                + "TIMESTAMP '2026-11-28 10:20:30-08:00', CAST(7 AS SMALLINT))");

        assertEquals(List.of(14, 12L, 12, (short) 7, 1.5, 2.5f, "hi"), got.subList(0, 7));
        assertArrayEquals(new byte[] {1, 2}, (byte[]) got.get(7));
        assertEquals(List.of(new BigDecimal("123.45"), true, false, LocalDate.of(2026, 11, 28),
                LocalTime.of(10, 20, 30, 500_000_000), OffsetTime.of(10, 20, 30, 0, ZoneOffset.ofHoursMinutes(5, 30)),
                LocalDateTime.of(2026, 11, 28, 10, 20, 30, 123_456_000),
                OffsetDateTime.of(2026, 11, 28, 10, 20, 30, 0, ZoneOffset.ofHours(-8)), false),
                got.subList(8, got.size()));
    }

    @Test
    void getObject() throws SQLException {
        List<Object> got = new ArrayList<>();
        create("f(a INTEGER, b DOUBLE PRECISION, c VARCHAR(10), d VARBINARY(10), e BOOLEAN) INTEGER",
                args -> {
                    got.add(args.getObject(1, Long.class));
                    got.add(args.getObject(1, Integer.class));
                    got.add(args.getObject(1, Short.class));
                    got.add(args.getObject(2, Double.class));
                    got.add(args.getObject(2, Float.class));
                    got.add(args.getObject(2, BigDecimal.class));
                    got.add(args.getObject(3, String.class));
                    got.add(new String(args.getObject(4, byte[].class)));
                    got.add(args.getObject(5, Boolean.class));
                    return 0;
                });

        query("VALUES f(3, CAST(1.5 AS DOUBLE PRECISION), CAST('x' AS VARCHAR(10)), CAST(X'4142' AS VARBINARY(10)), "
                + "TRUE)");

        assertEquals(List.of(3L, 3, (short) 3, 1.5, 1.5f, new BigDecimal("1.5"), "x", "AB", true), got);
    }

    @Test
    void nulls() throws SQLException {
        List<Object> got = new ArrayList<>();
        create("f(a INTEGER) INTEGER", args -> {
            got.add(args.getLong(1));
            got.add(args.getInt(1));
            got.add(args.getShort(1));
            got.add(args.getDouble(1));
            got.add(args.getFloat(1));
            got.add(args.getString(1));
            got.add(args.getBytes(1));
            got.add(args.getBigDecimal(1));
            got.add(args.getBoolean(1));
            got.add(args.wasNull());
            for (Class<?> type : List.of(String.class, byte[].class, BigDecimal.class, Long.class, Integer.class,
                    Short.class, Double.class, Float.class, Boolean.class, LocalDate.class, LocalTime.class,
                    OffsetTime.class, LocalDateTime.class, OffsetDateTime.class)) {
                got.add(args.getObject(1, type));
            }
            return null;
        });

        assertNull(query("VALUES f(CAST(NULL AS INTEGER))"));

        List<Object> expected = new ArrayList<>(List.of(0L, 0, (short) 0, 0.0, 0.0f));
        expected.addAll(java.util.Arrays.asList(null, null, null, false, true));
        expected.addAll(java.util.Collections.nCopies(14, null));
        assertEquals(expected, got);
    }

    @Test
    void longValues() throws SQLException {
        create("f(s VARCHAR(1000), b VARBINARY(1000)) VARCHAR(2000)",
                args -> args.getString(1) + args.getBytes(2).length);

        String s = "é".repeat(300);
        assertEquals(s + "700", query("VALUES f(CAST('" + s + "' AS VARCHAR(1000)), CAST(X'" + "AB".repeat(700)
                + "' AS VARBINARY(1000)))"));
    }

    @Test
    void results() throws SQLException {
        create("big() BIGINT", args -> 1L << 40);
        create("str() VARCHAR(10)", args -> "hello");
        create("nothing() VARCHAR(10)", args -> "");
        create("bin() VARBINARY(10)", args -> new byte[] {1, 2});
        create("bool() BOOLEAN", args -> true);
        // A function without parameters that returns a NUMERIC panics
        // (https://github.com/elliotchance/vsql/issues/1938).
        create("num(x INTEGER) NUMERIC(5, 2)", args -> new BigDecimal("1.25"));
        create("today() DATE", args -> LocalDate.of(2026, 11, 28));
        create("cast_str() INTEGER", args -> "12");
        // DECFLOAT needs a precision (https://github.com/elliotchance/vsql/issues/1946).
        create("df(a INTEGER) DECFLOAT(16)", args -> new BigDecimal("1.25"));

        assertEquals(1L << 40, query("VALUES big()"));
        assertEquals("hello", query("VALUES str()"));
        assertEquals("", query("VALUES nothing()"));
        assertArrayEquals(new byte[] {1, 2}, (byte[]) query("VALUES bin()"));
        assertEquals(true, query("VALUES bool()"));
        assertEquals(new BigDecimal("1.25"), query("VALUES num(1)"));
        assertEquals(java.sql.Date.valueOf("2026-11-28"), query("VALUES today()"));
        assertEquals(12, query("VALUES cast_str()"));
        assertEquals(0, new BigDecimal("1.25").compareTo((BigDecimal) query("VALUES df(1)")));
    }

    @Test
    void badResults() throws SQLException {
        create("obj() INTEGER", args -> new Object());
        create("abc() INTEGER", args -> "abc");

        assertEquals("07006", fails("VALUES obj()").getSQLState());

        // VSQLSetResult fails, so the statement fails with its error.
        SQLException e = fails("VALUES abc()");
        assertEquals("22018", e.getSQLState());
        assertNull(e.getCause());
    }

    @Test
    void argumentErrors() throws SQLException {
        List<String> states = new ArrayList<>();
        create("f(a VARCHAR(10)) INTEGER", args -> {
            for (Runnable r : List.<Runnable>of(
                    () -> catchState(states, () -> args.getString(0)),
                    () -> catchState(states, () -> args.getString(2)),
                    () -> catchState(states, () -> args.getBigDecimal(1)),
                    () -> catchState(states, () -> args.getBoolean(1)),
                    () -> catchState(states, () -> args.getObject(1, null)),
                    () -> catchState(states, () -> args.getObject(1, UUID.class)))) {
                r.run();
            }
            return 0;
        });
        create("g(a BIGINT) INTEGER", args -> {
            catchState(states, () -> args.getInt(1));
            catchState(states, () -> args.getShort(1));
            return 0;
        });

        query("VALUES f(CAST('abc' AS VARCHAR(10)))");
        query("VALUES g(CAST(" + (1L << 40) + " AS BIGINT))");
        query("VALUES g(CAST(-" + (1L << 40) + " AS BIGINT))");

        assertEquals(List.of("07009", "07009", "22018", "22018", "HY009", "22018", "22003", "22003", "22003",
                "22003"), states);
    }

    interface Get {
        Object get() throws SQLException;
    }

    static void catchState(List<String> states, Get get) {
        try {
            get.get();
            states.add("none");
        } catch (SQLException e) {
            states.add(e.getSQLState());
        }
    }

    @Test
    void conversionError() throws SQLException {
        // An argument that can't be converted is an SQLException of the
        // getter, which fails the statement.
        create("f(a VARCHAR(10)) BIGINT", args -> args.getLong(1));
        SQLException e = fails("VALUES f(CAST('abc' AS VARCHAR(10)))");
        assertEquals("22018", e.getSQLState());
        assertInstanceOf(SQLException.class, e.getCause());
    }

    @Test
    void typedArguments() throws SQLException {
        List<Object> got = new ArrayList<>();
        create("f(a SMALLINT, b INTEGER, c BIGINT, d REAL, e DOUBLE PRECISION, f NUMERIC(5, 2), "
                + "g CHAR(2), h VARCHAR(10), i CLOB(10), j BINARY(2), k VARBINARY(10), l BLOB(10), m BOOLEAN, "
                + "n DATE, o TIME(0), p TIME(0) WITH TIME ZONE, q TIMESTAMP(0), r TIMESTAMP(0) WITH TIME ZONE) INTEGER",
                args -> {
                    for (int i = 1; i <= args.size(); i++) {
                        got.add(args.getObject(i));
                    }
                    got.add(args.getString(14));
                    got.add(args.getDate(14));
                    got.add(args.getTime(15));
                    got.add(args.getTimestamp(17));
                    return 0;
                });

        query("VALUES f(CAST(1 AS SMALLINT), 2, CAST(3 AS BIGINT), CAST(1.5 AS REAL), CAST(2.5 AS DOUBLE PRECISION), "
                + "CAST(1.25 AS NUMERIC(5, 2)), 'ab', CAST('cd' AS VARCHAR(10)), CAST('ef' AS CLOB(10)), X'0102', "
                + "CAST(X'03' AS VARBINARY(10)), CAST(X'04' AS BLOB(10)), TRUE, DATE '2026-11-28', TIME '10:20:30', "
                + "TIME '10:20:30+05:30', TIMESTAMP '2026-11-28 10:20:30', TIMESTAMP '2026-11-28 10:20:30-08:00')");

        assertEquals(List.of(1, 2, 3L, 1.5f, 2.5, new BigDecimal("1.25"), "ab", "cd"), got.subList(0, 8));
        assertEquals("ef", ((java.sql.Clob) got.get(8)).getSubString(1, 2));
        assertArrayEquals(new byte[] {1, 2}, (byte[]) got.get(9));
        assertArrayEquals(new byte[] {3}, (byte[]) got.get(10));
        assertArrayEquals(new byte[] {4}, ((java.sql.Blob) got.get(11)).getBytes(1, 1));
        assertEquals(List.of(true, java.sql.Date.valueOf("2026-11-28"), java.sql.Time.valueOf("10:20:30"),
                OffsetTime.of(10, 20, 30, 0, ZoneOffset.ofHoursMinutes(5, 30)),
                java.sql.Timestamp.valueOf("2026-11-28 10:20:30"),
                OffsetDateTime.of(2026, 11, 28, 10, 20, 30, 0, ZoneOffset.ofHours(-8)),
                "2026-11-28", java.sql.Date.valueOf("2026-11-28"), java.sql.Time.valueOf("10:20:30"),
                java.sql.Timestamp.valueOf("2026-11-28 10:20:30")), got.subList(12, got.size()));
    }

    @Test
    void nullOfEachKind() throws SQLException {
        List<Object> got = new ArrayList<>();
        create("f(a REAL, b VARCHAR(10), c VARBINARY(10), d DOUBLE PRECISION) INTEGER", args -> {
            for (int i = 1; i <= args.size(); i++) {
                got.add(args.getObject(i));
            }
            return 0;
        });

        query("VALUES f(CAST(NULL AS REAL), CAST(NULL AS VARCHAR(10)), CAST(NULL AS VARBINARY(10)), "
                + "CAST(NULL AS DOUBLE PRECISION))");

        assertEquals(java.util.Arrays.asList(null, null, null, null), got);
    }

    @Test
    void datetimeResults() throws SQLException {
        // A datetime is converted to the return type, since a string with a
        // UTC offset can't be cast to a DATE, TIME or TIME WITH TIME ZONE.
        OffsetDateTime odt = OffsetDateTime.of(2026, 11, 28, 10, 20, 30, 0, ZoneOffset.ofHours(5));
        LocalDateTime ldt = LocalDateTime.of(2026, 11, 28, 10, 20, 30);
        Object[][] cases = {
            {"DATE", odt, "2026-11-28"},
            {"DATE", ldt, "2026-11-28"},
            {"DATE", java.sql.Timestamp.valueOf(ldt), "2026-11-28"},
            {"DATE", Instant.parse("2026-11-28T10:20:30Z"), "2026-11-28"},
            {"DATE", odt.atZoneSameInstant(ZoneOffset.ofHours(5)), "2026-11-28"},
            {"DATE", new java.util.Date(java.sql.Timestamp.valueOf(ldt).getTime()), "2026-11-28"},
            {"DATE", LocalDate.of(2026, 11, 28), "2026-11-28"},
            {"DATE", "2026-11-28", "2026-11-28"},
            {"TIME", odt, "10:20:30"},
            {"TIME", ldt, "10:20:30"},
            {"TIME", java.sql.Time.valueOf("10:20:30"), "10:20:30"},
            {"TIME", LocalTime.of(10, 20, 30), "10:20:30"},
            {"TIME WITH TIME ZONE", odt, "10:20:30+05:00"},
            {"TIME WITH TIME ZONE", ldt, "10:20:30+00:00"},
            {"TIME WITH TIME ZONE", OffsetTime.of(10, 20, 30, 0, ZoneOffset.ofHours(5)), "10:20:30+05:00"},
            {"TIMESTAMP(0)", LocalDate.of(2026, 11, 28), "2026-11-28 00:00:00"},
            {"TIMESTAMP(0)", java.sql.Date.valueOf("2026-11-28"), "2026-11-28 00:00:00"},
            {"TIMESTAMP(0)", ldt, "2026-11-28 10:20:30"},
            {"TIMESTAMP(0) WITH TIME ZONE", LocalDate.of(2026, 11, 28), "2026-11-28 00:00:00+00:00"},
            {"TIMESTAMP(0) WITH TIME ZONE", odt, "2026-11-28 10:20:30+05:00"},
        };
        for (int i = 0; i < cases.length; i++) {
            Object value = cases[i][1];
            create("d" + i + "(a INTEGER) " + cases[i][0], args -> value);
            try (Statement s = conn.createStatement(); ResultSet rs = s.executeQuery("VALUES d" + i + "(1)")) {
                rs.next();
                assertEquals(cases[i][2], rs.getString(1), cases[i][0] + " " + value);
            }
        }
        create("n(a INTEGER) DATE", args -> null);
        assertNull(query("VALUES n(1)"));
    }

    @Test
    void intervalArguments() throws SQLException {
        List<Object> got = new ArrayList<>();
        create("f(a INTERVAL YEAR TO MONTH, b INTERVAL DAY(2) TO SECOND(3), c INTERVAL MONTH, d INTERVAL HOUR) "
                + "INTEGER", args -> {
                    for (int i = 1; i <= args.size(); i++) {
                        got.add(args.getObject(i));
                    }
                    got.add(args.getString(1));
                    got.add(args.getString(2));
                    got.add(args.getObject(2, Duration.class));
                    return 0;
                });

        query("VALUES f(INTERVAL '1-2' YEAR TO MONTH, INTERVAL '-3 04:05:06.5' DAY TO SECOND(3), "
                + "CAST(NULL AS INTERVAL MONTH), CAST(INTERVAL '26' HOUR AS INTERVAL HOUR))");

        Duration ds = Duration.ofDays(3).plusHours(4).plusMinutes(5).plusSeconds(6).plusMillis(500).negated();
        assertEquals(Arrays.asList(Period.of(1, 2, 0), ds, null, Duration.ofHours(26), "1-02", "-3 04:05:06.500", ds),
                got);
    }

    @Test
    void intervalResults() throws SQLException {
        // A Period or Duration is cast to the fields of the return type.
        Duration ds = Duration.ofDays(3).plusHours(4).plusMinutes(5).plusSeconds(6).plusMillis(500);
        create("ym(a INTEGER) INTERVAL YEAR TO MONTH", args -> Period.of(1, 14, 0));
        create("months(a INTEGER) INTERVAL MONTH", args -> Period.of(-1, -2, 0));
        create("ds(a INTEGER) INTERVAL DAY TO SECOND(1)", args -> ds);
        create("hours() INTERVAL HOUR(3)", args -> ds);
        create("ms(a INTEGER) INTERVAL MINUTE(4) TO SECOND(1)", args -> Duration.ofSeconds(-90, 500_000_000));
        // A string is cast to the return type, and can be a literal.
        create("ym_str(a INTEGER) INTERVAL YEAR TO MONTH", args -> "1-2");
        create("ds_str(a INTEGER) INTERVAL DAY TO SECOND(1)", args -> "INTERVAL '3 04:05:06.5' DAY TO SECOND");
        create("ym_bad(a INTEGER) INTERVAL YEAR TO MONTH", args -> Duration.ofHours(1));
        create("day_bad(a INTEGER) INTERVAL DAY", args -> Period.ofYears(1));
        create("ym_null(a INTEGER) INTERVAL YEAR", args -> null);

        assertEquals(Period.of(2, 2, 0), query("VALUES ym(1)"));
        assertEquals(Period.ofMonths(-14), query("VALUES months(1)"));
        assertEquals(ds, query("VALUES ds(1)"));
        assertEquals(Duration.ofHours(76), query("VALUES hours()"));
        assertEquals(Duration.ofSeconds(-89, -500_000_000), query("VALUES ms(1)"));
        assertEquals(Period.of(1, 2, 0), query("VALUES ym_str(1)"));
        assertEquals(ds, query("VALUES ds_str(1)"));
        assertNull(query("VALUES ym_null(1)"));
        fails("VALUES ym_bad(1)");
        fails("VALUES day_bad(1)");
    }

    @Test
    void largeObjectArguments() throws SQLException {
        // A character string can be passed to a CLOB parameter, and a binary
        // string to a BLOB parameter.
        create("f(c CLOB(10), b BLOB(10)) VARCHAR(20)",
                args -> args.getString(1) + args.getBytes(2).length);

        assertEquals("ab2", query("VALUES f('ab', X'0102')"));
        assertEquals("cd1", query("VALUES f(CAST('cd' AS VARCHAR(10)), CAST(X'03' AS VARBINARY(10)))"));
    }

    @Test
    void notFinite() throws SQLException {
        // NaN and infinity aren't REAL or DOUBLE PRECISION values.
        create("nan(a INTEGER) DOUBLE PRECISION", args -> Double.NaN);
        create("inf(a INTEGER) REAL", args -> Float.POSITIVE_INFINITY);
        create("twice(a DOUBLE PRECISION) DOUBLE PRECISION", args -> args.getDouble(1) * 2);

        assertEquals("22003", fails("VALUES nan(1)").getSQLState());
        assertEquals("22003", fails("VALUES inf(1)").getSQLState());
        try (java.sql.PreparedStatement ps = conn.prepareStatement("VALUES twice(CAST(? AS DOUBLE PRECISION))")) {
            ps.setDouble(1, Double.NEGATIVE_INFINITY);
            assertEquals("22003", assertThrows(SQLException.class, ps::executeQuery).getSQLState());
        }
    }

    @Test
    void noParametersNumeric() {
        // It would crash libvsql (https://github.com/elliotchance/vsql/issues/1938).
        assertEquals("0A000", assertThrows(SQLException.class,
                () -> create("f() NUMERIC(5, 2)", args -> 1)).getSQLState());
        assertEquals("0A000", assertThrows(SQLException.class,
                () -> create("f() DECIMAL", args -> 1)).getSQLState());
    }

    @Test
    void preparedArgument() throws SQLException {
        // A ? argument needs a CAST, since the function's parameter types
        // don't give it a type.
        create("twice(x INTEGER) INTEGER", args -> args.getInt(1) * 2);
        try (java.sql.PreparedStatement p = conn.prepareStatement("VALUES twice(CAST(? AS INTEGER))")) {
            p.setInt(1, 21);
            try (ResultSet rs = p.executeQuery()) {
                rs.next();
                assertEquals(42, rs.getInt(1));
            }
        }
    }

    @Test
    void afterReturn() throws SQLException {
        AtomicReference<VsqlArguments> kept = new AtomicReference<>();
        create("f(a INTEGER) INTEGER", args -> {
            kept.set(args);
            return 0;
        });
        query("VALUES f(1)");

        assertEquals("HY010", assertThrows(SQLException.class, () -> kept.get().getLong(1)).getSQLState());
    }

    @Test
    void exceptions() throws SQLException {
        RuntimeException boom = new RuntimeException("boom");
        create("runtime() INTEGER", args -> {
            throw boom;
        });
        create("no_message() INTEGER", args -> {
            throw new UnsupportedOperationException();
        });
        create("warning() INTEGER", args -> {
            throw new SQLException("a warning", "01000");
        });
        create("no_state() INTEGER", args -> {
            throw new SQLException("no state");
        });

        SQLException e = fails("VALUES runtime()");
        assertEquals("38000", e.getSQLState());
        assertTrue(e.getMessage().contains("boom"), e.getMessage());
        assertSame(boom, e.getCause());

        e = fails("VALUES no_message()");
        assertEquals("38000", e.getSQLState());
        assertTrue(e.getMessage().contains("UnsupportedOperationException"), e.getMessage());

        assertEquals("38000", fails("VALUES warning()").getSQLState());
        assertEquals("38000", fails("VALUES no_state()").getSQLState());

        // The connection still works.
        assertEquals(1, query("VALUES 1"));
    }

    @Test
    void connectionWhileRunning() throws SQLException {
        create("f() INTEGER", args -> query("VALUES 1"));

        SQLException e = fails("VALUES f()");
        assertEquals("38000", e.getSQLState());
        assertInstanceOf(IllegalStateException.class, e.getCause());
    }

    @Test
    void createErrors() throws SQLException {
        create("f(a INTEGER) INTEGER", args -> 0);

        assertEquals("42723", assertThrows(SQLException.class,
                () -> create("f(a INTEGER) INTEGER", args -> 0)).getSQLState());
        String[] invalid = {"f(", "CREATE FUNCTION g() RETURNS INTEGER NO SQL EXTERNAL",
            "CREATE FUNCTION g() RETURNS INTEGER LANGUAGE C EXTERNAL",
            "CREATE FUNCTION g() RETURNS INTEGER LANGUAGE C NO SQL NO SQL EXTERNAL"};
        for (String sql : invalid) {
            assertEquals("42601", assertThrows(SQLException.class, () -> vsql.createFunction(sql, args -> 0))
                    .getSQLState(), sql);
        }
        String[] unsupported = {"CREATE FUNCTION g() RETURNS INTEGER LANGUAGE C CONTAINS SQL EXTERNAL",
            "CREATE FUNCTION g() RETURNS INTEGER LANGUAGE C NO SQL DETERMINISTIC EXTERNAL"};
        for (String sql : unsupported) {
            assertEquals("0A000", assertThrows(SQLException.class, () -> vsql.createFunction(sql, args -> 0))
                    .getSQLState(), sql);
        }
        assertThrows(NullPointerException.class, () -> vsql.createFunction(null, args -> 0));
        assertThrows(NullPointerException.class, () -> create("g() INTEGER", null));

        // The function that failed to be created isn't used.
        assertEquals(0, query("VALUES f(1)"));

        conn.close();
        assertThrows(SQLException.class, () -> create("g() INTEGER", args -> 0));
    }

    @Test
    void characteristics() throws SQLException {
        List<Integer> calls = new ArrayList<>();
        vsql.createFunction("CREATE FUNCTION VSQL.strict(a INTEGER) RETURNS INTEGER NO SQL LANGUAGE C "
                + "RETURNS NULL ON NULL INPUT NOT DETERMINISTIC EXTERNAL NAME strict_c PARAMETER STYLE SQL", args -> {
                    calls.add(args.getInt(1));
                    return args.getInt(1) + 1;
                });

        assertEquals(2, query("VALUES strict(1)"));
        assertNull(query("VALUES strict(CAST(NULL AS INTEGER))"));
        assertEquals(List.of(1), calls);
    }

    @Test
    void perConnection() throws SQLException {
        create("f() INTEGER", args -> 1);
        try (Connection other = DriverManager.getConnection("jdbc:vsql::memory:");
                Statement s = other.createStatement()) {
            assertThrows(SQLException.class, () -> s.executeQuery("VALUES f()"));
        }
    }

    @Test
    void isException() {
        assertFalse(Native.isException(null));
        assertFalse(Native.isException("abc"));
        assertFalse(Native.isException("00000"));
        assertFalse(Native.isException("01000"));
        assertFalse(Native.isException("02000"));
        assertTrue(Native.isException("22003"));
        assertTrue(Native.isException("HY000"));
    }

    @Test
    void upcall() {
        assertThrows(IllegalStateException.class,
                () -> Native.upcall(Linker.nativeLinker(), "nothing", ValueLayout.JAVA_INT));
    }
}
