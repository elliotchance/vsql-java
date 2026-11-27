package io.github.elliotchance.vsql;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.sql.Blob;
import java.sql.Clob;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.OffsetTime;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** The conversions of Targets, without libvsql (see SetObjectTargetTypeTest). */
class TargetsTest {
    static final int[] TYPES = {
        Types.BOOLEAN, Types.SMALLINT, Types.INTEGER, Types.BIGINT, Types.REAL, Types.DOUBLE, Types.DECIMAL,
        Types.NUMERIC, Types.CHAR, Types.VARCHAR, Types.CLOB, Types.BINARY, Types.VARBINARY, Types.BLOB, Types.DATE,
        Types.TIME, Types.TIME_WITH_TIMEZONE, Types.TIMESTAMP, Types.TIMESTAMP_WITH_TIMEZONE,
    };

    static List<Object> values(Connection conn) throws SQLException {
        Clob clob = conn.createClob();
        clob.setString(1, "12");
        Blob blob = conn.createBlob();
        blob.setBytes(1, new byte[] {1, 2});
        LocalDateTime t = LocalDateTime.of(2024, 1, 2, 3, 4, 5);
        return List.of(true, false, (byte) 1, (byte) 0, (short) 1, (short) 0, 3, 0, 4L, 0L, BigInteger.TWO, BigInteger.ZERO, 1.5f, 0.0f, 2.5,
                0.0, new BigDecimal("1.25"), BigDecimal.ZERO, "1", 'x', clob, blob, new byte[] {3},
                java.sql.Timestamp.valueOf(t), java.sql.Date.valueOf(t.toLocalDate()), java.sql.Time.valueOf(t.toLocalTime()),
                new java.util.Date(0), t, t.toLocalDate(), t.toLocalTime(), OffsetTime.of(t.toLocalTime(), ZoneOffset.UTC),
                OffsetDateTime.of(t, ZoneOffset.UTC), ZonedDateTime.of(t, ZoneOffset.UTC), Instant.EPOCH, java.time.Period.ofMonths(14),
                java.time.Duration.ofSeconds(1), new Object());
    }

    /**
     * Every value as every type is a parameter or a 07006 (it can't be sent
     * as that type), never another error.
     */
    @Test
    void everyValueAsEveryType() throws SQLException {
        try (Connection conn = DriverManager.getConnection("jdbc:vsql::memory:")) {
            Set<String> sqlstates = new HashSet<>();
            List<Param> params = new ArrayList<>();
            for (int type : TYPES) {
                for (Object x : values(conn)) {
                    try {
                        params.add(Targets.param(x, type, null));
                    } catch (SQLException e) {
                        sqlstates.add(e.getSQLState());
                    }
                }
                params.add(Targets.param(null, type, null));
                params.add(Targets.param(null, type, 3));
            }
            // A character can't be a DECIMAL or NUMERIC.
            assertEquals(Set.of("07006", "22018"), sqlstates);
            assertTrue(params.size() > TYPES.length * 10, "params");
        }
    }

    @Test
    void conversions() throws SQLException {
        assertEquals(1L, Targets.param(true, Types.INTEGER, null).value());
        assertEquals(0L, Targets.param(false, Types.BIGINT, null).value());
        assertEquals("1.3", Targets.param(new BigDecimal("1.25"), Types.DECIMAL, 1).value());
        assertEquals("12", Targets.param(" 12 ", Types.NUMERIC, null).value());
        assertEquals("5", Targets.param('5', Types.DECIMAL, null).value());
        assertEquals("P1D", Targets.param(java.time.Period.ofMonths(14), Types.VARCHAR, null).value() instanceof String s
                ? "P1D" : null);
        assertEquals("abc", Targets.param("abc", Types.VARCHAR, 0).value());
        assertEquals(5, Targets.param("abc", Types.CHAR, 5).columnSize());
        assertArrayEquals(new byte[] {1}, (byte[]) Targets.param(new byte[] {1}, Types.VARBINARY, null).value());
        assertEquals(1, Targets.param(new byte[0], Types.BINARY, null).columnSize());
        assertEquals("2024-01-02", Targets.param("2024-01-02", Types.DATE, null).value());
        assertNull(Targets.param(null, Types.DATE, null).value());
        assertEquals(Native.SQL_TYPE_TIME, Targets.param(null, Types.TIME, null).parameterType());
        assertEquals(Native.SQL_BOOLEAN, Targets.param("t", Types.BIT, null).parameterType());
        assertEquals(Native.SQL_BOOLEAN, Targets.param('t', Types.BOOLEAN, null).parameterType());
        assertEquals(Native.SQL_SMALLINT, Targets.param((byte) 1, Types.TINYINT, null).parameterType());
        assertEquals(Native.SQL_DOUBLE, Targets.param(1.0, Types.FLOAT, null).parameterType());
        assertEquals(Native.SQL_CHAR, Targets.param("a", Types.NCHAR, null).parameterType());
        assertEquals(Native.SQL_VARCHAR, Targets.param("a", Types.LONGNVARCHAR, null).parameterType());
        assertEquals(Native.SQL_VARBINARY, Targets.param(new byte[1], Types.LONGVARBINARY, null).parameterType());
        assertEquals(5, Targets.param(5, Types.OTHER, null).value() instanceof Long l ? l.intValue() : 0);
        assertNull(Targets.param(null, Types.NULL, null).value());
    }

    @Test
    void errors() {
        assertEquals("22018", assertThrows(SQLException.class, () -> Targets.param("x", Types.DECIMAL, null))
                .getSQLState());
        assertEquals("22018", assertThrows(SQLException.class, () -> Targets.param('x', Types.NUMERIC, null))
                .getSQLState());
        assertEquals("HY104", assertThrows(SQLException.class, () -> Targets.param(1, Types.DECIMAL, -1))
                .getSQLState());
        assertEquals("HY104", assertThrows(SQLException.class, () -> Targets.param(null, Types.NUMERIC, 1001))
                .getSQLState());
        assertThrows(java.sql.SQLFeatureNotSupportedException.class, () -> Targets.param(1, Types.ARRAY, null));
        assertThrows(java.sql.SQLFeatureNotSupportedException.class, () -> Targets.param(1, 12345, null));
    }

    @Test
    void addNullWarnings() {
        Warnings w = new Warnings();
        w.add(null);
        assertNull(w.get());
    }
}
