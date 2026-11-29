package io.github.elliotchance.vsql;

import java.sql.Connection;
import java.sql.DriverPropertyInfo;
import java.sql.SQLException;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;

/**
 * The database and the connection properties of a URL and its Properties, see
 * {@link VsqlDriver}. A property in the URL replaces the same property in the
 * Properties. An unknown property in the URL is an error, but one in the
 * Properties is ignored (they often have others, such as user and password).
 */
final class ConnectionProperties {
    static final String AUTO_COMMIT = "autoCommit";
    static final String READ_ONLY = "readOnly";
    static final String TRANSACTION_ISOLATION = "transactionIsolation";
    static final String LOCK_TIMEOUT = "lockTimeout";
    static final String CREATE_INDEX_TIMEOUT = "createIndexTimeout";
    static final String ISOLATION_LEVEL = "isolationLevel";
    static final String CACHE_SIZE = "cacheSize";
    static final String PAGE_SIZE = "pageSize";
    static final String FULL_FSYNC = "fullFsync";

    private static final List<String> NAMES = List.of(AUTO_COMMIT, READ_ONLY, TRANSACTION_ISOLATION, LOCK_TIMEOUT,
            CREATE_INDEX_TIMEOUT, ISOLATION_LEVEL, CACHE_SIZE, PAGE_SIZE, FULL_FSYNC);
    private static final List<String> ISOLATION_NAMES =
            List.of("READ_UNCOMMITTED", "READ_COMMITTED", "REPEATABLE_READ", "SERIALIZABLE");
    private static final List<Integer> ISOLATION_LEVELS = List.of(Connection.TRANSACTION_READ_UNCOMMITTED,
            Connection.TRANSACTION_READ_COMMITTED, Connection.TRANSACTION_REPEATABLE_READ,
            Connection.TRANSACTION_SERIALIZABLE);

    /** The database, which is the URL after the prefix, up to the first ';'. */
    final String database;

    /** The value of each property that's given. */
    private final Map<String, String> values = new HashMap<>();

    /** The URL must be a vsql URL. info can be null. */
    ConnectionProperties(String url, Properties info) throws SQLException {
        String rest = url.substring(VsqlDriver.PREFIX.length());
        int semicolon = rest.indexOf(';');
        database = semicolon < 0 ? rest : rest.substring(0, semicolon);

        if (info != null) {
            for (String name : NAMES) {
                Object value = info.get(name);
                if (value != null) {
                    values.put(name, value.toString());
                }
            }
        }

        if (semicolon >= 0) {
            for (String setting : rest.substring(semicolon + 1).split(";")) {
                if (setting.isEmpty()) {
                    continue;
                }
                int equals = setting.indexOf('=');
                String name = equals < 0 ? setting : setting.substring(0, equals);
                if (!NAMES.contains(name)) {
                    throw Errors.sql("08001", "vsql: unknown connection property " + name + " in the URL (it can be "
                            + String.join(", ", NAMES) + ")");
                }
                if (equals < 0) {
                    throw Errors.sql("08001", "vsql: the connection property " + name
                            + " in the URL has no value (such as " + name + "=...)");
                }
                values.put(name, setting.substring(equals + 1));
            }
        }

        // Each value is checked before connecting.
        autoCommit();
        readOnly();
        transactionIsolation();
        attributes();
    }

    /** True if the property is in the URL or the Properties. */
    boolean has(String name) {
        return values.containsKey(name);
    }

    boolean autoCommit() throws SQLException {
        return bool(AUTO_COMMIT, true);
    }

    boolean readOnly() throws SQLException {
        return bool(READ_ONLY, false);
    }

    /**
     * A Connection.TRANSACTION_* level, which is the isolationLevel if it's
     * given, otherwise READ COMMITTED.
     */
    int transactionIsolation() throws SQLException {
        String name = has(TRANSACTION_ISOLATION) ? TRANSACTION_ISOLATION : ISOLATION_LEVEL;
        return values.containsKey(name) ? isolation(name) : Connection.TRANSACTION_READ_COMMITTED;
    }

