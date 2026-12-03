# vsql-java

A JDBC driver for [vsql](https://github.com/elliotchance/vsql), a single file or
in-memory SQL database. libvsql (the vsql library) is in the jar for Linux,
macOS (x86-64 and ARM64) and Windows (x86-64), so there's nothing else to
install.

```xml
<dependency>
  <groupId>io.github.elliotchance</groupId>
  <artifactId>vsql</artifactId>
  <version>1.0.0</version>
</dependency>
```

```java
try (Connection conn = DriverManager.getConnection("jdbc:vsql:test.vsql")) {
    try (Statement s = conn.createStatement()) {
        s.execute("CREATE TABLE foo (x INTEGER, y VARCHAR(10))");
    }
    try (PreparedStatement s = conn.prepareStatement("INSERT INTO foo (x, y) VALUES (?, ?)")) {
        s.setInt(1, 1);
        s.setString(2, "a");
        s.executeUpdate();
    }
    try (Statement s = conn.createStatement(); ResultSet rs = s.executeQuery("SELECT x, y FROM foo")) {
        while (rs.next()) {
            System.out.println(rs.getInt("x") + " " + rs.getString("y"));
        }
    }
}
```

The URL is `jdbc:vsql:` and the path of the database file (it's created if it
doesn't exist), or `jdbc:vsql::memory:` for a database that only exists for the
life of the connection. `VsqlDataSource` is a `DataSource` for a URL (such as
for a connection pool).

The database is a catalog, named by the file name without its extension (such
as `test` for `test.vsql`, or `:memory:`). `conn.setSchema()` changes the
schema of unqualified table names (`PUBLIC` by default), and the name is exact
(as `conn.getSchema()` returns it), so `CREATE SCHEMA foo` is `"FOO"`.
`conn.setCatalog()` changes the current catalog. A schema or catalog that
doesn't exist is SQLSTATE `3F000` or `3D000`.

A connection's initial settings can be connection properties, in the
`Properties` or after the path in the URL, each after a `;` (so a path that
contains a `;` can't be in a URL):

```java
DriverManager.getConnection("jdbc:vsql:test.vsql;readOnly=true;autoCommit=false");
```

| Property               | Values                                                                  | Default          |
|------------------------|-------------------------------------------------------------------------|------------------|
| `autoCommit`           | `true`, `false`                                                         | `true`           |
| `readOnly`             | `true`, `false`                                                         | `false`          |
| `transactionIsolation` | `READ_UNCOMMITTED`, `READ_COMMITTED`, `REPEATABLE_READ`, `SERIALIZABLE` | `SERIALIZABLE` (or `isolationLevel`) |
| `lockTimeout`          | milliseconds, `0` doesn't wait                                          | `5000`           |
| `createIndexTimeout`   | milliseconds                                                            | `60000`          |
| `isolationLevel`       | `READ_UNCOMMITTED`, `READ_COMMITTED`, `REPEATABLE_READ`, `SERIALIZABLE` | `SERIALIZABLE`   |
| `cacheSize`            | pages, `0` keeps none                                                   | `2000`           |
| `pageSize`             | octets, `17` to `65535`                                                 | `4096`           |
| `fullFsync`            | `true`, `false`                                                         | `false`          |

The last six are vsql's connection options, which are set before connecting:

- `lockTimeout` is how long a `SERIALIZABLE` transaction waits for another
  connection before it fails with SQLSTATE `40001`.
- `createIndexTimeout` is how long `CREATE INDEX` waits before it fails with
  `55P03`.
- `isolationLevel` is vsql's default isolation level: the isolation level of
  the statements that are executed with auto-commit on, and the default
  `transactionIsolation`. As the default, `READ_UNCOMMITTED` makes connecting
  to a new file or `:memory:` fail with `08001`
  ([vsql#1947](https://github.com/elliotchance/vsql/issues/1947)).
- `cacheSize` is how many pages of the file are kept in memory.
- `pageSize` is only used for a new file or `:memory:`.
- `fullFsync` syncs with `F_FULLFSYNC` on macOS, which is slower but durable.

A value that vsql doesn't allow (such as a negative timeout, or a page size of
`16`) is SQLSTATE `HY024` when connecting.

A property in the URL replaces the same property in the `Properties` (or the
one set on a `VsqlDataSource`, which has a setter for each). An invalid value,
or an unknown property in the URL, is SQLSTATE `08001`. Unknown properties in
the `Properties` are ignored, since they often have others (such as `user` and
`password`, vsql doesn't have users).

See [example/Example.java](example/Example.java) for a complete program, and the
[package documentation](src/main/java/io/github/elliotchance/vsql/package-info.java)
for the Java type of each SQL type.

## Requirements

Java 22 or later. libvsql is called with the
[Foreign Function and Memory API](https://openjdk.org/jeps/454), which needs
native access to be enabled, otherwise the JVM prints a warning (and future
versions will refuse):

```sh
java --enable-native-access=ALL-UNNAMED ...
```

The libraries work on Linux with glibc 2.17 or later, macOS 11 or later, and
Windows 10 or later. vsql doesn't have Windows ARM64 C yet.

## Transactions

Auto-commit is on: each statement is committed when it finishes (or when its
result set is closed). With `conn.setAutoCommit(false)`, the first statement
starts a transaction, which is ended by `conn.commit()` or `conn.rollback()`,
and can have savepoints:

```java
conn.setAutoCommit(false);
s.execute("INSERT INTO foo (x) VALUES (1)");
Savepoint sp = conn.setSavepoint();
s.execute("INSERT INTO foo (x) VALUES (2)");
conn.rollback(sp); // only 1 is inserted
conn.commit();
```

An error that rolls back the transaction (such as a `40001` serialization
failure) also ends it, and the next statement starts a new one. `COMMIT` and
`ROLLBACK` can't be executed as SQL: use `commit()` and `rollback()`.

Each transaction has the isolation level of `conn.setTransactionIsolation()`
(`SERIALIZABLE` by default, or the `isolationLevel` connection property), and
is `READ ONLY` (changing data is SQLSTATE `25006`) if `conn.setReadOnly(true)`.
vsql runs `READ UNCOMMITTED` as `READ COMMITTED` (and it must be read only),
and `REPEATABLE READ` as `SERIALIZABLE`. Statements that are executed with
auto-commit on are also `READ ONLY` if `conn.setReadOnly(true)`, and have
vsql's default isolation level (`SERIALIZABLE`, unless `isolationLevel` changes
it).

With one connection nothing ever waits. A `SERIALIZABLE` transaction only
waits for another connection's transaction on the same file: vsql allows one
`READ WRITE` `SERIALIZABLE` transaction at a time, and the others wait for up
to `lockTimeout` (5 seconds), then fail with SQLSTATE `40001`. Connections in
separate threads or processes just take turns, but two connections used from
the same thread while one holds a write transaction always time out. An app
that shares a file with long transactions can use `READ_COMMITTED`, which
never waits, but its commit fails straight away with `40001` if a
`SERIALIZABLE` transaction is changing data. Either way, retry on `40001`.

## Positioned updates

A statement's cursor can be named with `setCursorName()` before it's executed,
so that a positioned `UPDATE` or `DELETE` (`WHERE CURRENT OF`) on another
statement of the connection can change the row that its result set is on:

```java
Statement s = conn.createStatement();
s.setCursorName("c");
ResultSet rs = s.executeQuery("SELECT x FROM foo FOR UPDATE");
try (Statement u = conn.createStatement()) {
    while (rs.next()) {
        u.executeUpdate("UPDATE foo SET x = x + 1 WHERE CURRENT OF c");
    }
}
```

The name is an identifier (so `c` is the same cursor as `C`, but not as
`"c"`), and two statements of a connection can't have the same one.
`rs.getCursorName()` is the name as it was given, or a unique one that starts
with `SQL_CUR` if the statement wasn't given one. A positioned
statement can only be prepared (`prepareStatement()`) while the cursor is open,
and it can't be executed again once the cursor's statement has executed
something else. With auto-commit on, the changes are committed when the result
set is closed (or after its last row).

## Types

| SQL                        | `getObject`          | `getObject(i, Class)`      |
|----------------------------|----------------------|----------------------------|
| `SMALLINT`, `INTEGER`      | `Integer`            | any number                 |
| `BIGINT`                   | `Long`               | any number                 |
| `REAL`                     | `Float`              | any number                 |
| `DOUBLE PRECISION`         | `Double`             | any number                 |
| `DECIMAL`, `NUMERIC`       | `BigDecimal`         | any number                 |
| `DECFLOAT`                 | `BigDecimal`         | any number                 |
| `CHARACTER`, `VARCHAR`     | `String`             | `String`, `Clob`           |
| `CLOB`                     | `Clob`               | `String`, `Clob`           |
| `BINARY`, `VARBINARY`      | `byte[]`             | `byte[]`, `Blob`           |
| `BLOB`                     | `Blob`               | `byte[]`, `Blob`           |
| `BOOLEAN`                  | `Boolean`            | `Boolean`                  |
| `DATE`                     | `java.sql.Date`      | `LocalDate`                |
| `TIME`                     | `java.sql.Time`      | `LocalTime`                |
| `TIME WITH TIME ZONE`      | `OffsetTime`         | `OffsetTime`, `LocalTime`  |
| `TIMESTAMP`                | `java.sql.Timestamp` | `LocalDateTime`            |
| `TIMESTAMP WITH TIME ZONE` | `OffsetDateTime`     | `OffsetDateTime`, `Instant` |
| `INTERVAL YEAR TO MONTH`, `INTERVAL YEAR`, `INTERVAL MONTH` | `Period` | `Period` |
| the other `INTERVAL`s      | `Duration`           | `Duration`                 |
| `JSON`                     | `String`             | `String`                   |

`java.sql.Date`, `Time` and `Timestamp` are in the JVM's time zone (or a
`Calendar`'s), and keep their milliseconds. A `TIME WITH TIME ZONE` that's read
as a `Time`, `Timestamp` or `LocalTime` is converted to the JVM's time zone
(like a `TIMESTAMP WITH TIME ZONE` is) as if it were on 1970-01-01, so
`TIME '10:00:00+05:00'` is `05:00:00` in UTC (and a `Timestamp` of it can be on
the day before or after). Use `getObject(i, OffsetTime.class)` to read it
exactly.

JDBC doesn't have `DECFLOAT` or intervals, so their `getColumnType` is
`Types.DECIMAL` and `Types.OTHER`. A day of a day-time interval is 24 hours (as
it is in SQL), and `getString` of an interval is the string in its literal,
such as `"1-02"` for `INTERVAL '1-02' YEAR(2) TO MONTH`. `getString` of a
binary string is its octets in hex. vsql doesn't have locators, so a `Blob` or
`Clob` is a copy of the value in memory (and so is one from `createBlob` or
`createClob`, which can be a parameter).

A `JSON` value is its JSON text as a `String` (it isn't parsed), such as
`{"a":[1,2]}` for `JSON('{"a": [1, 2]}')`, and its `getColumnType` is
`Types.OTHER` (with the type name `JSON`). The JSON null is the string `"null"`,
and SQL `NULL` is `null`. A JSON value can't be a parameter yet, so JSON text
is parsed in SQL with `JSON('...')`.

Parameters are `?`, and each Java type (including the `java.time` types,
`byte[]`, `Blob`, `Clob`, `Period` and `Duration`) is sent as an SQL type,
which is cast to the type it's used as (a NaN or infinite `double` or
`float` is SQLSTATE `22003`). vsql determines the type of each
parameter from where it's used (such as the type of `x` in `x = ?`), which is
what `getParameterMetaData()` describes.

`setObject` with a `java.sql.Types` code or a `JDBCType` (and `setNull`)
sends the value as that type instead (before it's cast to the type it's used
as). The value is converted to it first (such as the date of a
`LocalDateTime`, or the string of a number for `VARCHAR`), and
`scaleOrLength` is the scale of a `DECIMAL` or `NUMERIC` (rounded half up) or
the length of a string. `Types.OTHER` (the type of an interval) and
`Types.NULL` send the value as its Java type, and a type that vsql doesn't have
(such as `ARRAY`) throws `SQLFeatureNotSupportedException`.

## Scrollable result sets

A result set is `TYPE_FORWARD_ONLY` by default: its cursor is closed (which
commits the statement, with auto-commit on) after the last row. It reads the
rows in rowsets of the statement's fetch size (`setFetchSize`, or 64 rows if
it's 0), each with one call to libvsql, unless a column can be longer than
4096 octets (such as a `CLOB` or `BLOB`), which is read one row at a time.
A cursor named with `setCursorName` is read one row at a time too, so that a
positioned `UPDATE` or `DELETE` changes the current row. Set the fetch size to
1 to use the name from `getCursorName()` (`SQL_CUR...`) that way. A
`TYPE_SCROLL_INSENSITIVE` result set can move to any row (with `previous()`,
`first()`, `last()`, `absolute()`, `relative()` and the others), and its cursor
is a copy of the result, which doesn't see changes and stays open until the
result set is closed:

```java
try (Statement s = conn.createStatement(ResultSet.TYPE_SCROLL_INSENSITIVE, ResultSet.CONCUR_READ_ONLY);
        ResultSet rs = s.executeQuery("SELECT x FROM foo ORDER BY x")) {
    rs.last();
    System.out.println(rs.getRow() + " rows, the last is " + rs.getInt(1));
    rs.absolute(-2); // the row before the last
}
```

## Errors

An error from vsql is an `SQLException` with its SQLSTATE (`getSQLState()`),
as the JDBC subclass for the SQLSTATE's class, such as `SQLSyntaxErrorException`
for `42` (`42P01` is an undefined table) and
`SQLIntegrityConstraintViolationException` for `23`. Each diagnostic after the
first is chained to it (`getNextException()`). The driver's own errors are the
same subclasses, so `catch (SQLDataException e)` catches a `22018` from
`getInt` of a string that isn't a number as well as one from vsql.

It also implements `VsqlException`, whose `getDiagnostics()` has what JDBC
doesn't: the violated constraint, its table, an unknown column, an invalid
cursor, and whether vsql dropped some of the conditions:

```java
} catch (SQLIntegrityConstraintViolationException e) {
    if (e instanceof VsqlException v) {
        System.out.println(v.getDiagnostics().constraintName()); // such as "FOO_PK"
    }
}
```

A warning from vsql (a statement that succeeded with a completion condition)
is an `SQLWarning` (which also implements `VsqlException`), and each warning
after the first is chained to it (`getNextWarning()`). Executing a statement
sets the statement's `getWarnings()`, such as `01003` (null value eliminated
in set function) for `SUM` over a `NULL` or `01004` (string data, right
truncation) for a `CAST` that cuts a string. Reading a row sets the result
set's, and connecting, `commit()`, `rollback()` and savepoints set the
connection's. A statement's warnings are replaced when it's executed again
(those of a batch are of all of its statements), a result set's when the next
row is read, and any of them are removed by `clearWarnings()`.

```java
ResultSet rs = stmt.executeQuery("SELECT SUM(x) FROM foo");
for (SQLWarning w = stmt.getWarnings(); w != null; w = w.getNextWarning()) {
    System.out.println(w.getSQLState() + ": " + w.getMessage());
}
```

## Metadata

`DatabaseMetaData.getDatabaseProductVersion()` is the vsql release that libvsql
is from, and `getTypeInfo()` describes each data type. The methods that
describe what vsql supports (such as `supportsFullOuterJoins()`,
`getSQLKeywords()`, `nullsAreSortedLow()` and `getMaxTableNameLength()`) are
read from libvsql where it has them (`SQLGetInfo`, and `SQLGetFeatureInfo` for
the features of the SQL standard that vsql supports).

The database's objects are described by `getCatalogs()`, `getSchemas()`,
`getTables()`, `getTableTypes()`, `getColumns()`, `getPrimaryKeys()`,
`getImportedKeys()`, `getExportedKeys()`, `getCrossReference()` and
`getBestRowIdentifier()`, from libvsql's catalog routines (such as
`SQLTables`), and `getFunctions()` and `getFunctionColumns()` (the custom
functions, see [Custom functions](#custom-functions)), from
`INFORMATION_SCHEMA.ROUTINES` and `PARAMETERS`. The catalog is the name of the database (such as `:memory:`, or
`mydb` for `mydb.vsql`), and names are stored in upper case unless they're
quoted, so look for `"FOO"` rather than `"foo"`:

```java
ResultSet rs = conn.getMetaData().getColumns(null, "PUBLIC", "FOO", "%");
while (rs.next()) {
    System.out.println(rs.getString("COLUMN_NAME") + " " + rs.getString("TYPE_NAME"));
}
```

vsql doesn't have stored procedures, user-defined types, privileges or pseudo
columns, so `getProcedures()`, `getUDTs()`, `getTablePrivileges()` and the
others like them return a result set without rows. So does
`getIndexInfo()`, since libvsql doesn't describe indexes yet.

`VsqlDatabaseMetaData`
(`conn.getMetaData().unwrap(VsqlDatabaseMetaData.class)`) also has how libvsql
was built (`getBuildCommit()`, `getBuildDate()`, `getVVersion()`, `getVCommit()`,
`getCCompiler()`, `getOperatingSystem()` and `getMachine()`) and the file
format versions of the database (`getFileReadVersion()` and
`getFileWriteVersion()`).

## Custom functions

A custom function is an SQL function that's written in Java. It isn't part of
JDBC, so it's registered on a `VsqlConnection`
(`conn.unwrap(VsqlConnection.class)`) with a `CREATE FUNCTION` statement, until
the connection is closed (the same as a
[custom function](https://vsql.readthedocs.io/en/latest/language-v.html#custom-functions)
in V):

```java
conn.unwrap(VsqlConnection.class).createFunction(
        "CREATE FUNCTION no_pennies(amount DOUBLE PRECISION) RETURNS DOUBLE PRECISION "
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

ResultSet rs = conn.createStatement().executeQuery(
        "SELECT product_name, no_pennies(price) AS total FROM products");
```

- The function's body is `EXTERNAL`, so the statement must have `LANGUAGE C`
  (the language of libvsql, which calls the Java function) and `NO SQL`. It
  can also be `RETURNS NULL ON NULL INPUT`, so the function isn't called when
  an argument is NULL (the result is NULL), rather than the default
  `CALLED ON NULL INPUT`.
- The arguments are got with the getters of `VsqlArguments`, which are the
  same as a `ResultSet`'s for a column of the parameter's type: `getObject(1)`
  is an `Integer` for an `INTEGER` parameter, a `BigDecimal` for a `NUMERIC`,
  a `java.sql.Date` for a `DATE`, a `Period` or `Duration` for an `INTERVAL`,
  and so on (see [Types](#types)), and `wasNull()` is true after a NULL.
- The result is cast to the return type in the same way as a parameter of
  `setObject`, and null is NULL. A datetime is converted to the return type
  first (such as the date of an `OffsetDateTime` for a `DATE`), since a string
  with a UTC offset can't be cast to a `DATE` or `TIME`. A `Period` or
  `Duration` is cast to the fields of an `INTERVAL` return type (such as the
  hours of a `Duration` for an `INTERVAL HOUR`), and a string can be the value
  (`"1-2"`) or a literal (`"INTERVAL '1-2' YEAR TO MONTH"`). A NaN or infinite
  `double` or `float` isn't a valid result (it's SQLSTATE `22003`).
- A call's arguments are matched to the parameter types without widening them,
  so an `INTEGER` argument doesn't match a `SMALLINT` parameter, and a `?`
  argument needs a `CAST` (such as `no_pennies(CAST(? AS DOUBLE PRECISION))`).
  A `CLOB` parameter also takes a `CHARACTER` or `VARCHAR`, and a `BLOB`
  parameter a `BINARY` or `VARBINARY`.
- A function without parameters can't return a `DECIMAL` or `NUMERIC` (it's
  SQLSTATE `0A000`), since that crashes libvsql
  ([vsql#1938](https://github.com/elliotchance/vsql/issues/1938)). A `DECFLOAT`
  parameter or return type without a precision has a precision of 0
  ([vsql#1946](https://github.com/elliotchance/vsql/issues/1946)), so give it
  one, such as `DECFLOAT(16)`.
- If the function throws an exception, the statement fails with the SQLSTATE
  of its `SQLException` (or `38000`, external routine exception, for any other
  exception), and the exception is the cause of the statement's
  `SQLException`.
- The function runs on the thread that's executing the statement, which holds
  libvsql's lock on the connection, so it can't use a connection (any vsql
  connection) while it runs. That's an `IllegalStateException` (so the
  statement fails with `38000`), rather than waiting for the statement forever.

An interval is a `Period` (a year-month interval) or a `Duration` (a day-time
interval), as it is in a result set:

```java
conn.unwrap(VsqlConnection.class).createFunction(
        "CREATE FUNCTION overtime(worked INTERVAL HOUR TO MINUTE) RETURNS INTERVAL HOUR TO MINUTE "
                + "LANGUAGE C NO SQL RETURNS NULL ON NULL INPUT EXTERNAL", args -> {
    Duration over = args.getObject(1, Duration.class).minusHours(8);
    return over.isNegative() ? Duration.ZERO : over;
});

ResultSet rs = conn.createStatement().executeQuery(
        "VALUES overtime(INTERVAL '9:30' HOUR TO MINUTE)");
rs.next();
System.out.println(rs.getObject(1) + " " + rs.getString(1));
// PT1H30M 1:30
```

## Virtual tables

A virtual table is a table whose rows are provided by Java each time it's read.
Like a custom function, it's registered on a `VsqlConnection` until the
connection is closed (the same as a
[virtual table](https://vsql.readthedocs.io/en/latest/language-v.html#virtual-tables)
in V), with a `CREATE VIRTUAL TABLE` statement that has the name and type of
each column:

```java
conn.unwrap(VsqlConnection.class).createVirtualTable(
        "CREATE VIRTUAL TABLE produce (name VARCHAR(50), price NUMERIC(5, 2), organic BOOLEAN, picked DATE)",
        (rows, batch) -> {
    rows.add("Apple", "0.42", true, LocalDate.of(2026, 11, 20));
    rows.add("Banana", "0.28", false, LocalDate.of(2026, 11, 25));
    rows.add("Avocado", "1.67", true, null);
    rows.end();
});

ResultSet rs = conn.createStatement().executeQuery(
        "SELECT name, price, picked FROM produce WHERE organic ORDER BY price");
while (rs.next()) {
    System.out.println(rs.getString("name") + " " + rs.getString("price") + " " + rs.getString("picked"));
}
// Apple 0.42 2026-11-20
// Avocado 1.67 null
```

Each price is set and read as a string, which keeps the two decimal places of
the `NUMERIC(5, 2)`.

- Each time the table is read, `read` is called again and again (with a
  `batch` of 0, then 1, and so on) until it calls `rows.end()`, so a large table
  can be provided in batches without keeping any state between the calls.
- The values of a row are cast to the types of the columns in the same way as
  a function's result (so a datetime is converted to its column's type first),
  and a column that's null (or isn't given) is NULL.
- An exception fails the statement that reads the table in the same way as a
  custom function, and it can't use a connection while it runs either.

## What isn't supported

Scroll sensitive or updatable result sets, generated keys, stored procedures,
`NClob`, and statement cancellation (the query timeout isn't used). These throw
`SQLFeatureNotSupportedException`. `DatabaseMetaData.getIndexInfo()` is always
empty.

## Developing

libvsql is built from the vsql amalgamation (`internal/amalgamation`) for this
machine, which needs `make` and a C compiler (MinGW-w64 gcc in an MSYS2 shell
on Windows):

```sh
scripts/build-libvsql.sh
mvn verify
```

To update the amalgamation to the latest vsql release (or a version):

```sh
scripts/update-amalgamation.sh
```

The tests must cover every line and branch. `mvn verify` writes the coverage
report to `target/site/jacoco/index.html`. CI merges the coverage of every OS
and fails if it isn't 100%, since some code only runs on some OSes. The
generated classes aren't counted:
`src/main/java/io/github/elliotchance/vsql/Unsupported*.java` are generated by
`java scripts/GenerateUnsupported.java`.

## Releasing

Publish a GitHub release with the tag `vVERSION` (such as `v1.0.0`). The
release workflow builds libvsql for each OS and architecture, and publishes
the jar to Maven Central with that version. It needs these secrets:
`MAVEN_CENTRAL_USERNAME` and `MAVEN_CENTRAL_PASSWORD` (a user token from
[central.sonatype.com](https://central.sonatype.com)), and `GPG_PRIVATE_KEY`
and `GPG_PASSPHRASE`.
