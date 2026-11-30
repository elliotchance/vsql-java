package io.github.elliotchance.vsql;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Virtual tables, see VsqlConnection.createVirtualTable. */
class VirtualTableTest {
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

    /** Each row of a query, as a list of its columns. */
    List<List<Object>> rows(String sql) throws SQLException {
        List<List<Object>> rows = new ArrayList<>();
        try (Statement s = conn.createStatement(); ResultSet rs = s.executeQuery(sql)) {
            int n = rs.getMetaData().getColumnCount();
            while (rs.next()) {
                Object[] row = new Object[n];
                for (int i = 0; i < n; i++) {
                    row[i] = rs.getObject(i + 1);
                }
                rows.add(Arrays.asList(row));
            }
        }
        return rows;
    }

    SQLException fails(String sql) {
        return assertThrows(SQLException.class, () -> rows(sql));
    }

    @Test
    void numbers() throws SQLException {
        vsql.createVirtualTable("CREATE VIRTUAL TABLE numbers (n INTEGER, word VARCHAR(10))", (rows, batch) -> {
            rows.add(1, "one");
            rows.add("2", "two");
            rows.add(3);
            rows.add(null, "none");
            rows.end();
        });

        assertEquals(List.of(List.of(1, "one"), List.of(2, "two"), Arrays.asList(3, null), Arrays.asList(null, "none")),
                rows("SELECT n, word FROM numbers"));
        assertEquals(List.of(List.of(2)), rows("SELECT n FROM numbers WHERE word = 'two'"));
    }

    /** The examples in the README. */
    @Test
    void readme() throws SQLException {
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
        try (Statement s = conn.createStatement()) {
            s.execute("CREATE TABLE products (product_name VARCHAR(50), price DOUBLE PRECISION)");
            s.execute("INSERT INTO products (product_name, price) VALUES ('Coffee', 3.27)");
            s.execute("INSERT INTO products (product_name, price) VALUES ('Tea', NULL)");
        }
        List<List<Object>> totals = rows("SELECT product_name, no_pennies(price) AS total FROM products");
        assertEquals("Coffee", totals.get(0).get(0));
        assertEquals(3.25, (double) totals.get(0).get(1), 1e-9);
        assertEquals(Arrays.asList("Tea", null), totals.get(1));
        assertEquals("22003", fails("VALUES no_pennies(-1)").getSQLState());

        vsql.createFunction("CREATE FUNCTION overtime(worked INTERVAL HOUR TO MINUTE) RETURNS INTERVAL HOUR TO MINUTE "
                + "LANGUAGE C NO SQL RETURNS NULL ON NULL INPUT EXTERNAL", args -> {
            java.time.Duration over = args.getObject(1, java.time.Duration.class).minusHours(8);
            return over.isNegative() ? java.time.Duration.ZERO : over;
        });
        try (Statement s = conn.createStatement();
                ResultSet rs = s.executeQuery("VALUES overtime(INTERVAL '9:30' HOUR TO MINUTE)")) {
            rs.next();
            assertEquals("PT1H30M 1:30", rs.getObject(1) + " " + rs.getString(1));
        }
        assertEquals(List.of(List.of(java.time.Duration.ZERO)),
                rows("VALUES overtime(INTERVAL '7:00' HOUR TO MINUTE)"));

        vsql.createVirtualTable(
                "CREATE VIRTUAL TABLE produce (name VARCHAR(50), price NUMERIC(5, 2), organic BOOLEAN, picked DATE)",
                (rows, batch) -> {
                    rows.add("Apple", "0.42", true, LocalDate.of(2026, 11, 20));
                    rows.add("Banana", "0.28", false, LocalDate.of(2026, 11, 25));
                    rows.add("Avocado", "1.67", true, null);
                    rows.end();
                });
        List<String> lines = new ArrayList<>();
        try (Statement s = conn.createStatement();
                ResultSet rs = s.executeQuery("SELECT name, price, picked FROM produce WHERE organic ORDER BY price")) {
            while (rs.next()) {
                lines.add(rs.getString("name") + " " + rs.getString("price") + " " + rs.getString("picked"));
            }
        }
        assertEquals(List.of("Apple 0.42 2026-11-20", "Avocado 1.67 null"), lines);
    }

    @Test
    void batches() throws SQLException {
        List<Integer> batches = new ArrayList<>();
        vsql.createVirtualTable("CREATE VIRTUAL TABLE t (x INTEGER)", (rows, batch) -> {
            batches.add(batch);
            if (batch < 3) {
                rows.add(batch);
            } else {
                rows.end();
            }
        });

        assertEquals(List.of(List.of(0), List.of(1), List.of(2)), rows("SELECT x FROM t"));
        assertEquals(List.of(List.of(3)), rows("SELECT CAST(COUNT(*) AS INTEGER) FROM t"));
        assertEquals(List.of(0, 1, 2, 3, 0, 1, 2, 3), batches);
    }

