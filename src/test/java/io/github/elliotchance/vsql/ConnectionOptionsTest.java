package io.github.elliotchance.vsql;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** vsql's connection options (the SQL_ATTR_VSQL_* connection attributes). */
class ConnectionOptionsTest {
    @TempDir
    Path tmp;

    static void exec(Connection c, String sql) throws SQLException {
        try (Statement s = c.createStatement()) {
            s.execute(sql);
        }
    }

    static int count(Connection c, String table) throws SQLException {
        try (Statement s = c.createStatement(); ResultSet rs = s.executeQuery("SELECT COUNT(*) FROM " + table)) {
            rs.next();
            return rs.getInt(1);
        }
    }

    /** A file database with a table t, created before it's used. */
    String file() throws SQLException {
        String url = "jdbc:vsql:" + tmp.resolve("test.vsql");
        try (Connection c = DriverManager.getConnection(url)) {
            exec(c, "CREATE TABLE t (x INTEGER)");
        }
        return url;
    }

    @Test
    void everyOption() throws SQLException {
        // 0 can be set explicitly.
        try (Connection c = DriverManager.getConnection("jdbc:vsql::memory:;lockTimeout=0;createIndexTimeout=0;"
                + "isolationLevel=READ_COMMITTED;cacheSize=0;pageSize=512;fullFsync=true")) {
            assertEquals(Connection.TRANSACTION_READ_COMMITTED, c.getTransactionIsolation());
            exec(c, "CREATE TABLE t (x INTEGER)");
            exec(c, "INSERT INTO t (x) VALUES (1)");
            exec(c, "CREATE INDEX i ON t (x)");
            assertEquals(1, count(c, "t"));
        }
        try (Connection c = DriverManager.getConnection("jdbc:vsql::memory:;fullFsync=false;pageSize=65535")) {
            exec(c, "CREATE TABLE t (x INTEGER)");
        }
    }

    @Test
    void isolationLevel() throws SQLException {
        // It's also the default isolation level of a transaction, unless
        // transactionIsolation is given.
        try (Connection c = DriverManager.getConnection("jdbc:vsql::memory:;isolationLevel=READ_COMMITTED")) {
            assertEquals(Connection.TRANSACTION_READ_COMMITTED, c.getTransactionIsolation());
        }
        try (Connection c = DriverManager.getConnection(
                "jdbc:vsql::memory:;isolationLevel=READ_COMMITTED;transactionIsolation=SERIALIZABLE")) {
            assertEquals(Connection.TRANSACTION_SERIALIZABLE, c.getTransactionIsolation());
        }
    }

    @Test
    void readUncommitted() throws SQLException {
        // A new file or :memory: can be opened with READ UNCOMMITTED as the
        // default, but nothing can be written. READ UNCOMMITTED is READ ONLY.
        for (String db : List.of(tmp.resolve("new.vsql").toString(), ":memory:")) {
            try (Connection c = DriverManager.getConnection("jdbc:vsql:" + db + ";isolationLevel=READ_UNCOMMITTED")) {
                assertEquals(Connection.TRANSACTION_READ_UNCOMMITTED, c.getTransactionIsolation(), db);
                assertEquals("25006", assertThrows(SQLException.class,
                        () -> exec(c, "CREATE TABLE t (x INTEGER)")).getSQLState(), db);
            }
        }

        // An existing file can be read.
        String url = file();
        try (Connection c = DriverManager.getConnection(url + ";isolationLevel=READ_UNCOMMITTED")) {
            assertEquals(Connection.TRANSACTION_READ_UNCOMMITTED, c.getTransactionIsolation());
            assertEquals(0, count(c, "t"));
            assertEquals("25006", assertThrows(SQLException.class,
                    () -> exec(c, "INSERT INTO t (x) VALUES (1)")).getSQLState());
        }
    }

    @Test
    void lockTimeout() throws SQLException {
        String url = file();
        try (Connection a = DriverManager.getConnection(url + ";autoCommit=false;transactionIsolation=SERIALIZABLE");
                Connection b = DriverManager.getConnection(url + ";lockTimeout=100")) {
            exec(a, "INSERT INTO t (x) VALUES (1)");

            // b waits for a for 100ms (rather than 5 seconds), then fails.
            long start = System.nanoTime();
            SQLException e = assertThrows(SQLException.class, () -> exec(b, "INSERT INTO t (x) VALUES (2)"));
            long elapsed = (System.nanoTime() - start) / 1_000_000;
            assertEquals("40001", e.getSQLState());
            assertTrue(elapsed < 2000, elapsed + "ms");
            a.rollback();
        }
    }

    @Test
    void invalidValues() {
        // vsql checks the ranges.
        for (String setting : List.of("lockTimeout=-1", "createIndexTimeout=-1", "cacheSize=-1", "pageSize=16",
                "pageSize=65536")) {
            assertEquals("HY024", assertThrows(SQLException.class,
                    () -> DriverManager.getConnection("jdbc:vsql::memory:;" + setting)).getSQLState(), setting);
        }
        // The driver checks the others.
        for (String setting : List.of("lockTimeout=abc", "cacheSize=99999999999", "isolationLevel=SOMETIMES",
                "fullFsync=maybe")) {
            assertEquals("08001", assertThrows(SQLException.class,
                    () -> DriverManager.getConnection("jdbc:vsql::memory:;" + setting)).getSQLState(), setting);
        }
    }

    @Test
    void dataSource() throws SQLException {
        VsqlDataSource ds = new VsqlDataSource("jdbc:vsql::memory:");
        assertNull(ds.getLockTimeout());
        assertNull(ds.getCreateIndexTimeout());
        assertNull(ds.getIsolationLevel());
        assertNull(ds.getCacheSize());
        assertNull(ds.getPageSize());
        assertNull(ds.getFullFsync());

        ds.setLockTimeout(0);
        ds.setCreateIndexTimeout(1000);
        ds.setIsolationLevel("SERIALIZABLE");
        ds.setCacheSize(0);
        ds.setPageSize(1024);
        ds.setFullFsync(true);
        assertEquals(0, ds.getLockTimeout());
        assertEquals(1000, ds.getCreateIndexTimeout());
        assertEquals("SERIALIZABLE", ds.getIsolationLevel());
        assertEquals(0, ds.getCacheSize());
        assertEquals(1024, ds.getPageSize());
        assertEquals(true, ds.getFullFsync());
        try (Connection c = ds.getConnection()) {
            assertEquals(Connection.TRANSACTION_SERIALIZABLE, c.getTransactionIsolation());
        }

        ds.setLockTimeout(null);
        ds.setFullFsync(null);
        assertNull(ds.getLockTimeout());
        assertNull(ds.getFullFsync());

        ds.setPageSize(16);
        assertEquals("HY024", assertThrows(SQLException.class, ds::getConnection).getSQLState());
    }
}
