package io.github.elliotchance.vsql;

import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_BYTE;
import static java.lang.foreign.ValueLayout.JAVA_DOUBLE;
import static java.lang.foreign.ValueLayout.JAVA_FLOAT;
import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;
import static java.lang.foreign.ValueLayout.JAVA_SHORT;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.invoke.MethodHandle;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.sql.SQLException;
import java.sql.SQLWarning;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.locks.LockSupport;

/**
 * Native is the only code that calls libvsql (see libvsql.h), with the Foreign
 * Function and Memory API. Each method is a thin wrapper around a libvsql
 * routine, with handles as ints, and an SQLException from the first diagnostic
 * record of the handle. The routines that can raise a warning (and return
 * SQL_SUCCESS_WITH_INFO) add it to Warnings, which can be null to ignore them.
 *
 * <p>libvsql is in the jar for each OS and architecture (see
 * scripts/build-libvsql.sh), and it's copied to a file in the temporary folder
 * to be loaded (see LibraryFile). The system property vsql.library.path is the
 * path of another libvsql to use instead.
 */
// Loading and calling libvsql are restricted methods (which need
// --enable-native-access).
@SuppressWarnings("restricted")
final class Native {
    // The constants from libvsql.h.
    static final short SQL_SUCCESS = 0;
    static final short SQL_SUCCESS_WITH_INFO = 1;
    static final short SQL_NO_DATA = 100;
    static final short SQL_INVALID_HANDLE = -2;
    static final int SQL_NULL_DATA = -1;
    static final int SQL_NTS = -3;

    static final short SQL_HANDLE_ENV = 1;
    static final short SQL_HANDLE_DBC = 2;
    static final short SQL_HANDLE_STMT = 3;
    static final short SQL_HANDLE_DESC = 4;

    static final short SQL_CHAR = 1;
    static final short SQL_NUMERIC = 2;
    static final short SQL_DECIMAL = 3;
    static final short SQL_INTEGER = 4;
    static final short SQL_SMALLINT = 5;
    static final short SQL_FLOAT = 6;
    static final short SQL_REAL = 7;
    static final short SQL_DOUBLE = 8;
    static final short SQL_VARCHAR = 12;
    static final short SQL_BOOLEAN = 16;
    static final short SQL_BIGINT = 25;
    static final short SQL_TYPE_DATE = 91;
    static final short SQL_TYPE_TIME = 92;
    static final short SQL_TYPE_TIMESTAMP = 93;
    static final short SQL_TYPE_TIME_WITH_TIMEZONE = 94;
    static final short SQL_TYPE_TIMESTAMP_WITH_TIMEZONE = 95;
    static final short SQL_DECFLOAT = 26;
    static final short SQL_BLOB = 30;
    static final short SQL_CLOB = 40;
    static final short SQL_BINARY = 60;
    static final short SQL_VARBINARY = 61;

    // The SQL_DESC_TYPE of a datetime or interval (its concise code is 90 or
    // 100 plus its SQL_DESC_DATETIME_INTERVAL_CODE).
    static final short SQL_DATETIME = 9;
    static final short SQL_INTERVAL = 10;
    static final short SQL_INTERVAL_YEAR = 101;
    static final short SQL_INTERVAL_MONTH = 102;
    static final short SQL_INTERVAL_DAY = 103;
    static final short SQL_INTERVAL_HOUR = 104;
    static final short SQL_INTERVAL_MINUTE = 105;
    static final short SQL_INTERVAL_SECOND = 106;
    static final short SQL_INTERVAL_YEAR_TO_MONTH = 107;
    static final short SQL_INTERVAL_DAY_TO_HOUR = 108;
    static final short SQL_INTERVAL_DAY_TO_MINUTE = 109;
    static final short SQL_INTERVAL_DAY_TO_SECOND = 110;
    static final short SQL_INTERVAL_HOUR_TO_MINUTE = 111;
    static final short SQL_INTERVAL_HOUR_TO_SECOND = 112;
    static final short SQL_INTERVAL_MINUTE_TO_SECOND = 113;
    static final short SQL_ALL_TYPES = 0;

    // The special values of SQLTables, and SQLSpecialColumns' IdentifierType.
    static final String SQL_ALL_CATALOGS = "%";
    static final String SQL_ALL_TABLE_TYPES = "%";
    static final short SQL_BEST_ROWID = 1;
    static final short SQL_NULLABLE = 1;

    static final int SQL_ATTR_AUTOCOMMIT = 102;
    static final int SQL_AUTOCOMMIT_OFF = 0;
    static final int SQL_AUTOCOMMIT_ON = 1;
    static final short SQL_COMMIT = 0;
    static final short SQL_ROLLBACK = 1;
    static final short SQL_SAVEPOINT_NAME_ROLLBACK = 2;
    static final short SQL_SAVEPOINT_NAME_RELEASE = 4;
    static final int SQL_ATTR_SAVEPOINT_NAME = 10027;
    static final int SQL_ATTR_VSQL_LOCK_TIMEOUT = 11100;
    static final int SQL_ATTR_VSQL_CREATE_INDEX_TIMEOUT = 11101;
    static final int SQL_ATTR_VSQL_ISOLATION_LEVEL = 11102;
    static final int SQL_ATTR_VSQL_CACHE_SIZE = 11103;
    static final int SQL_ATTR_VSQL_PAGE_SIZE = 11104;
    static final int SQL_ATTR_VSQL_FULL_FSYNC = 11105;

    static final int SQL_TRANSACTION_READ_ONLY = 1;
    static final int SQL_TRANSACTION_READ_WRITE = 2;
    static final int SQL_TRANSACTION_READ_UNCOMMITTED = 1;
    static final int SQL_TRANSACTION_READ_COMMITTED = 2;
    static final int SQL_TRANSACTION_REPEATABLE_READ = 4;
    static final int SQL_TRANSACTION_SERIALIZABLE = 8;

    static final short SQL_PARAM_MODE_IN = 1;
    static final short SQL_RESET_PARAMS = 3;
    static final short SQL_NO_NULLS = 0;

    static final short SQL_DIAG_MORE = 13;
    static final short SQL_DIAG_TRANSACTION_ACTIVE = 36;
    static final short SQL_DIAG_CONSTRAINT_CATALOG = 15;
    static final short SQL_DIAG_CURSOR_NAME = 22;

    static final int SQL_ATTR_IMP_PARAM_DESC = 10013;
    static final int SQL_ATTR_CURSOR_SENSITIVITY = -2;
    static final int SQL_ATTR_CURSOR_SCROLLABLE = -1;
    static final int SQL_SCROLLABLE = 1;
    static final int SQL_INSENSITIVE = 1;
    static final short SQL_FETCH_ABSOLUTE = 5;
    static final short SQL_DESC_COUNT = 1001;
    static final int SQL_ATTR_APP_ROW_DESC = 10010;
    static final int SQL_ATTR_IMP_ROW_DESC = 10012;
    static final short SQL_DESC_ARRAY_SIZE = 20;
    static final short SQL_DESC_ARRAY_STATUS_POINTER = 21;
    static final short SQL_DESC_ROWS_PROCESSED_POINTER = 34;
    static final short SQL_UNBIND = 2;
    static final int SQL_ROW_NO_ROW = 3;
    static final int SQL_ROW_ERROR = 5;
    static final short SQL_DESC_LENGTH = 1003;
    static final short SQL_DESC_DATETIME_INTERVAL_PRECISION = 26;

    static final short SQL_MAXIMUM_DRIVER_CONNECTIONS = 0;
    static final short SQL_MAXIMUM_CONCURRENT_ACTIVITIES = 1;
    static final short SQL_SEARCH_PATTERN_ESCAPE = 14;
    static final short SQL_DBMS_VERSION = 18;
    static final short SQL_MAXIMUM_COLUMN_NAME_LENGTH = 30;
    static final short SQL_MAXIMUM_CURSOR_NAME_LENGTH = 31;
    static final short SQL_MAXIMUM_SCHEMA_NAME_LENGTH = 32;
    static final short SQL_MAXIMUM_CATALOG_NAME_LENGTH = 34;
    static final short SQL_MAXIMUM_TABLE_NAME_LENGTH = 35;
    static final short SQL_TRANSACTION_CAPABLE = 46;
    static final short SQL_INTEGRITY = 73;
    static final short SQL_NULL_COLLATION = 85;
    static final short SQL_ALTER_TABLE = 86;
    static final short SQL_SPECIAL_CHARACTERS = 94;
    static final short SQL_MAXIMUM_COLUMNS_IN_GROUP_BY = 97;
    static final short SQL_MAXIMUM_COLUMNS_IN_ORDER_BY = 99;
    static final short SQL_MAXIMUM_COLUMNS_IN_SELECT = 100;
    static final short SQL_MAXIMUM_COLUMNS_IN_TABLE = 101;
    static final short SQL_MAXIMUM_TABLES_IN_SELECT = 106;
    static final short SQL_MAXIMUM_USER_NAME_LENGTH = 107;
    static final short SQL_MAXIMUM_IDENTIFIER_LENGTH = 10005;
    static final short SQL_MAXIMUM_STMT_OCTETS = 20000;
    static final int SQL_AT_ADD_COLUMN = 0x00000001;
    static final int SQL_AT_DROP_COLUMN = 0x00000002;
    static final short SQL_NC_HIGH = 1;
    static final short SQL_NC_LOW = 2;
    static final short SQL_TC_DML = 1;
    static final short SQL_TC_ALL = 2;
    static final short SQL_TC_DDL_COMMIT = 3;
    static final short SQL_TC_DDL_IGNORE = 4;
    static final short SQL_VSQL_BUILD_VERSION = 11000;
    static final short SQL_VSQL_FILE_READ_VERSION = 11008;
    static final short SQL_VSQL_FILE_WRITE_VERSION = 11009;

