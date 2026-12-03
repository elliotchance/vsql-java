package io.github.elliotchance.vsql;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Types;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** A JSON value is its JSON text as a String. */
class JsonTest {
    Connection conn;

    @BeforeEach
    void open() throws SQLException {
        conn = DriverManager.getConnection("jdbc:vsql::memory:");
    }

    @AfterEach
    void close() throws SQLException {
        conn.close();
    }

    @Test
    void values() throws SQLException {
        // The long array is longer than a value that's read in a rowset.
        String array = "[" + "1234567890,".repeat(20) + "0]";
        try (Statement s = conn.createStatement()) {
            s.execute("CREATE TABLE t (id INTEGER, j JSON)");
            s.execute("INSERT INTO t VALUES (1, JSON('{\"a\": [1, 2]}')), (2, JSON('null')), (3, CAST(NULL AS JSON)), "
                    + "(4, JSON('" + array + "'))");
            s.setFetchSize(10);
            try (ResultSet rs = s.executeQuery("SELECT j FROM t ORDER BY id")) {
                assertTrue(rs.next());
                assertEquals("{\"a\":[1,2]}", rs.getObject(1));
                assertEquals("{\"a\":[1,2]}", rs.getString(1));
                assertEquals("{\"a\":[1,2]}", rs.getObject(1, String.class));

                // The JSON null isn't NULL.
                assertTrue(rs.next());
                assertEquals("null", rs.getObject(1));
                assertFalse(rs.wasNull());

                assertTrue(rs.next());
                assertNull(rs.getObject(1));
                assertNull(rs.getString(1));
                assertTrue(rs.wasNull());

                assertTrue(rs.next());
                assertEquals(array, rs.getString(1));
                assertFalse(rs.next());
            }
        }
    }

    @Test
    void metaData() throws SQLException {
        try (Statement s = conn.createStatement()) {
            s.execute("CREATE TABLE t (j JSON)");
            try (ResultSet rs = s.executeQuery("SELECT j FROM t")) {
                ResultSetMetaData md = rs.getMetaData();
                assertEquals(Types.OTHER, md.getColumnType(1));
                assertEquals("JSON", md.getColumnTypeName(1));
                assertEquals(String.class.getName(), md.getColumnClassName(1));
                assertEquals(ResultSetMetaData.columnNullable, md.isNullable(1));
            }
        }
        try (ResultSet rs = conn.getMetaData().getColumns(null, null, "T", "J")) {
            assertTrue(rs.next());
            assertEquals(Types.OTHER, rs.getInt("DATA_TYPE"));
            assertEquals("JSON", rs.getString("TYPE_NAME"));
            assertFalse(rs.next());
        }
    }

    @Test
    void invalid() throws SQLException {
        try (Statement s = conn.createStatement()) {
            SQLException e = assertThrows(SQLException.class, () -> {
                try (ResultSet rs = s.executeQuery("VALUES (JSON('{'))")) {
                    rs.next();
                }
            });
            assertEquals("22032", e.getSQLState());
        }
    }

    @Test
    void types() {
        assertEquals("JSON", new Column("j", Native.SQL_JSON, 5, (short) 0, true).typeName());
        assertEquals(Native.SQL_JSON, Prototype.type("json").dataType());
    }
}
