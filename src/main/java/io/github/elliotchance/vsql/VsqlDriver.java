package io.github.elliotchance.vsql;

import java.sql.Connection;
import java.sql.Driver;
import java.sql.DriverManager;
import java.sql.DriverPropertyInfo;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.util.Properties;
import java.util.logging.Logger;

/**
 * The vsql JDBC driver. Its URLs are {@code jdbc:vsql:PATH}, where PATH is the
 * database file (which is created if it doesn't exist), or
 * {@code jdbc:vsql::memory:} for a database that only exists for the life of
 * the connection:
 *
 * <pre>{@code
 * try (Connection conn = DriverManager.getConnection("jdbc:vsql:test.vsql")) {
 *     // ...
 * }
 * }</pre>
 *
 * <p>The connection can be configured by properties, in the
 * {@link Properties} or after the path in the URL, each after a {@code ;},
 * such as {@code jdbc:vsql:test.vsql;readOnly=true;autoCommit=false}. So a
 * path that contains a {@code ;} can't be in a URL. A property in the URL
 * replaces the same property in the {@link Properties}. The properties are:
 *
 * <ul>
 * <li>{@code autoCommit}: {@code true} (the default) or {@code false}, see
 * {@link Connection#setAutoCommit(boolean)}.</li>
 * <li>{@code readOnly}: {@code true} or {@code false} (the default), see
 * {@link Connection#setReadOnly(boolean)}.</li>
 * <li>{@code transactionIsolation}: {@code READ_UNCOMMITTED},
 * {@code READ_COMMITTED}, {@code REPEATABLE_READ} or {@code SERIALIZABLE}
 * (the default), see {@link Connection#setTransactionIsolation(int)}.
 * It's the {@code isolationLevel} if that's set.</li>
 * <li>{@code lockTimeout}: the milliseconds that a SERIALIZABLE transaction
 * waits for another connection, then it's SQLSTATE 40001 (5000 by default).
 * 0 doesn't wait.</li>
 * <li>{@code createIndexTimeout}: the milliseconds that CREATE INDEX waits,
 * then it's SQLSTATE 55P03 (60000 by default).</li>
 * <li>{@code isolationLevel}: vsql's default isolation level, which is the
 * isolation level of the statements that are executed with auto-commit on
 * ({@code SERIALIZABLE} by default, with the same values as
 * {@code transactionIsolation}).</li>
 * <li>{@code cacheSize}: the pages of the file that are kept in memory (2000
 * by default). 0 keeps none.</li>
 * <li>{@code pageSize}: the size of a page in octets, from 17 to 65535 (4096
 * by default). It's only used for a new file or {@code :memory:}.</li>
 * <li>{@code fullFsync}: {@code true} to sync with {@code F_FULLFSYNC} on
 * macOS, or {@code false} (the default).</li>
 * </ul>
 *
 * <p>The last six are vsql's connection options, which are set before
 * connecting. A value that vsql doesn't allow (such as a negative timeout) is
 * an error when connecting (SQLSTATE HY024).
 *
 * <p>An invalid value, or an unknown property in the URL, is an error
 * (SQLSTATE 08001). An unknown property in the {@link Properties} is ignored,
 * because they can have others, such as {@code user} and {@code password}
 * (vsql doesn't have users).
 *
 * <p>It's registered with {@link DriverManager} when it's loaded (as a
 * service, or by this class being initialized).
 */
public final class VsqlDriver implements Driver {
    /** The prefix of a vsql URL. */
    public static final String PREFIX = "jdbc:vsql:";

    static {
        register(() -> DriverManager.registerDriver(new VsqlDriver()));
    }

    /** Registers the driver, see the static initializer. */
    static void register(Native.Call registration) {
        try {
            registration.run();
        } catch (SQLException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    /** A driver, which doesn't need to be registered to connect. */
    public VsqlDriver() {
    }

    @Override
    public boolean acceptsURL(String url) {
        return url != null && url.startsWith(PREFIX);
    }

    /**
     * Connects to the database of the URL, with the connection properties of
     * the URL and info (which can be null), or returns null if it isn't a vsql
     * URL.
     */
    @Override
    public Connection connect(String url, Properties info) throws SQLException {
        if (!acceptsURL(url)) {
            return null;
        }
        ConnectionProperties properties = new ConnectionProperties(url, info);
        if (properties.database.isEmpty()) {
            throw Errors.sql("08001", "vsql: the URL has no database (such as jdbc:vsql:test.vsql)");
        }

        VsqlConnection conn = new VsqlConnection(url, properties.database, properties.attributes());
        return configure(conn, () -> {
            if (properties.has(ConnectionProperties.AUTO_COMMIT)) {
                conn.setAutoCommit(properties.autoCommit());
            }
            if (properties.has(ConnectionProperties.READ_ONLY)) {
                conn.setReadOnly(properties.readOnly());
            }
            if (properties.has(ConnectionProperties.TRANSACTION_ISOLATION)
                    || properties.has(ConnectionProperties.ISOLATION_LEVEL)) {
                conn.setTransactionIsolation(properties.transactionIsolation());
            }
        });
    }

    /**
     * Sets the connection properties of a new connection, which is closed if
     * that fails (the values were checked before connecting, so it's only if
     * libvsql fails).
     */
    static VsqlConnection configure(VsqlConnection conn, Native.Call settings) throws SQLException {
        try {
            settings.run();
        } catch (SQLException e) {
            throw VsqlConnection.run(e, conn::close);
        }
        return conn;
    }

    /**
     * Describes the connection properties (see {@link VsqlDriver}), with their
     * values in the URL or info (which can be null), or their defaults. It's
     * empty if it isn't a vsql URL.
     */
    @Override
    public DriverPropertyInfo[] getPropertyInfo(String url, Properties info) throws SQLException {
        if (!acceptsURL(url)) {
            return new DriverPropertyInfo[0];
        }
        return new ConnectionProperties(url, info).info();
    }

    @Override
    public int getMajorVersion() {
        return Version.part(Version.DRIVER, 0);
    }

    @Override
    public int getMinorVersion() {
        return Version.part(Version.DRIVER, 1);
    }

    /** vsql isn't fully SQL-92 Entry Level compliant. */
    @Override
    public boolean jdbcCompliant() {
        return false;
    }

    @Override
    public Logger getParentLogger() throws SQLFeatureNotSupportedException {
        throw Errors.unsupported("logging");
    }
}