    private static final MethodHandle ALLOC_HANDLE;
    private static final MethodHandle FREE_HANDLE;
    private static final MethodHandle CONNECT;
    private static final MethodHandle DISCONNECT;
    private static final MethodHandle SET_CONNECT_ATTR;
    private static final MethodHandle START_TRAN;
    private static final MethodHandle END_TRAN;
    private static final MethodHandle EXEC_DIRECT;
    private static final MethodHandle PREPARE;
    private static final MethodHandle BIND_PARAMETER;
    private static final MethodHandle EXECUTE;
    private static final MethodHandle ROW_COUNT;
    private static final MethodHandle NUM_RESULT_COLS;
    private static final MethodHandle DESCRIBE_COL;
    private static final MethodHandle FETCH;
    private static final MethodHandle FETCH_SCROLL;
    private static final MethodHandle GET_DATA;
    private static final MethodHandle CLOSE_CURSOR;
    private static final MethodHandle FREE_STMT;
    private static final MethodHandle GET_DIAG_REC;
    private static final MethodHandle GET_DIAG_FIELD;
    private static final MethodHandle GET_INFO;
    private static final MethodHandle GET_FEATURE_INFO;
    private static final MethodHandle GET_STMT_ATTR;
    private static final MethodHandle SET_STMT_ATTR;
    private static final MethodHandle GET_DESC_FIELD;
    private static final MethodHandle SET_DESC_FIELD;
    private static final MethodHandle BIND_COL;
    private static final MethodHandle GET_DESC_REC;
    private static final MethodHandle GET_TYPE_INFO;
    private static final MethodHandle SET_CURSOR_NAME;
    private static final MethodHandle GET_CURSOR_NAME;
    private static final MethodHandle TABLES;
    private static final MethodHandle COLUMNS;
    private static final MethodHandle PRIMARY_KEYS;
    private static final MethodHandle FOREIGN_KEYS;
    private static final MethodHandle SPECIAL_COLUMNS;

    // libvsql reads the value of SQL_ATTR_AUTOCOMMIT after SQLSetConnectAttr
    // returns, so it's never freed.
    private static final MemorySegment AUTOCOMMIT_ON =
            Arena.global().allocateFrom(JAVA_INT, SQL_AUTOCOMMIT_ON);