    /**
     * The Connection.TRANSACTION_* level of a property (the levels are the
     * same as the SQL/CLI SQL_TRANSACTION_* ones).
     */
    private int isolation(String name) throws SQLException {
        String value = values.get(name);
        int i = ISOLATION_NAMES.indexOf(value.trim().toUpperCase(Locale.ROOT));
        if (i < 0) {
            throw invalid(name, value, String.join(", ", ISOLATION_NAMES));
        }
        return ISOLATION_LEVELS.get(i);
    }

    /**
     * The SQL_ATTR_VSQL_* connection attributes of the properties that are
     * given, which are set before connecting. libvsql checks their ranges.
     */
    Map<Integer, Integer> attributes() throws SQLException {
        Map<Integer, Integer> attributes = new LinkedHashMap<>();
        integer(attributes, LOCK_TIMEOUT, Native.SQL_ATTR_VSQL_LOCK_TIMEOUT);
        integer(attributes, CREATE_INDEX_TIMEOUT, Native.SQL_ATTR_VSQL_CREATE_INDEX_TIMEOUT);
        if (has(ISOLATION_LEVEL)) {
            attributes.put(Native.SQL_ATTR_VSQL_ISOLATION_LEVEL, isolation(ISOLATION_LEVEL));
        }
        integer(attributes, CACHE_SIZE, Native.SQL_ATTR_VSQL_CACHE_SIZE);
        integer(attributes, PAGE_SIZE, Native.SQL_ATTR_VSQL_PAGE_SIZE);
        if (has(FULL_FSYNC)) {
            attributes.put(Native.SQL_ATTR_VSQL_FULL_FSYNC, bool(FULL_FSYNC, false) ? 1 : 0);
        }
        return attributes;
    }

    private void integer(Map<Integer, Integer> attributes, String name, int attribute) throws SQLException {
        String value = values.get(name);
        if (value != null) {
            try {
                attributes.put(attribute, Integer.parseInt(value.trim()));
            } catch (NumberFormatException e) {
                throw invalid(name, value, "a whole number");
            }
        }
    }

    private boolean bool(String name, boolean defaultValue) throws SQLException {
        String value = values.get(name);
        if (value == null) {
            return defaultValue;
        }
        return switch (value.trim().toLowerCase(Locale.ROOT)) {
            case "true" -> true;
            case "false" -> false;
            default -> throw invalid(name, value, "true or false");
        };
    }

    private static SQLException invalid(String name, String value, String valid) {
        return Errors.sql("08001", "vsql: invalid value for the connection property " + name + ": " + value
                + " (it can be " + valid + ")");
    }

    /** Describes each property, with its value (or its default). */
    DriverPropertyInfo[] info() {
        return new DriverPropertyInfo[] {
            info(AUTO_COMMIT, "true", "Each statement is committed when it finishes.", "true", "false"),
            info(READ_ONLY, "false", "Changing data is an error (SQLSTATE 25006).", "true", "false"),
            info(TRANSACTION_ISOLATION, "READ_COMMITTED", "The isolation level of a transaction (the isolationLevel if"
                    + " it's set).", ISOLATION_NAMES.toArray(new String[0])),
            info(LOCK_TIMEOUT, "5000", "Milliseconds that a SERIALIZABLE transaction waits for another connection"
                    + " (then it's SQLSTATE 40001). 0 doesn't wait."),
            info(CREATE_INDEX_TIMEOUT, "60000", "Milliseconds that CREATE INDEX waits (then it's SQLSTATE 55P03)."),
            info(ISOLATION_LEVEL, "SERIALIZABLE", "vsql's default isolation level, of statements with auto-commit on"
                    + " (and the default transactionIsolation).", ISOLATION_NAMES.toArray(new String[0])),
            info(CACHE_SIZE, "2000", "Pages of the file that are kept in memory. 0 keeps none."),
            info(PAGE_SIZE, "4096", "The size of a page in octets (17 to 65535), only for a new file or :memory:."),
            info(FULL_FSYNC, "false", "Syncs with F_FULLFSYNC on macOS.", "true", "false"),
        };
    }

    private DriverPropertyInfo info(String name, String defaultValue, String description, String... choices) {
        DriverPropertyInfo info = new DriverPropertyInfo(name, values.getOrDefault(name, defaultValue));
        info.description = description;
        info.required = false;
        info.choices = choices;
        return info;
    }
}