    @Test
    void datetimes() throws SQLException {
        // A datetime is converted to the type of its column.
        java.time.OffsetDateTime odt = java.time.OffsetDateTime.of(2026, 11, 28, 10, 20, 30, 0,
                java.time.ZoneOffset.ofHours(5));
        vsql.createVirtualTable("CREATE VIRTUAL TABLE times (d DATE, t TIME, ts TIMESTAMP)", (rows, batch) -> {
            rows.add(odt, odt, LocalDate.of(2026, 11, 28));
            rows.end();
        });

        try (Statement s = conn.createStatement(); ResultSet rs = s.executeQuery("SELECT d, t, ts FROM times")) {
            rs.next();
            assertEquals(List.of("2026-11-28", "10:20:30", "2026-11-28 00:00:00.000000"),
                    List.of(rs.getString(1), rs.getString(2), rs.getString(3)));
        }
    }

    @Test
    void endTwice() throws SQLException {
        vsql.createVirtualTable("CREATE VIRTUAL TABLE t (x INTEGER)", (rows, batch) -> {
            rows.end();
            rows.add(1);
            rows.end();
        });

        assertEquals(List.of(List.of(1)), rows("SELECT x FROM t"));
    }

    @Test
    void badValues() throws SQLException {
        vsql.createVirtualTable("CREATE VIRTUAL TABLE obj (x INTEGER)", (rows, batch) -> rows.add(new Object()));
        vsql.createVirtualTable("CREATE VIRTUAL TABLE abc (x INTEGER)", (rows, batch) -> rows.add("abc"));
        vsql.createVirtualTable("CREATE VIRTUAL TABLE extra (x INTEGER)", (rows, batch) -> rows.add(1, 2));

        assertEquals("07006", fails("SELECT x FROM obj").getSQLState());
        // VSQLSetColumn fails, so the statement fails with its error.
        assertEquals("22018", fails("SELECT x FROM abc").getSQLState());
        assertEquals("07009", fails("SELECT x FROM extra").getSQLState());
    }

    @Test
    void exceptions() throws SQLException {
        RuntimeException boom = new RuntimeException("boom");
        vsql.createVirtualTable("CREATE VIRTUAL TABLE runtime (x INTEGER)", (rows, batch) -> {
            throw boom;
        });
        vsql.createVirtualTable("CREATE VIRTUAL TABLE failing (x INTEGER)", (rows, batch) -> {
            throw new SQLException("no rows", "22012");
        });
        vsql.createVirtualTable("CREATE VIRTUAL TABLE connection (x INTEGER)", (rows, batch) -> rows("VALUES 1"));

        SQLException e = fails("SELECT x FROM runtime");
        assertEquals("38000", e.getSQLState());
        assertSame(boom, e.getCause());

        e = fails("SELECT x FROM failing");
        assertEquals("22012", e.getSQLState());
        assertTrue(e.getMessage().contains("no rows"), e.getMessage());

        e = fails("SELECT x FROM connection");
        assertEquals("38000", e.getSQLState());
        assertInstanceOf(IllegalStateException.class, e.getCause());
    }

    @Test
    void afterReturn() throws SQLException {
        AtomicReference<VsqlRows> kept = new AtomicReference<>();
        vsql.createVirtualTable("CREATE VIRTUAL TABLE t (x INTEGER)", (rows, batch) -> {
            kept.set(rows);
            rows.end();
        });
        rows("SELECT x FROM t");

        assertEquals("HY010", assertThrows(SQLException.class, () -> kept.get().add(1)).getSQLState());
        assertEquals("HY010", assertThrows(SQLException.class, () -> kept.get().end()).getSQLState());
    }

    @Test
    void createErrors() throws SQLException {
        vsql.createVirtualTable("CREATE VIRTUAL TABLE t (x INTEGER)", (rows, batch) -> rows.end());

        assertEquals("42P07", assertThrows(SQLException.class,
                () -> vsql.createVirtualTable("CREATE VIRTUAL TABLE t (x INTEGER)", (rows, batch) -> rows.end()))
                .getSQLState());
        assertEquals("42601", assertThrows(SQLException.class,
                () -> vsql.createVirtualTable("CREATE VIRTUAL TABLE", (rows, batch) -> rows.end())).getSQLState());
        // Only a CREATE VIRTUAL TABLE, without constraints or defaults.
        for (String sql : new String[] {"CREATE TABLE u (x INTEGER)", "CREATE VIRTUAL TABLE u (x INTEGER NOT NULL)",
            "CREATE VIRTUAL TABLE u (x INTEGER DEFAULT 1)"}) {
            assertEquals("42601", assertThrows(SQLException.class,
                    () -> vsql.createVirtualTable(sql, (rows, batch) -> rows.end())).getSQLState(), sql);
        }
        assertEquals("42501", assertThrows(SQLException.class,
                () -> vsql.createVirtualTable("CREATE VIRTUAL TABLE INFORMATION_SCHEMA.t (x INTEGER)",
                        (rows, batch) -> rows.end())).getSQLState());
        assertThrows(NullPointerException.class, () -> vsql.createVirtualTable(null, (rows, batch) -> rows.end()));
        assertThrows(NullPointerException.class, () -> vsql.createVirtualTable("CREATE VIRTUAL TABLE u (x INTEGER)", null));

        conn.close();
        assertThrows(SQLException.class,
                () -> vsql.createVirtualTable("CREATE VIRTUAL TABLE u (x INTEGER)", (rows, batch) -> rows.end()));
    }
}