    static {
        SymbolLookup lib = load(libraryPath());
        Linker linker = Linker.nativeLinker();
        ALLOC_HANDLE = handle(linker, lib, "SQLAllocHandle", JAVA_SHORT, JAVA_INT, ADDRESS);
        FREE_HANDLE = handle(linker, lib, "SQLFreeHandle", JAVA_SHORT, JAVA_INT);
        CONNECT = handle(linker, lib, "SQLConnect",
                JAVA_INT, ADDRESS, JAVA_SHORT, ADDRESS, JAVA_SHORT, ADDRESS, JAVA_SHORT);
        DISCONNECT = handle(linker, lib, "SQLDisconnect", JAVA_INT);
        SET_CONNECT_ATTR = handle(linker, lib, "SQLSetConnectAttr", JAVA_INT, JAVA_INT, ADDRESS, JAVA_INT);
        START_TRAN = handle(linker, lib, "SQLStartTran", JAVA_SHORT, JAVA_INT, JAVA_INT, JAVA_INT);
        END_TRAN = handle(linker, lib, "SQLEndTran", JAVA_SHORT, JAVA_INT, JAVA_SHORT);
        EXEC_DIRECT = handle(linker, lib, "SQLExecDirect", JAVA_INT, ADDRESS, JAVA_INT);
        PREPARE = handle(linker, lib, "SQLPrepare", JAVA_INT, ADDRESS, JAVA_INT);
        BIND_PARAMETER = handle(linker, lib, "SQLBindParameter", JAVA_INT, JAVA_SHORT, JAVA_SHORT,
                JAVA_SHORT, JAVA_SHORT, JAVA_INT, JAVA_SHORT, ADDRESS, JAVA_INT, ADDRESS);
        EXECUTE = handle(linker, lib, "SQLExecute", JAVA_INT);
        ROW_COUNT = handle(linker, lib, "SQLRowCount", JAVA_INT, ADDRESS);
        NUM_RESULT_COLS = handle(linker, lib, "SQLNumResultCols", JAVA_INT, ADDRESS);
        DESCRIBE_COL = handle(linker, lib, "SQLDescribeCol", JAVA_INT, JAVA_SHORT, ADDRESS,
                JAVA_SHORT, ADDRESS, ADDRESS, ADDRESS, ADDRESS, ADDRESS);
        FETCH = handle(linker, lib, "SQLFetch", JAVA_INT);
        FETCH_SCROLL = handle(linker, lib, "SQLFetchScroll", JAVA_INT, JAVA_SHORT, JAVA_INT);
        GET_DATA = handle(linker, lib, "SQLGetData",
                JAVA_INT, JAVA_SHORT, JAVA_SHORT, ADDRESS, JAVA_INT, ADDRESS);
        CLOSE_CURSOR = handle(linker, lib, "SQLCloseCursor", JAVA_INT);
        FREE_STMT = handle(linker, lib, "SQLFreeStmt", JAVA_INT, JAVA_SHORT);
        GET_DIAG_REC = handle(linker, lib, "SQLGetDiagRec", JAVA_SHORT, JAVA_INT, JAVA_SHORT,
                ADDRESS, ADDRESS, ADDRESS, JAVA_SHORT, ADDRESS);
        GET_DIAG_FIELD = handle(linker, lib, "SQLGetDiagField", JAVA_SHORT, JAVA_INT, JAVA_SHORT,
                JAVA_SHORT, ADDRESS, JAVA_SHORT, ADDRESS);
        GET_INFO = handle(linker, lib, "SQLGetInfo", JAVA_INT, JAVA_SHORT, ADDRESS, JAVA_SHORT, ADDRESS);
        GET_FEATURE_INFO = handle(linker, lib, "SQLGetFeatureInfo", JAVA_INT, ADDRESS, JAVA_SHORT, ADDRESS,
                JAVA_SHORT, ADDRESS, JAVA_SHORT, ADDRESS);
        GET_STMT_ATTR = handle(linker, lib, "SQLGetStmtAttr", JAVA_INT, JAVA_INT, ADDRESS, JAVA_INT, ADDRESS);
        SET_STMT_ATTR = handle(linker, lib, "SQLSetStmtAttr", JAVA_INT, JAVA_INT, ADDRESS, JAVA_INT);
        GET_DESC_FIELD = handle(linker, lib, "SQLGetDescField", JAVA_INT, JAVA_SHORT, JAVA_SHORT,
                ADDRESS, JAVA_INT, ADDRESS);
        SET_DESC_FIELD = handle(linker, lib, "SQLSetDescField", JAVA_INT, JAVA_SHORT, JAVA_SHORT, ADDRESS,
                JAVA_INT);
        BIND_COL = handle(linker, lib, "SQLBindCol", JAVA_INT, JAVA_SHORT, JAVA_SHORT, ADDRESS, JAVA_INT, ADDRESS);
        GET_DESC_REC = handle(linker, lib, "SQLGetDescRec", JAVA_INT, JAVA_SHORT, ADDRESS, JAVA_SHORT,
                ADDRESS, ADDRESS, ADDRESS, ADDRESS, ADDRESS, ADDRESS, ADDRESS);
        GET_TYPE_INFO = handle(linker, lib, "SQLGetTypeInfo", JAVA_INT, JAVA_SHORT);
        SET_CURSOR_NAME = handle(linker, lib, "SQLSetCursorName", JAVA_INT, ADDRESS, JAVA_SHORT);
        GET_CURSOR_NAME = handle(linker, lib, "SQLGetCursorName", JAVA_INT, ADDRESS, JAVA_SHORT, ADDRESS);
        TABLES = handle(linker, lib, "SQLTables", JAVA_INT, ADDRESS, JAVA_SHORT, ADDRESS, JAVA_SHORT,
                ADDRESS, JAVA_SHORT, ADDRESS, JAVA_SHORT);
        COLUMNS = handle(linker, lib, "SQLColumns", JAVA_INT, ADDRESS, JAVA_SHORT, ADDRESS, JAVA_SHORT,
                ADDRESS, JAVA_SHORT, ADDRESS, JAVA_SHORT);
        PRIMARY_KEYS = handle(linker, lib, "SQLPrimaryKeys", JAVA_INT, ADDRESS, JAVA_SHORT, ADDRESS, JAVA_SHORT,
                ADDRESS, JAVA_SHORT);
        FOREIGN_KEYS = handle(linker, lib, "SQLForeignKeys", JAVA_INT, ADDRESS, JAVA_SHORT, ADDRESS, JAVA_SHORT,
                ADDRESS, JAVA_SHORT, ADDRESS, JAVA_SHORT, ADDRESS, JAVA_SHORT, ADDRESS, JAVA_SHORT);
        SPECIAL_COLUMNS = handle(linker, lib, "SQLSpecialColumns", JAVA_INT, JAVA_SHORT, ADDRESS, JAVA_SHORT,
                ADDRESS, JAVA_SHORT, ADDRESS, JAVA_SHORT, JAVA_SHORT, JAVA_SHORT);

        // libvsql initializes itself (and its garbage collector) in the first
        // routine that's called, if it wasn't when it was loaded (see load).
        // That isn't thread safe: another thread that calls a routine at the
        // same time can use it before it's initialized
        // (https://github.com/elliotchance/vsql/issues/710). So the first
        // routine is called here, once, before any other (the JVM initializes
        // a class once, and other threads wait for it).
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment env = arena.allocate(JAVA_INT);
            call(() -> (short) ALLOC_HANDLE.invokeExact(SQL_HANDLE_ENV, 0, env));
            call(() -> (short) FREE_HANDLE.invokeExact(SQL_HANDLE_ENV, env.get(JAVA_INT, 0)));
        }
    }

    /**
     * Loads libvsql on a thread that never exits. libvsql initializes itself
     * and its garbage collector when it's loaded, and the collector treats the
     * thread that loaded it as the main thread, for good. If that thread
     * exits, the collector aborts on macOS ("thread_suspend failed") when a
     * new thread reuses its ID.
     */
    private static SymbolLookup load(Path path) {
        Loader loader = new Loader(path);
        Thread.ofPlatform().daemon().name("vsql").start(loader);
        try {
            return loader.lib.join();
        } catch (CompletionException e) {
            throw new ExceptionInInitializerError(e.getCause());
        }
    }

    /**
     * The thread that loads libvsql. It's a class rather than a lambda,
     * because a lambda would be a method of Native, which waits for Native to
     * be initialized.
     */
    private static final class Loader implements Runnable {
        private final Path path;
        final CompletableFuture<SymbolLookup> lib = new CompletableFuture<>();

        Loader(Path path) {
            this.path = path;
        }

        @Override
        public void run() {
            try {
                lib.complete(SymbolLookup.libraryLookup(path, Arena.global()));
            } catch (Throwable t) {
                lib.completeExceptionally(t);
                return;
            }
            // An interrupt doesn't end the thread.
            while (true) {
                LockSupport.park();
                Thread.interrupted();
            }
        }
    }

    private Native() {
    }

    /** A call to libvsql, see VsqlConnection.close. */
    interface Call {
        void run() throws SQLException;
    }

    /**
     * A downcall: MethodHandle.invokeExact of a libvsql routine, which returns
     * its return code.
     */
    interface Downcall {
        short invoke() throws Throwable;
    }

    /**
     * Calls a libvsql routine and returns its return code. invokeExact can
     * throw any Throwable, but a downcall doesn't, so it's an
     * IllegalStateException.
     */
    static short call(Downcall downcall) {
        try {
            return downcall.invoke();
        } catch (Throwable t) {
            throw new IllegalStateException("vsql: calling libvsql failed", t);
        }
    }

    /** Calls a libvsql routine, and throws the error of handle if it fails. */
    private static void call(Downcall downcall, short handleType, int handle) throws SQLException {
        check(call(downcall), handleType, handle);
    }

    /**
     * Calls a libvsql routine, throws the error of handle if it fails, and adds
     * its warnings to warnings (see check).
     */
    private static void call(Downcall downcall, short handleType, int handle, Warnings warnings)
            throws SQLException {
        check(call(downcall), handleType, handle, warnings);
    }

    static MethodHandle handle(Linker linker, SymbolLookup lib, String name,
            java.lang.foreign.MemoryLayout... args) {
        MemorySegment symbol = lib.find(name)
                .orElseThrow(() -> new UnsatisfiedLinkError("vsql: libvsql has no " + name));
        return linker.downcallHandle(symbol, FunctionDescriptor.of(JAVA_SHORT, args));
    }

    /** The OS and architecture, as the name of the folder of its libvsql. */
    static String platform() {
        return platform(System.getProperty("os.name"), System.getProperty("os.arch"));
    }

    /** The platform (see platform()) of an os.name and os.arch. */
    static String platform(String osName, String osArch) {
        String name = osName.toLowerCase(Locale.ROOT);
        String os = name.startsWith("linux") ? "linux"
                : name.startsWith("mac") ? "macos"
                : name.startsWith("windows") ? "windows"
                : null;
        String arch = switch (osArch.toLowerCase(Locale.ROOT)) {
            case "amd64", "x86_64" -> "x86-64";
            case "aarch64", "arm64" -> "arm64";
            default -> null;
        };
        if (os == null || arch == null) {
            throw new UnsatisfiedLinkError("vsql: " + osName + " (" + osArch + ") isn't supported");
        }

        return os + "-" + arch;
    }

    /** The file name of libvsql for a platform (see platform()). */
    static String libraryFile(String platform) {
        return switch (platform.substring(0, platform.indexOf('-'))) {
            case "linux" -> "libvsql.so";
            case "macos" -> "libvsql.dylib";
            default -> "libvsql.dll";
        };
    }

    private static Path libraryPath() {
        String override = System.getProperty("vsql.library.path");
        if (override != null) {
            return Path.of(override);
        }

        String platform = platform();
        String file = libraryFile(platform);
        byte[] library = readLibrary(Native.class.getResourceAsStream("native/" + platform + "/" + file), platform);

        return LibraryFile.extract(Path.of(System.getProperty("java.io.tmpdir")), file, library);
    }

    /**
     * Reads (and closes) libvsql from the jar, in is null if the jar doesn't
     * have it.
     */
    static byte[] readLibrary(InputStream in, String platform) {
        if (in == null) {
            throw new UnsatisfiedLinkError("vsql: there's no libvsql for " + platform + " in the jar");
        }
        try (in) {
            return in.readAllBytes();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * Throws the error for a return code (SQL_NO_DATA isn't one). A warning
     * (SQL_SUCCESS_WITH_INFO) is ignored.
     */
    static void check(short rc, short handleType, int handle) throws SQLException {
        switch (rc) {
            case SQL_SUCCESS, SQL_SUCCESS_WITH_INFO, SQL_NO_DATA -> {
                return;
            }
            case SQL_INVALID_HANDLE -> throw Errors.sql("HY000", "invalid handle");
            default -> throw diagnostics(handleType, handle);
        }
    }

    /**
     * Throws the error for a return code, like check, and adds the diagnostic
     * records of a warning (SQL_SUCCESS_WITH_INFO) to warnings (unless it's
     * null). It must be called before any other routine is called with the
     * handle, which would replace its diagnostics.
     */
    private static void check(short rc, short handleType, int handle, Warnings warnings) throws SQLException {
        check(rc, handleType, handle);
        if (rc == SQL_SUCCESS_WITH_INFO && warnings != null) {
            warnings.add(warnings(handleType, handle));
        }
    }

    /**
     * The diagnostic records of the last routine called with a handle, as an
     * SQLException for the first record, with the rest chained to it (see
     * SQLException.getNextException).
     */
    private static SQLException diagnostics(short handleType, int handle) {
        SQLException first = records(handleType, handle, false);
        return first == null ? Errors.sql("HY000", "unknown error") : first;
    }

    /**
     * The diagnostic records of the last routine called with a handle that
     * returned SQL_SUCCESS_WITH_INFO, as an SQLWarning for the first record,
     * with the rest chained to it (see SQLWarning.getNextWarning), or null if
     * there are none.
     */
    private static SQLWarning warnings(short handleType, int handle) {
        return (SQLWarning) records(handleType, handle, true);
    }

    /**
     * The diagnostic records of the last routine called with a handle, chained
     * to the first one, or null if there are none. Each one is an SQLWarning
     * if warning is true.
     */
    private static SQLException records(short handleType, int handle, boolean warning) {
        boolean more;
        try (Arena arena = Arena.ofConfined()) {
            // It's 0 (false) if it can't be read.
            MemorySegment n = arena.allocate(JAVA_INT);
            call(() -> (short) GET_DIAG_FIELD.invokeExact(handleType, handle, (short) 0, SQL_DIAG_MORE, n,
                    (short) 0, MemorySegment.NULL));
            more = n.get(JAVA_INT, 0) != 0;
        }

        SQLException first = null;
        for (short record = 1; ; record++) {
            SQLException e = diagnostic(handleType, handle, record, more, warning);
            if (e == null) {
                break;
            }
            if (first == null) {
                first = e;
            } else {
                first.setNextException(e);
            }
        }

        return first;
    }

    /**
     * A diagnostic record (an SQLWarning if warning is true), or null if there
     * isn't one.
     */
    private static SQLException diagnostic(short handleType, int handle, short record, boolean more,
            boolean warning) {
        int size = 512;
        while (true) {
            Arena arena = Arena.ofConfined();
            try {
                MemorySegment sqlstate = arena.allocate(6);
                MemorySegment message = arena.allocate(size);
                MemorySegment length = arena.allocate(JAVA_SHORT);
                short bufferLength = (short) size;
                // libvsql truncates the message without a warning, so it's
                // SQL_NO_DATA if there isn't a record.
                short rc = call(() -> (short) GET_DIAG_REC.invokeExact(handleType, handle, record, sqlstate,
                        MemorySegment.NULL, message, bufferLength, length));
                if (rc != SQL_SUCCESS) {
                    return null;
                }

                // Otherwise, the message was truncated.
                int n = length.get(JAVA_SHORT, 0);
                if (n < size) {
                    // SQL_DIAG_CONSTRAINT_CATALOG to SQL_DIAG_CURSOR_NAME.
                    String[] names = new String[SQL_DIAG_CURSOR_NAME - SQL_DIAG_CONSTRAINT_CATALOG + 1];
                    for (int i = 0; i < names.length; i++) {
                        names[i] = diagString(handleType, handle, record, (short) (SQL_DIAG_CONSTRAINT_CATALOG + i));
                    }
                    VsqlDiagnostics d = new VsqlDiagnostics(names[0], names[1], names[2], names[3], names[4],
                            names[5], names[6], names[7], more);

                    return warning
                            ? Errors.warning(string(sqlstate, 5), string(message, n), d)
                            : Errors.sql(string(sqlstate, 5), string(message, n), d);
                }
                size = n + 1;
            } finally {
                arena.close();
            }
        }
    }

    /**
     * A string field of a diagnostic record (which exists), or null if it's
     * empty.
     */
    private static String diagString(short handleType, int handle, short record, short field) {
        int size = 129;
        while (true) {
            Arena arena = Arena.ofConfined();
            try {
                MemorySegment value = arena.allocate(size);
                MemorySegment length = arena.allocate(JAVA_SHORT);
                short bufferLength = (short) size;
                call(() -> (short) GET_DIAG_FIELD.invokeExact(handleType, handle, record, field, value,
                        bufferLength, length));
                // Otherwise, it was truncated.
                int n = length.get(JAVA_SHORT, 0);
                if (n < size) {
                    return n == 0 ? null : string(value, n);
                }
                size = n + 1;
            } finally {
                arena.close();
            }
        }
    }

    /** Whether a column or parameter is nullable, from its SQLSMALLINT. */
    private static boolean nullable(MemorySegment nullable) {
        return nullable.get(JAVA_SHORT, 0) != SQL_NO_NULLS;
    }

    private static String string(MemorySegment segment, long length) {
        return new String(segment.asSlice(0, length).toArray(JAVA_BYTE), StandardCharsets.UTF_8);
    }

    private static MemorySegment utf8(Arena arena, String s) {
        byte[] bytes = s.getBytes(StandardCharsets.UTF_8);
        return arena.allocateFrom(JAVA_BYTE, bytes.length == 0 ? new byte[1] : bytes);
    }

    private static int utf8Length(String s) {
        return s.getBytes(StandardCharsets.UTF_8).length;
    }

    static int allocEnv() throws SQLException {
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment env = arena.allocate(JAVA_INT);
            // An environment handle can't have diagnostics before it's
            // allocated.
            check(call(() -> (short) ALLOC_HANDLE.invokeExact(SQL_HANDLE_ENV, 0, env)), (short) 0, 0);
            return env.get(JAVA_INT, 0);
        }
    }

    /** Allocates a connection (in env) or a statement (in a connection). */
    static int allocHandle(short handleType, short inputType, int input) throws SQLException {
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment output = arena.allocate(JAVA_INT);
            call(() -> (short) ALLOC_HANDLE.invokeExact(handleType, input, output), inputType, input);
            return output.get(JAVA_INT, 0);
        }
    }

    static void freeHandle(short handleType, int handle) throws SQLException {
        call(() -> (short) FREE_HANDLE.invokeExact(handleType, handle), handleType, handle);
    }

    static void connect(int dbc, String name, Warnings warnings) throws SQLException {
        int length = utf8Length(name);
        if (length > Short.MAX_VALUE) {
            throw Errors.sql("HY090", "the database name is too long");
        }
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment value = utf8(arena, name);
            call(() -> (short) CONNECT.invokeExact(dbc, value, (short) length,
                    MemorySegment.NULL, (short) 0, MemorySegment.NULL, (short) 0), SQL_HANDLE_DBC, dbc, warnings);
        }
    }

    static void disconnect(int dbc) throws SQLException {
        call(() -> (short) DISCONNECT.invokeExact(dbc), SQL_HANDLE_DBC, dbc);
    }

    /**
     * Turns auto-commit on, so each statement is committed when it finishes,
     * unless it's in a transaction started by SQLStartTran.
     */
    static void setAutocommitOn(int dbc, Warnings warnings) throws SQLException {
        call(() -> (short) SET_CONNECT_ATTR.invokeExact(dbc, SQL_ATTR_AUTOCOMMIT, AUTOCOMMIT_ON, 0),
                SQL_HANDLE_DBC, dbc, warnings);
    }

    /**
     * Sets an SQLINTEGER connection attribute, such as one of the
     * SQL_ATTR_VSQL_* options, which can only be set before connecting.
     */
    static void setConnectAttr(int dbc, int attribute, int value, Warnings warnings) throws SQLException {
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment v = arena.allocateFrom(JAVA_INT, value);
            call(() -> (short) SET_CONNECT_ATTR.invokeExact(dbc, attribute, v, 0), SQL_HANDLE_DBC, dbc, warnings);
        }
    }

    static void startTran(int dbc, int accessMode, int isolationLevel, Warnings warnings) throws SQLException {
        call(() -> (short) START_TRAN.invokeExact(SQL_HANDLE_DBC, dbc, accessMode, isolationLevel),
                SQL_HANDLE_DBC, dbc, warnings);
    }

    /**
     * Whether the connection has an active transaction (SQLGetDiagField's
     * SQL_DIAG_TRANSACTION_ACTIVE), including one that SQLStartTran started
     * before any statement was executed. It's false if it can't be read,
     * which is only for an invalid handle.
     */
    static boolean transactionActive(int dbc) {
        try (Arena arena = Arena.ofConfined()) {
            // It's zeroed, and it's only written if it succeeds.
            MemorySegment active = arena.allocate(JAVA_INT);
            call(() -> (short) GET_DIAG_FIELD.invokeExact(SQL_HANDLE_DBC, dbc, (short) 0,
                    SQL_DIAG_TRANSACTION_ACTIVE, active, (short) 0, MemorySegment.NULL));
            return active.get(JAVA_INT, 0) != 0;
        }
    }

    static void endTran(int dbc, boolean commit, Warnings warnings) throws SQLException {
        short completion = commit ? SQL_COMMIT : SQL_ROLLBACK;
        call(() -> (short) END_TRAN.invokeExact(SQL_HANDLE_DBC, dbc, completion), SQL_HANDLE_DBC, dbc,
                warnings);
    }

    /**
     * Rolls back to (SQL_SAVEPOINT_NAME_ROLLBACK) or releases
     * (SQL_SAVEPOINT_NAME_RELEASE) a savepoint, which is named by
     * SQL_ATTR_SAVEPOINT_NAME.
     */
    static void endSavepoint(int dbc, String name, short completion, Warnings warnings) throws SQLException {
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment value = utf8(arena, name);
            int length = utf8Length(name);
            call(() -> (short) SET_CONNECT_ATTR.invokeExact(dbc, SQL_ATTR_SAVEPOINT_NAME, value, length),
                    SQL_HANDLE_DBC, dbc);
            call(() -> (short) END_TRAN.invokeExact(SQL_HANDLE_DBC, dbc, completion), SQL_HANDLE_DBC, dbc,
                    warnings);
        }
    }

    /**
     * A string from SQLGetInfo. Each one is at most 128 octets (the longest is
     * the ServerName).
     */
    static String getInfoString(int dbc, short infoType) throws SQLException {
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment value = arena.allocate(129);
            MemorySegment length = arena.allocate(JAVA_SHORT);
            call(() -> (short) GET_INFO.invokeExact(dbc, infoType, value, (short) 129, length), SQL_HANDLE_DBC, dbc);
            return string(value, length.get(JAVA_SHORT, 0));
        }
    }

    /** An SQLSMALLINT from SQLGetInfo. */
    static short getInfoShort(int dbc, short infoType) throws SQLException {
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment value = arena.allocate(JAVA_SHORT);
            call(() -> (short) GET_INFO.invokeExact(dbc, infoType, value, (short) 0, MemorySegment.NULL),
                    SQL_HANDLE_DBC, dbc);
            return value.get(JAVA_SHORT, 0);
        }
    }

    /** An SQLINTEGER from SQLGetInfo. */
    static int getInfoInt(int dbc, short infoType) throws SQLException {
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment value = arena.allocate(JAVA_INT);
            call(() -> (short) GET_INFO.invokeExact(dbc, infoType, value, (short) 0, MemorySegment.NULL),
                    SQL_HANDLE_DBC, dbc);
            return value.get(JAVA_INT, 0);
        }
    }

    /**
     * Whether vsql supports a feature (such as "F401"), or a subfeature (such
     * as "E061" and "05") if subFeatureId isn't null, from SQLGetFeatureInfo.
     * An unknown feature is SQLSTATE HY024.
     */
    static boolean getFeatureInfo(int dbc, String featureId, String subFeatureId) throws SQLException {
        String type = subFeatureId == null ? "FEATURE" : "SUBFEATURE";
        short nts = SQL_NTS;
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment sub = subFeatureId == null ? MemorySegment.NULL : arena.allocateFrom(subFeatureId);
            MemorySegment supported = arena.allocate(JAVA_SHORT);
            MemorySegment t = arena.allocateFrom(type);
            MemorySegment f = arena.allocateFrom(featureId);
            call(() -> (short) GET_FEATURE_INFO.invokeExact(dbc, t, nts, f, nts, sub, nts, supported),
                    SQL_HANDLE_DBC, dbc);
            return supported.get(JAVA_SHORT, 0) != 0;
        }
    }

    /**
     * Describes the dynamic parameters of a prepared statement, from its IPD.
     * The type of a datetime or interval is its concise code (such as
     * SQL_TYPE_DATE or SQL_INTERVAL_DAY), like SQLDescribeCol.
     */
    static Column[] describeParams(int stmt) throws SQLException {
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment desc = arena.allocate(JAVA_INT);
            call(() -> (short) GET_STMT_ATTR.invokeExact(stmt, SQL_ATTR_IMP_PARAM_DESC, desc, 0, MemorySegment.NULL),
                    SQL_HANDLE_STMT, stmt);
            int ipd = desc.get(JAVA_INT, 0);
            MemorySegment count = arena.allocate(JAVA_SHORT);
            call(() -> (short) GET_DESC_FIELD.invokeExact(ipd, (short) 0, SQL_DESC_COUNT, count, 0, MemorySegment.NULL),
                    SQL_HANDLE_DESC, ipd);

            Column[] params = new Column[count.get(JAVA_SHORT, 0)];
            MemorySegment type = arena.allocate(JAVA_SHORT);
            MemorySegment subType = arena.allocate(JAVA_SHORT);
            MemorySegment octetLength = arena.allocate(JAVA_INT);
            MemorySegment precision = arena.allocate(JAVA_SHORT);
            MemorySegment scale = arena.allocate(JAVA_SHORT);
            MemorySegment nullable = arena.allocate(JAVA_SHORT);
            MemorySegment length = arena.allocate(JAVA_INT);
            for (short i = 1; i <= params.length; i++) {
                short record = i;
                call(() -> (short) GET_DESC_REC.invokeExact(ipd, record, MemorySegment.NULL, (short) 0,
                        MemorySegment.NULL, type, subType, octetLength, precision, scale, nullable),
                        SQL_HANDLE_DESC, ipd);
                call(() -> (short) GET_DESC_FIELD.invokeExact(ipd, record, SQL_DESC_LENGTH, length, 0,
                        MemorySegment.NULL), SQL_HANDLE_DESC, ipd);
                short t = type.get(JAVA_SHORT, 0);
                short concise = switch (t) {
                    case SQL_DATETIME -> (short) (90 + subType.get(JAVA_SHORT, 0));
                    case SQL_INTERVAL -> (short) (100 + subType.get(JAVA_SHORT, 0));
                    default -> t;
                };
                params[i - 1] = Column.ofDescriptor(concise, octetLength.get(JAVA_INT, 0), length.get(JAVA_INT, 0),
                        precision.get(JAVA_SHORT, 0), scale.get(JAVA_SHORT, 0), nullable(nullable));
            }
            return params;
        }
    }

    /**
     * Opens a cursor on stmt with SQLGetTypeInfo for every data type, see
     * VsqlDatabaseMetaData.getTypeInfo.
     */
    static void getTypeInfo(int stmt) throws SQLException {
        call(() -> (short) GET_TYPE_INFO.invokeExact(stmt, SQL_ALL_TYPES), SQL_HANDLE_STMT, stmt);
    }

    /**
     * Names the cursor of a statement with SQLSetCursorName. The name is an
     * identifier (so c and C are the same cursor).
     */
    static void setCursorName(int stmt, String name) throws SQLException {
        int length = name == null ? 0 : utf8Length(name);
        if (length > Short.MAX_VALUE) {
            throw Errors.sql("HY090", "the cursor name is too long");
        }
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment value = name == null ? MemorySegment.NULL : utf8(arena, name);
            call(() -> (short) SET_CURSOR_NAME.invokeExact(stmt, value, (short) length), SQL_HANDLE_STMT, stmt);
        }
    }

    /**
     * The name of the cursor of a statement, from SQLGetCursorName. A
     * statement that wasn't given one has a unique name that starts with
     * "SQL_CUR".
     */
    static String getCursorName(int stmt) throws SQLException {
        int size = 129;
        while (true) {
            Arena arena = Arena.ofConfined();
            try {
                MemorySegment value = arena.allocate(size);
                MemorySegment length = arena.allocate(JAVA_SHORT);
                short bufferLength = (short) size;
                call(() -> (short) GET_CURSOR_NAME.invokeExact(stmt, value, bufferLength, length),
                        SQL_HANDLE_STMT, stmt);
                // Otherwise, it was truncated.
                int n = length.get(JAVA_SHORT, 0);
                if (n < size) {
                    return string(value, n);
                }
                size = n + 1;
            } finally {
                arena.close();
            }
        }
    }

    /**
     * A name argument of a catalog routine (such as SQLTables), which is a
     * null pointer for null.
     */
    private static MemorySegment name(Arena arena, String name) {
        return name == null ? MemorySegment.NULL : utf8(arena, name);
    }

    /** The length of a name argument of a catalog routine. */
    private static short nameLength(String name) throws SQLException {
        if (name == null) {
            return 0;
        }
        int length = utf8Length(name);
        if (length > Short.MAX_VALUE) {
            throw Errors.sql("HY090", "the name is too long");
        }
        return (short) length;
    }

    /**
     * Opens a cursor on stmt with SQLTables. Each name (and the table types)
     * can be null, see VsqlDatabaseMetaData.getTables.
     */
    static void tables(int stmt, String catalog, String schema, String table, String tableTypes)
            throws SQLException {
        Arena arena = Arena.ofConfined();
        try {
            MemorySegment catalogName = name(arena, catalog);
            short catalogLength = nameLength(catalog);
            MemorySegment schemaName = name(arena, schema);
            short schemaLength = nameLength(schema);
            MemorySegment tableName = name(arena, table);
            short tableLength = nameLength(table);
            MemorySegment tableTypesName = name(arena, tableTypes);
            short tableTypesLength = nameLength(tableTypes);
            call(() -> (short) TABLES.invokeExact(stmt, catalogName, catalogLength, schemaName, schemaLength,
                    tableName, tableLength, tableTypesName, tableTypesLength), SQL_HANDLE_STMT, stmt);
        } finally {
            arena.close();
        }
    }

    /** Opens a cursor on stmt with SQLColumns. */
    static void columns(int stmt, String catalog, String schema, String table, String column) throws SQLException {
        Arena arena = Arena.ofConfined();
        try {
            MemorySegment catalogName = name(arena, catalog);
            short catalogLength = nameLength(catalog);
            MemorySegment schemaName = name(arena, schema);
            short schemaLength = nameLength(schema);
            MemorySegment tableName = name(arena, table);
            short tableLength = nameLength(table);
            MemorySegment columnName = name(arena, column);
            short columnLength = nameLength(column);
            call(() -> (short) COLUMNS.invokeExact(stmt, catalogName, catalogLength, schemaName, schemaLength,
                    tableName, tableLength, columnName, columnLength), SQL_HANDLE_STMT, stmt);
        } finally {
            arena.close();
        }
    }

    /** Opens a cursor on stmt with SQLPrimaryKeys. */
    static void primaryKeys(int stmt, String catalog, String schema, String table) throws SQLException {
        Arena arena = Arena.ofConfined();
        try {
            MemorySegment catalogName = name(arena, catalog);
            short catalogLength = nameLength(catalog);
            MemorySegment schemaName = name(arena, schema);
            short schemaLength = nameLength(schema);
            MemorySegment tableName = name(arena, table);
            short tableLength = nameLength(table);
            call(() -> (short) PRIMARY_KEYS.invokeExact(stmt, catalogName, catalogLength, schemaName, schemaLength,
                    tableName, tableLength), SQL_HANDLE_STMT, stmt);
        } finally {
            arena.close();
        }
    }

    /**
     * Opens a cursor on stmt with SQLForeignKeys, for the foreign keys that
     * reference the primary key of a table (pkTable), the foreign keys of a
     * table (fkTable), or both.
     */
    static void foreignKeys(int stmt, String pkCatalog, String pkSchema, String pkTable, String fkCatalog,
            String fkSchema, String fkTable) throws SQLException {
        Arena arena = Arena.ofConfined();
        try {
            MemorySegment pkCatalogName = name(arena, pkCatalog);
            short pkCatalogLength = nameLength(pkCatalog);
            MemorySegment pkSchemaName = name(arena, pkSchema);
            short pkSchemaLength = nameLength(pkSchema);
            MemorySegment pkTableName = name(arena, pkTable);
            short pkTableLength = nameLength(pkTable);
            MemorySegment fkCatalogName = name(arena, fkCatalog);
            short fkCatalogLength = nameLength(fkCatalog);
            MemorySegment fkSchemaName = name(arena, fkSchema);
            short fkSchemaLength = nameLength(fkSchema);
            MemorySegment fkTableName = name(arena, fkTable);
            short fkTableLength = nameLength(fkTable);
            call(() -> (short) FOREIGN_KEYS.invokeExact(stmt, pkCatalogName, pkCatalogLength, pkSchemaName,
                    pkSchemaLength, pkTableName, pkTableLength, fkCatalogName, fkCatalogLength, fkSchemaName,
                    fkSchemaLength, fkTableName, fkTableLength), SQL_HANDLE_STMT, stmt);
        } finally {
            arena.close();
        }
    }

    /**
     * Opens a cursor on stmt with SQLSpecialColumns, for the columns that
     * identify a row (SQL_BEST_ROWID).
     */
    static void specialColumns(int stmt, String catalog, String schema, String table, short scope,
            short nullable) throws SQLException {
        Arena arena = Arena.ofConfined();
        try {
            MemorySegment catalogName = name(arena, catalog);
            short catalogLength = nameLength(catalog);
            MemorySegment schemaName = name(arena, schema);
            short schemaLength = nameLength(schema);
            MemorySegment tableName = name(arena, table);
            short tableLength = nameLength(table);
            call(() -> (short) SPECIAL_COLUMNS.invokeExact(stmt, SQL_BEST_ROWID, catalogName, catalogLength,
                    schemaName, schemaLength, tableName, tableLength, scope, nullable), SQL_HANDLE_STMT, stmt);
        } finally {
            arena.close();
        }
    }

    static void execDirect(int stmt, String sql, Warnings warnings) throws SQLException {
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment value = utf8(arena, sql);
            int length = utf8Length(sql);
            call(() -> (short) EXEC_DIRECT.invokeExact(stmt, value, length), SQL_HANDLE_STMT, stmt, warnings);
        }
    }

    static void prepare(int stmt, String sql, Warnings warnings) throws SQLException {
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment value = utf8(arena, sql);
            int length = utf8Length(sql);
            call(() -> (short) PREPARE.invokeExact(stmt, value, length), SQL_HANDLE_STMT, stmt, warnings);
        }
    }

    /**
     * Executes the prepared statement with the parameters, which are bound for
     * this execution only: their memory is freed when SQLExecute returns, so
     * they're unbound so that libvsql never reads them again.
     */
    static void execute(int stmt, Param[] params, Warnings warnings) throws SQLException {
        try (Arena arena = Arena.ofConfined()) {
            try {
                MemorySegment inds = arena.allocate(JAVA_INT, Math.max(params.length, 1));
                for (int i = 0; i < params.length; i++) {
                    Param p = params[i];
                    MemorySegment ind = inds.asSlice((long) i * JAVA_INT.byteSize(), JAVA_INT.byteSize());
                    MemorySegment value;
                    int bufferLength;
                    switch (p.value()) {
                        case null -> {
                            ind.set(JAVA_INT, 0, SQL_NULL_DATA);
                            value = MemorySegment.NULL;
                            bufferLength = 0;
                        }
                        case Long l -> {
                            value = arena.allocateFrom(JAVA_LONG, l);
                            bufferLength = 8;
                        }
                        case Double d -> {
                            value = arena.allocateFrom(JAVA_DOUBLE, d);
                            bufferLength = 8;
                        }
                        case String s -> {
                            byte[] bytes = s.getBytes(StandardCharsets.UTF_8);
                            value = arena.allocateFrom(JAVA_BYTE, bytes.length == 0 ? new byte[1] : bytes);
                            bufferLength = bytes.length;
                            // A length must be greater than zero, an empty
                            // string is given null terminated.
                            ind.set(JAVA_INT, 0, bytes.length == 0 ? SQL_NTS : bytes.length);
                        }
                        case byte[] b -> {
                            // A length must be greater than zero, so an
                            // empty binary string is null terminated (its
                            // first octet is 0), like an empty string.
                            value = arena.allocateFrom(JAVA_BYTE, b.length == 0 ? new byte[1] : b);
                            bufferLength = b.length;
                            ind.set(JAVA_INT, 0, b.length == 0 ? SQL_NTS : b.length);
                        }
                        default -> throw new IllegalArgumentException("vsql: parameter " + p.value());
                    }
                    short number = (short) (i + 1);
                    MemorySegment v = value;
                    int n = bufferLength;
                    call(() -> (short) BIND_PARAMETER.invokeExact(stmt, number, SQL_PARAM_MODE_IN,
                            p.valueType(), p.parameterType(), p.columnSize(), p.decimalDigits(), v, n, ind),
                            SQL_HANDLE_STMT, stmt);
                }
                call(() -> (short) EXECUTE.invokeExact(stmt), SQL_HANDLE_STMT, stmt, warnings);
            } finally {
                if (params.length > 0) {
                    call(() -> (short) FREE_STMT.invokeExact(stmt, SQL_RESET_PARAMS));
                }
            }
        }
    }

    static long rowCount(int stmt) throws SQLException {
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment n = arena.allocate(JAVA_INT);
            call(() -> (short) ROW_COUNT.invokeExact(stmt, n), SQL_HANDLE_STMT, stmt);
            return n.get(JAVA_INT, 0);
        }
    }

    static int numResultCols(int stmt) throws SQLException {
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment n = arena.allocate(JAVA_SHORT);
            call(() -> (short) NUM_RESULT_COLS.invokeExact(stmt, n), SQL_HANDLE_STMT, stmt);
            return n.get(JAVA_SHORT, 0);
        }
    }

    /** Describes a column (starting at 1). */
    static Column describeCol(int stmt, int number) throws SQLException {
        int size = 129;
        while (true) {
            Arena arena = Arena.ofConfined();
            try {
                MemorySegment name = arena.allocate(size);
                MemorySegment nameLength = arena.allocate(JAVA_SHORT);
                MemorySegment dataType = arena.allocate(JAVA_SHORT);
                MemorySegment columnSize = arena.allocate(JAVA_INT);
                MemorySegment decimalDigits = arena.allocate(JAVA_SHORT);
                MemorySegment nullable = arena.allocate(JAVA_SHORT);
                short bufferLength = (short) size;
                call(() -> (short) DESCRIBE_COL.invokeExact(stmt, (short) number, name, bufferLength, nameLength,
                        dataType, columnSize, decimalDigits, nullable), SQL_HANDLE_STMT, stmt);

                // Otherwise, the name was truncated.
                int n = nameLength.get(JAVA_SHORT, 0);
                if (n < size) {
                    return new Column(string(name, n), dataType.get(JAVA_SHORT, 0), columnSize.get(JAVA_INT, 0),
                            decimalDigits.get(JAVA_SHORT, 0), nullable(nullable));
                }
                size = n + 1;
            } finally {
                arena.close();
            }
        }
    }

    static void closeCursor(int stmt, Warnings warnings) throws SQLException {
        call(() -> (short) CLOSE_CURSOR.invokeExact(stmt), SQL_HANDLE_STMT, stmt, warnings);
    }

    /**
     * Sets an INTEGER statement attribute (libvsql reads it before
     * SQLSetStmtAttr returns).
     */
    static void setStmtAttr(int stmt, int attribute, int value) throws SQLException {
        Arena arena = Arena.ofConfined();
        try {
            MemorySegment v = arena.allocateFrom(JAVA_INT, value);
            call(() -> (short) SET_STMT_ATTR.invokeExact(stmt, attribute, v, 0), SQL_HANDLE_STMT, stmt);
        } finally {
            arena.close();
        }
    }

    /**
     * Moves a scrollable cursor (see SQLFetchScroll) without reading the row.
     * It's false if there's no row there.
     */
    static boolean scroll(int stmt, short orientation, int offset, Warnings warnings) throws SQLException {
        short rc = call(() -> (short) FETCH_SCROLL.invokeExact(stmt, orientation, offset));
        if (rc == SQL_NO_DATA) {
            return false;
        }
        check(rc, SQL_HANDLE_STMT, stmt, warnings);
        return true;
    }

    /**
     * Fetcher reads the rows of a cursor. Its buffers are allocated once and
     * reused for every row (rather than an Arena for each row). A larger
     * buffer for a long value (up to KEEP octets) is kept, so that the next
     * value that long is read with one SQLGetData.
     *
     * <p>The memory is freed by the garbage collector when the Fetcher (and so
     * its result set) is unreachable: a result set can be used by more than
     * one thread (one at a time), so it can't be a confined Arena, and nothing
     * can use the memory after it's freed. libvsql only writes to the buffers
     * during SQLGetData, it doesn't keep them.
     *
     * <p>A Fetcher with a rowset size reads that many rows with each SQLFetch
     * instead: each column is bound (SQLBindCol) to an array with an element
     * for each row of the rowset, so a row is read without any downcalls. That
     * needs every value to fit in its element, so a column that can be longer
     * than WIDTH octets (such as a CLOB or BLOB) is read with SQLGetData. The
     * columns stay bound (and libvsql keeps the arrays) until unbind, which
     * the result set calls before its cursor is closed.
     */
    static final class Fetcher {
        private static final int SIZE = 256;
        private static final int KEEP = 1 << 20;

        /** The rows of a rowset if the fetch size isn't set. */
        static final int ROWSET = 64;

        /** The longest element of a bound column, in octets. */
        static final int WIDTH = 4096;

        private final int stmt;
        private final Column[] columns;
        private final MemorySegment ind;
        private final MemorySegment number;
        // At least SIZE octets (and at most KEEP), it's replaced by a larger
        // one when a value needs it.
        private MemorySegment buf;

        // The number of rows of a rowset, or 0 to read each row with
        // SQLGetData. The arrays are allocated (and the columns bound) by the
        // first next.
        private final int rowset;
        private final int[] widths;
        private MemorySegment[] data;
        private MemorySegment[] lengths;
        private MemorySegment status;
        // The rows of the rowset that can be read, the next of them, and the
        // error of the row after them (if it couldn't be fetched).
        private int rows;
        private int row;
        private SQLException rowError;

        Fetcher(int stmt, Column[] columns) {
            this(stmt, columns, 0);
        }

        /**
         * A Fetcher that reads rowsets of up to rowset rows (fewer if the
         * arrays of that many rows would be more than KEEP octets), or 0 for
         * SQLGetData. It can only be used for a cursor that isn't scrollable,
         * because it only fetches the next rowset.
         */
        Fetcher(int stmt, Column[] columns, int rowset) {
            this.stmt = stmt;
            this.columns = columns;
            Arena arena = Arena.ofAuto();
            ind = arena.allocate(JAVA_INT);
            number = arena.allocate(JAVA_LONG);
            buf = arena.allocate(SIZE);
            widths = new int[columns.length];
            int width = 0;
            for (int i = 0; i < columns.length; i++) {
                widths[i] = width(columns[i]);
                if (widths[i] == 0) {
                    rowset = 0;
                }
                width += widths[i] + 4;
            }
            this.rowset = Math.min(rowset, KEEP / Math.max(width, 1));
        }

        /**
         * The octets of an element of a column's array (see Fetcher), or 0 if
         * a value can be longer than WIDTH (or the size isn't known). A string
         * is null terminated, and a value that's read as a string (such as a
         * DECIMAL or a TIMESTAMP) is its literal.
         */
        static int width(Column c) {
            int width = switch (c.kind()) {
                case INTEGER, DOUBLE -> 8;
                case REAL -> 4;
                case BINARY -> c.dataType() == SQL_BLOB ? 0 : c.size();
                case TEXT -> switch (c.dataType()) {
                    case SQL_CLOB -> 0;
                    case SQL_CHAR, SQL_VARCHAR -> c.size() > 0 ? c.size() + 1 : 0;
                    case SQL_BOOLEAN -> 16;
                    default -> c.size() > 0 ? c.size() + 64 : 0;
                };
            };
            return width > 0 && width <= WIDTH ? width : 0;
        }

        /** Whether the columns are bound and read in rowsets. */
        boolean rowsets() {
            return rowset > 0;
        }

        /**
         * Binds each column to an array of rowset elements, and the status of
         * each row (in the IRD).
         */
        private void bind() throws SQLException {
            Arena arena = Arena.ofAuto();
            data = new MemorySegment[columns.length];
            lengths = new MemorySegment[columns.length];
            status = arena.allocate(JAVA_INT, rowset);
            setDescField(SQL_ATTR_APP_ROW_DESC, SQL_DESC_ARRAY_SIZE, arena.allocateFrom(JAVA_INT, rowset));
            setDescField(SQL_ATTR_IMP_ROW_DESC, SQL_DESC_ARRAY_STATUS_POINTER, status);
            for (int i = 0; i < columns.length; i++) {
                short type = switch (columns[i].kind()) {
                    case INTEGER -> SQL_BIGINT;
                    case DOUBLE -> SQL_DOUBLE;
                    case REAL -> SQL_REAL;
                    case TEXT -> SQL_CHAR;
                    case BINARY -> SQL_BINARY;
                };
                short n = (short) (i + 1);
                MemorySegment array = arena.allocate((long) widths[i] * rowset, 8);
                MemorySegment length = arena.allocate(JAVA_INT, rowset);
                int width = widths[i];
                data[i] = array;
                lengths[i] = length;
                call(() -> (short) BIND_COL.invokeExact(stmt, n, type, array, width, length), SQL_HANDLE_STMT, stmt);
            }
        }

        /**
         * Unbinds the columns (and the status of each row), so that libvsql
         * doesn't use the arrays after they're freed.
         */
        void unbind() throws SQLException {
            if (data == null) {
                return;
            }
            data = null;
            Arena arena = Arena.ofConfined();
            try {
                call(() -> (short) FREE_STMT.invokeExact(stmt, SQL_UNBIND), SQL_HANDLE_STMT, stmt);
                setDescField(SQL_ATTR_APP_ROW_DESC, SQL_DESC_ARRAY_SIZE, arena.allocateFrom(JAVA_INT, 1));
                setDescField(SQL_ATTR_IMP_ROW_DESC, SQL_DESC_ARRAY_STATUS_POINTER, MemorySegment.NULL);
            } finally {
                arena.close();
            }
        }

        /**
         * Sets a header field of the statement's ARD or IRD (descriptor). The
         * value of an integer field is in value, and a pointer field is value
         * itself.
         */
        private void setDescField(int descriptor, short field, MemorySegment value) throws SQLException {
            Arena arena = Arena.ofConfined();
            try {
                MemorySegment handle = arena.allocate(JAVA_INT);
                call(() -> (short) GET_STMT_ATTR.invokeExact(stmt, descriptor, handle, 0, MemorySegment.NULL),
                        SQL_HANDLE_STMT, stmt);
                int desc = handle.get(JAVA_INT, 0);
                call(() -> (short) SET_DESC_FIELD.invokeExact(desc, (short) 0, field, value, 0), SQL_HANDLE_DESC,
                        desc);
            } finally {
                arena.close();
            }
        }

        /**
         * Fetches the next rowset (see next), it's false after the last row.
         * The rows up to the first one that couldn't be fetched can be read,
         * and then that row is an error. It's an error now if the first row
         * couldn't be fetched. The warnings of a fetch without an error row are
         * added to warnings.
         */
        private boolean fetchRowset(Warnings warnings) throws SQLException {
            if (data == null) {
                bind();
            }
            short rc = call(() -> (short) FETCH.invokeExact(stmt));
            if (rc == SQL_NO_DATA) {
                return false;
            }
            check(rc, SQL_HANDLE_STMT, stmt);
            row = 0;
            rows = 0;
            while (rows < rowset && status.getAtIndex(JAVA_INT, rows) != SQL_ROW_NO_ROW) {
                if (status.getAtIndex(JAVA_INT, rows) == SQL_ROW_ERROR) {
                    rowError = rowError(diagnostics(SQL_HANDLE_STMT, stmt));
                    break;
                }
                rows++;
            }
            if (rows == 0) {
                throw rowError();
            }
            if (rowError == null) {
                check(rc, SQL_HANDLE_STMT, stmt, warnings);
            }
            return true;
        }

        /**
         * The error of a row from the diagnostics of a fetch, which can start
         * with warnings (such as the 01000 for the rows that couldn't be
         * fetched).
         */
        static SQLException rowError(SQLException diagnostics) {
            for (SQLException e = diagnostics; e != null; e = e.getNextException()) {
                if (!e.getSQLState().startsWith("01")) {
                    return e;
                }
            }
            return diagnostics;
        }

        private SQLException rowError() {
            SQLException e = rowError;
            rowError = null;
            return e;
        }

        /** A row of the rowset (see next). */
        private Object[] rowsetRow(int r) throws SQLException {
            Object[] values = new Object[columns.length];
            for (int i = 0; i < columns.length; i++) {
                int length = lengths[i].getAtIndex(JAVA_INT, r);
                if (length == SQL_NULL_DATA) {
                    continue;
                }
                long offset = (long) r * widths[i];
                Column.Kind kind = columns[i].kind();
                if (length >= widths[i] && (kind == Column.Kind.TEXT || length > widths[i])) {
                    throw Errors.sql("HY000", "vsql: the value of " + columns[i].name() + " is longer than "
                            + widths[i] + " octets");
                }
                values[i] = switch (kind) {
                    case INTEGER -> data[i].get(JAVA_LONG, offset);
                    case DOUBLE -> data[i].get(JAVA_DOUBLE, offset);
                    case REAL -> data[i].get(JAVA_FLOAT, offset);
                    case TEXT -> new String(data[i].asSlice(offset, length).toArray(JAVA_BYTE),
                            StandardCharsets.UTF_8);
                    case BINARY -> data[i].asSlice(offset, length).toArray(JAVA_BYTE);
                };
            }
            return values;
        }

        /**
         * A buffer of at least size octets. One that's larger than KEEP is
         * only used for one value, so a result set doesn't hold on to the
         * memory of its longest value.
         */
        private MemorySegment buffer(int size) {
            if (buf.byteSize() >= size) {
                return buf;
            }
            MemorySegment b = Arena.ofAuto().allocate(size);
            if (size <= KEEP) {
                buf = b;
            }
            return b;
        }

        /**
         * Fetches the next row, it's null after the last row. Each column is
         * read as its kind (see Column.kind): a Long, Double, Float, String or
         * byte[], or null for a NULL. The warnings of SQLFetch and
         * SQLGetData are added to warnings (which can be null), other than the
         * 01004 of reading a long value in pieces.
         */
        Object[] next(Warnings warnings) throws SQLException {
            if (rowset > 0) {
                if (row == rows) {
                    if (rowError != null) {
                        throw rowError();
                    }
                    if (!fetchRowset(warnings)) {
                        return null;
                    }
                }
                return rowsetRow(row++);
            }
            short rc = call(() -> (short) FETCH.invokeExact(stmt));
            if (rc == SQL_NO_DATA) {
                return null;
            }
            check(rc, SQL_HANDLE_STMT, stmt, warnings);
            return read(warnings);
        }

        /**
         * Moves a scrollable cursor (see SQLFetchScroll) and fetches the row,
         * it's null if there's no row there (see next).
         */
        Object[] scroll(short orientation, int offset, Warnings warnings) throws SQLException {
            return Native.scroll(stmt, orientation, offset, warnings) ? read(warnings) : null;
        }

        /** The row the cursor is on (see next). */
        private Object[] read(Warnings warnings) throws SQLException {
            Object[] row = new Object[columns.length];
            for (int i = 0; i < columns.length; i++) {
                short n = (short) (i + 1);
                row[i] = switch (columns[i].kind()) {
                    case INTEGER -> {
                        call(() -> (short) GET_DATA.invokeExact(stmt, n, SQL_BIGINT, number, 8, ind),
                                SQL_HANDLE_STMT, stmt, warnings);
                        yield ind.get(JAVA_INT, 0) == SQL_NULL_DATA ? null : (Object) number.get(JAVA_LONG, 0);
                    }
                    case DOUBLE -> {
                        call(() -> (short) GET_DATA.invokeExact(stmt, n, SQL_DOUBLE, number, 8, ind),
                                SQL_HANDLE_STMT, stmt, warnings);
                        yield ind.get(JAVA_INT, 0) == SQL_NULL_DATA ? null : (Object) number.get(JAVA_DOUBLE, 0);
                    }
                    case REAL -> {
                        call(() -> (short) GET_DATA.invokeExact(stmt, n, SQL_REAL, number, 4, ind),
                                SQL_HANDLE_STMT, stmt, warnings);
                        yield ind.get(JAVA_INT, 0) == SQL_NULL_DATA ? null : (Object) number.get(JAVA_FLOAT, 0);
                    }
                    case TEXT -> getString(n, warnings);
                    case BINARY -> getBytes(n, warnings);
                };
            }
            return row;
        }

        /**
         * Reads a column as SQL_CHAR, it's null for a NULL. A string that
         * doesn't fit in the buffer is read in two pieces: the rest of it is
         * read into a buffer that's at least the size of the rest. The 01004
         * (string data, right truncation) of the first piece isn't a warning
         * for the application, but any other warning is added to warnings.
         */
        private String getString(short n, Warnings warnings) throws SQLException {
            MemorySegment b = buf;
            int size = (int) b.byteSize();
            short rc = call(() -> (short) GET_DATA.invokeExact(stmt, n, SQL_CHAR, b, size, ind));
            check(rc, SQL_HANDLE_STMT, stmt);
            int length = ind.get(JAVA_INT, 0);
            if (length == SQL_NULL_DATA) {
                check(rc, SQL_HANDLE_STMT, stmt, warnings);
                return null;
            }
            if (length < size) {
                check(rc, SQL_HANDLE_STMT, stmt, warnings);
                return string(b, length);
            }

            // The string (length) didn't fit, so the buffer has a null
            // terminated piece of it. The piece is always size - 1 octets: it
            // isn't read up to the first 0 octet, because the string can
            // contain U+0000. It can end in the middle of a UTF-8 character, so
            // the octets are decoded at the end.
            java.io.ByteArrayOutputStream s = new java.io.ByteArrayOutputStream(length);
            s.writeBytes(b.asSlice(0, size - 1).toArray(JAVA_BYTE));
            MemorySegment rest = buffer(length - (size - 1) + 1);
            int restSize = (int) rest.byteSize();
            call(() -> (short) GET_DATA.invokeExact(stmt, n, SQL_CHAR, rest, restSize, ind), SQL_HANDLE_STMT, stmt,
                    warnings);
            s.writeBytes(rest.asSlice(0, ind.get(JAVA_INT, 0)).toArray(JAVA_BYTE));
            return s.toString(StandardCharsets.UTF_8);
        }

        /**
         * Reads a column as SQL_BINARY, it's null for a NULL. A value that
         * doesn't fit in the buffer is read in two pieces (like getString, but
         * there's no null terminator), and its warnings are added to warnings
         * the same way.
         */
        private byte[] getBytes(short n, Warnings warnings) throws SQLException {
            MemorySegment b = buf;
            int size = (int) b.byteSize();
            short rc = call(() -> (short) GET_DATA.invokeExact(stmt, n, SQL_BINARY, b, size, ind));
            check(rc, SQL_HANDLE_STMT, stmt);
            int length = ind.get(JAVA_INT, 0);
            if (length == SQL_NULL_DATA) {
                check(rc, SQL_HANDLE_STMT, stmt, warnings);
                return null;
            }
            if (length <= size) {
                check(rc, SQL_HANDLE_STMT, stmt, warnings);
                return b.asSlice(0, length).toArray(JAVA_BYTE);
            }

            // The value (length) didn't fit, so the buffer is full.
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream(length);
            out.writeBytes(b.toArray(JAVA_BYTE));
            MemorySegment rest = buffer(length - size);
            int restSize = (int) rest.byteSize();
            call(() -> (short) GET_DATA.invokeExact(stmt, n, SQL_BINARY, rest, restSize, ind), SQL_HANDLE_STMT, stmt,
                    warnings);
            out.writeBytes(rest.asSlice(0, ind.get(JAVA_INT, 0)).toArray(JAVA_BYTE));
            return out.toByteArray();
        }
    }
}
