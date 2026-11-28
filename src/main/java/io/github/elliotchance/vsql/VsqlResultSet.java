package io.github.elliotchance.vsql;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.io.Reader;
import java.io.StringReader;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.sql.Blob;
import java.sql.Clob;
import java.sql.Date;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.SQLWarning;
import java.sql.Statement;
import java.sql.Time;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.OffsetTime;
import java.time.Period;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.Calendar;
import java.util.HexFormat;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

/**
 * The rows of a query, see {@link Statement#executeQuery(String)}. It's read
 * only, and {@link ResultSet#TYPE_FORWARD_ONLY} (its cursor is closed, which
 * commits the statement with auto-commit on, after the last row or when it's
 * closed) or {@link ResultSet#TYPE_SCROLL_INSENSITIVE} (its cursor is a copy of
 * the result, which is closed when the result set is closed).
 */
public final class VsqlResultSet extends UnsupportedResultSet {
    private final VsqlStatement statement;
    private final Object lock;
    private final Column[] columns;
    // The rows of a result set that's made by the driver (rather than a
    // cursor), or null.
    private final Iterator<Object[]> rows;
    // Reads the rows of the cursor (with the same buffers for every row, and
    // in rowsets of up to the fetch size if it's forward only), or null for a
    // result set that's made by the driver.
    private final Native.Fetcher fetcher;
    private final int type;
    private final long maxRows;
    private int fetchSize;
    private int fetchDirection = ResultSet.FETCH_FORWARD;
    private boolean open = true;
    private boolean closed;
    private boolean done;
    private Object[] row;
    // The value of each column of the row that a getter parsed from a string
    // (see parsed), or null if it hasn't been. A column is only parsed as one
    // kind of value (a BigDecimal, a date or time, or an interval), which is
    // immutable.
    private Object[] parsed;
    private long rowNumber;
    private boolean wasNull;
    // The first row, which isBeforeFirst fetches before next is called (it's
    // null if there are no rows), and next returns.
    private boolean lookedAhead;
    private Object[] ahead;
    // A scrollable result set is after the last row (rather than at
    // rowNumber), and its number of rows (up to maxRows), or -1 if it isn't
    // known yet.
    private boolean afterLast;
    private long rowCount = -1;
    private final Warnings warnings = new Warnings();

    VsqlResultSet(VsqlStatement statement, Column[] columns, int type, long maxRows, int fetchSize,
            int fetchDirection) {
        this.statement = statement;
        this.lock = statement.connection;
        this.columns = columns;
        this.rows = null;
        this.fetcher = new Native.Fetcher(statement.stmt, columns,
                type == ResultSet.TYPE_FORWARD_ONLY && !statement.named ? rowset(fetchSize, maxRows) : 0);
        this.type = type;
        this.maxRows = maxRows;
        this.fetchSize = fetchSize;
        this.fetchDirection = fetchDirection;
    }

    /**
     * A result set of rows in memory (such as DatabaseMetaData.getTypeInfo),
     * which doesn't have a statement. Each value is the Java type of its
     * column's kind (see Native.Fetcher.next).
     */
    VsqlResultSet(Column[] columns, List<Object[]> rows) {
        this.statement = null;
        this.lock = this;
        this.columns = columns;
        this.rows = rows.iterator();
        this.fetcher = null;
        this.type = ResultSet.TYPE_FORWARD_ONLY;
        this.maxRows = 0;
    }

    /**
     * The number of rows that each fetch reads: the fetch size (or
     * Native.Fetcher.ROWSET if it isn't set), but no more than max rows. The
     * cursor is on the first row of a rowset (which is the current row of a
     * positioned UPDATE or DELETE), and libvsql can only move it to another
     * row of the rowset if it's scrollable, so a cursor that's named with
     * setCursorName reads one row at a time.
     */
    static int rowset(int fetchSize, long maxRows) {
        long rows = fetchSize > 0 ? fetchSize : Native.Fetcher.ROWSET;
        return (int) (maxRows > 0 ? Math.min(rows, maxRows) : rows);
    }

    private void check() throws SQLException {
        if (closed) {
            throw Errors.closed("result set");
        }
    }

    private void closeCursor() throws SQLException {
        if (open) {
            open = false;
            if (rows == null) {
                try {
                    fetcher.unbind();
                } finally {
                    Native.closeCursor(statement.stmt, warnings);
                }
            }
        }
    }

    /**
     * Fetches the next row, or null after the last row (or max rows), which
     * closes the cursor.
     */
    private Object[] fetch() throws SQLException {
        if (maxRows > 0 && rowNumber >= maxRows) {
            done = true;
            closeCursor();
            return null;
        }
        Object[] r;
        try {
            if (rows != null) {
                r = rows.hasNext() ? rows.next() : null;
            } else {
                r = fetcher.next(warnings);
            }
        } catch (SQLException e) {
            done = true;
            try {
                closeCursor();
            } catch (SQLException c) {
                e.addSuppressed(c);
            }
            // Only a cursor (of a statement) can fail.
            statement.connection.statementEnded();
            throw e;
        }
        if (r == null) {
            done = true;
            closeCursor();
        }
        return r;
    }

    @Override
    public boolean next() throws SQLException {
        synchronized (lock) {
            check();
            if (scrollable()) {
                return !afterLast && moveTo(rowNumber + 1);
            }
            row = null;
            parsed = null;
            if (lookedAhead) {
                lookedAhead = false;
                row = ahead;
                ahead = null;
            } else if (!done) {
                warnings.clear();
                row = fetch();
            }
            if (row == null) {
                return false;
            }
            rowNumber++;
            return true;
        }
    }

    private boolean scrollable() {
        return type == ResultSet.TYPE_SCROLL_INSENSITIVE;
    }

    private void checkScrollable() throws SQLException {
        if (!scrollable()) {
            throw new SQLException("vsql: the result set is TYPE_FORWARD_ONLY", "HY106");
        }
    }

    /**
     * Moves a scrollable cursor to row k (from 1). It's before the first row
     * if k is less than 1, or after the last row if there's no row k (or it's
     * after max rows).
     */
    private boolean moveTo(long k) throws SQLException {
        row = null;
        parsed = null;
        rowNumber = 0;
        afterLast = false;
        if (k < 1) {
            return false;
        }
        if (k > Integer.MAX_VALUE || (maxRows > 0 && k > maxRows) || (rowCount >= 0 && k > rowCount)) {
            afterLast = true;
            return false;
        }
        row = fetcher.scroll(Native.SQL_FETCH_ABSOLUTE, (int) k, warnings);
        if (row == null) {
            afterLast = true;
            return false;
        }
        rowNumber = k;
        return true;
    }

    /**
     * The number of rows of a scrollable result set (up to max rows). libvsql
     * doesn't have it, so it's found (once) by moving the cursor to rows with a
     * binary search, which is why moveTo always moves to an absolute row.
     */
    private long rowCount() throws SQLException {
        if (rowCount < 0) {
            long limit = maxRows > 0 ? Math.min(maxRows, Integer.MAX_VALUE) : Integer.MAX_VALUE;
            // There's a row at low (or it's 0), and there isn't one at high
            // (or it's after the limit).
            long low = 0;
            long high = 0;
            for (long k = 1; high == 0; k *= 2) {
                if (k > limit) {
                    high = limit + 1;
                } else if (Native.scroll(statement.stmt, Native.SQL_FETCH_ABSOLUTE, (int) k, warnings)) {
                    low = k;
                } else {
                    high = k;
                }
            }
            while (high - low > 1) {
                long mid = (low + high) / 2;
                if (Native.scroll(statement.stmt, Native.SQL_FETCH_ABSOLUTE, (int) mid, warnings)) {
                    low = mid;
                } else {
                    high = mid;
                }
            }
            rowCount = low;
        }
        return rowCount;
    }

    /** Moves to the row before (a scrollable result set). */
    @Override
    public boolean previous() throws SQLException {
        synchronized (lock) {
            check();
            checkScrollable();
            return moveTo(afterLast ? rowCount() : rowNumber - 1);
        }
    }

    /** Moves to the first row (a scrollable result set). */
    @Override
    public boolean first() throws SQLException {
        synchronized (lock) {
            check();
            checkScrollable();
            return moveTo(1);
        }
    }

    /** Moves to the last row (a scrollable result set). */
    @Override
    public boolean last() throws SQLException {
        synchronized (lock) {
            check();
            checkScrollable();
            return moveTo(rowCount());
        }
    }

    /** Moves before the first row (a scrollable result set). */
    @Override
    public void beforeFirst() throws SQLException {
        synchronized (lock) {
            check();
            checkScrollable();
            moveTo(0);
        }
    }

    /**
     * Moves after the last row (a scrollable result set). It does nothing if
     * there are no rows.
     */
    @Override
    public void afterLast() throws SQLException {
        synchronized (lock) {
            check();
            checkScrollable();
            if (rowCount() > 0) {
                row = null;
                rowNumber = 0;
                afterLast = true;
            }
        }
    }

    /**
     * Moves to a row (a scrollable result set): from the first row (1), or
     * from the last row if it's negative (-1). 0 is before the first row.
     */
    @Override
    public boolean absolute(int n) throws SQLException {
        synchronized (lock) {
            check();
            checkScrollable();
            return moveTo(n >= 0 ? n : rowCount() + n + 1);
        }
    }

    /**
     * Moves a number of rows forward (or back, if it's negative) from the
     * current position (a scrollable result set).
     */
    @Override
    public boolean relative(int n) throws SQLException {
        synchronized (lock) {
            check();
            checkScrollable();
            return moveTo((afterLast ? rowCount() + 1 : rowNumber) + n);
        }
    }

    /**
     * Whether next hasn't been called and there's at least one row. Before
     * next is called, it fetches the first row (which next returns), so it's
     * false for an empty result set, whose cursor is then closed (which
     * commits the statement, with auto-commit on).
     */
    @Override
    public boolean isBeforeFirst() throws SQLException {
        synchronized (lock) {
            check();
            if (scrollable()) {
                return row == null && !afterLast && rowCount() > 0;
            }
            if (rowNumber > 0) {
                return false;
            }
            if (!lookedAhead) {
                if (done) {
                    return false;
                }
                ahead = fetch();
                lookedAhead = true;
            }
            return ahead != null;
        }
    }

    /** Whether next has returned false after at least one row. */
    @Override
    public boolean isAfterLast() throws SQLException {
        synchronized (lock) {
            check();
            if (scrollable()) {
                return afterLast && rowCount() > 0;
            }
            // The row is null when it's done.
            return done && rowNumber > 0;
        }
    }

    /** Whether the cursor is on the first row. */
    @Override
    public boolean isFirst() throws SQLException {
        synchronized (lock) {
            check();
            return row != null && rowNumber == 1;
        }
    }

    /** Only for a scrollable result set. */
    @Override
    public boolean isLast() throws SQLException {
        synchronized (lock) {
            check();
            if (!scrollable()) {
                throw Errors.unsupported("ResultSet.isLast");
            }
            return row != null && rowNumber == rowCount();
        }
    }

    /** Closes the result set (and its cursor). It does nothing if it's closed. */
    @Override
    public void close() throws SQLException {
        synchronized (lock) {
            if (closed) {
                return;
            }
            closed = true;
            row = null;
            ahead = null;
            parsed = null;
            try {
                closeCursor();
            } finally {
                if (statement != null) {
                    statement.resultSetClosed(this);
                }
            }
        }
    }

    @Override
    public boolean isClosed() {
        synchronized (lock) {
            return closed;
        }
    }

    /** The raw value of a column (see Native.Fetcher.next), which sets wasNull. */
    private Object value(int index) throws SQLException {
        check();
        if (row == null) {
            throw Errors.sql("24000", "vsql: the cursor isn't on a row");
        }
        if (index < 1 || index > columns.length) {
            throw Errors.sql("07009", "vsql: invalid column index " + index);
        }
        Object v = row[index - 1];
        wasNull = v == null;
        return v;
    }

    private Column column(int index) {
        return columns[index - 1];
    }

    /**
     * The value that a getter parsed from the string of a column in this row
     * (after value has checked the index), or null if it hasn't been.
     */
    private Object parsed(int index) {
        return parsed == null ? null : parsed[index - 1];
    }

    /** Keeps the value that was parsed, see parsed. */
    private void keep(int index, Object value) {
        if (parsed == null) {
            parsed = new Object[columns.length];
        }
        parsed[index - 1] = value;
    }

    /** The string of a number (or a character string) as a BigDecimal. */
    private BigDecimal parseDecimal(int index, String s) {
        if (parsed(index) instanceof BigDecimal d) {
            return d;
        }
        BigDecimal d = new BigDecimal(s.trim());
        keep(index, d);
        return d;
    }

    @Override
    public boolean wasNull() throws SQLException {
        check();
        return wasNull;
    }

    private static SQLException cantConvert(Column column, String to) {
        return Errors.sql("22018", "vsql: a " + column.typeName() + " can't be read as a " + to);
    }

    @Override
    public String getString(int index) throws SQLException {
        Object v = value(index);
        return switch (v) {
            case null -> null;
            // A datetime or interval is read as its literal, such as
            // "TIMESTAMP '2022-01-02 15:04:05'".
            case String s when isDatetime(column(index).jdbcType()) || column(index).isInterval() ->
                    Values.unliteral(s);
            case byte[] b -> HexFormat.of().withUpperCase().formatHex(b);
            default -> v.toString();
        };
    }

    /** Parses the string of a datetime, see Values. */
    private interface Parser {
        Object parse(String s) throws SQLException;
    }

    private static boolean isDatetime(int jdbcType) {
        return switch (jdbcType) {
            case java.sql.Types.DATE, java.sql.Types.TIME, java.sql.Types.TIME_WITH_TIMEZONE,
                    java.sql.Types.TIMESTAMP, java.sql.Types.TIMESTAMP_WITH_TIMEZONE -> true;
            default -> false;
        };
    }

    @Override
    public String getNString(int index) throws SQLException {
        return getString(index);
    }

    @Override
    public boolean getBoolean(int index) throws SQLException {
        Object v = value(index);
        Column c = column(index);
        return switch (v) {
            case null -> false;
            case String s when c.jdbcType() == java.sql.Types.BOOLEAN -> s.equals("TRUE");
            case Long l -> l != 0;
            case Double d -> d != 0;
            case Float f -> f != 0;
            case String s when c.isNumber() -> new BigDecimal(s).signum() != 0;
            default -> throw cantConvert(c, "boolean");
        };
    }

    /** A number, as a BigDecimal (or null). */
    private BigDecimal decimal(int index, String to) throws SQLException {
        Object v = value(index);
        Column c = column(index);
        try {
            return switch (v) {
                case null -> null;
                case Long l -> BigDecimal.valueOf(l);
                case Double d -> new BigDecimal(Double.toString(d));
                case Float f -> new BigDecimal(Float.toString(f));
                case String s when c.isNumber() || c.isCharacter() -> parseDecimal(index, s);
                default -> throw cantConvert(c, to);
            };
        } catch (NumberFormatException e) {
            throw Errors.sql("22018", "vsql: \"" + v + "\" isn't a number", e);
        }
    }

    /** A whole number in a range (a fraction is truncated). */
    private long whole(int index, String to, long min, long max) throws SQLException {
        Object v = value(index);
        if (v instanceof Long l && l >= min && l <= max) {
            return l;
        }
        BigDecimal d = decimal(index, to);
        if (d == null) {
            return 0;
        }
        BigInteger i = d.setScale(0, RoundingMode.DOWN).toBigInteger();
        if (i.compareTo(BigInteger.valueOf(min)) < 0 || i.compareTo(BigInteger.valueOf(max)) > 0) {
            throw Errors.sql("22003", "vsql: " + d + " is out of range of a " + to);
        }
        return i.longValue();
    }

    @Override
    public byte getByte(int index) throws SQLException {
        return (byte) whole(index, "byte", Byte.MIN_VALUE, Byte.MAX_VALUE);
    }

    @Override
    public short getShort(int index) throws SQLException {
        return (short) whole(index, "short", Short.MIN_VALUE, Short.MAX_VALUE);
    }

    @Override
    public int getInt(int index) throws SQLException {
        return (int) whole(index, "int", Integer.MIN_VALUE, Integer.MAX_VALUE);
    }

    @Override
    public long getLong(int index) throws SQLException {
        return whole(index, "long", Long.MIN_VALUE, Long.MAX_VALUE);
    }

    @Override
    public float getFloat(int index) throws SQLException {
        Object v = value(index);
        if (v instanceof Float f) {
            return f;
        }
        BigDecimal d = decimal(index, "float");
        return d == null ? 0 : d.floatValue();
    }

    @Override
    public double getDouble(int index) throws SQLException {
        Object v = value(index);
        if (v instanceof Double d) {
            return d;
        }
        if (v instanceof Float f) {
            return f;
        }
        BigDecimal d = decimal(index, "double");
        return d == null ? 0 : d.doubleValue();
    }

    @Override
    public BigDecimal getBigDecimal(int index) throws SQLException {
        return decimal(index, "BigDecimal");
    }

    @Deprecated
    @Override
    public BigDecimal getBigDecimal(int index, int scale) throws SQLException {
        BigDecimal d = decimal(index, "BigDecimal");
        return d == null ? null : d.setScale(scale, RoundingMode.HALF_UP);
    }

    /** A BINARY, BINARY VARYING or BINARY LARGE OBJECT. */
    @Override
    public byte[] getBytes(int index) throws SQLException {
        return switch (value(index)) {
            case null -> null;
            case byte[] b -> b.clone();
            default -> throw cantConvert(column(index), "byte[]");
        };
    }

    @Override
    public InputStream getBinaryStream(int index) throws SQLException {
        byte[] b = getBytes(index);
        return b == null ? null : new ByteArrayInputStream(b);
    }

    /** A BINARY LARGE OBJECT (or another binary string), as a copy in memory. */
    @Override
    public Blob getBlob(int index) throws SQLException {
        byte[] b = getBytes(index);
        return b == null ? null : new VsqlBlob(b);
    }

    /** A CHARACTER LARGE OBJECT (or another string), as a copy in memory. */
    @Override
    public Clob getClob(int index) throws SQLException {
        Object v = value(index);
        if (v != null && !column(index).isCharacter()) {
            throw cantConvert(column(index), "Clob");
        }
        return v == null ? null : new VsqlClob((String) v);
    }

    @Override
    public Reader getCharacterStream(int index) throws SQLException {
        String s = getString(index);
        return s == null ? null : new StringReader(s);
    }

    @Override
    public Reader getNCharacterStream(int index) throws SQLException {
        return getCharacterStream(index);
    }

    /** The string as US-ASCII (a character that isn't ASCII is a "?"). */
    @Override
    public InputStream getAsciiStream(int index) throws SQLException {
        String s = getString(index);
        return s == null ? null : new ByteArrayInputStream(s.getBytes(StandardCharsets.US_ASCII));
    }

    /**
     * An interval as a Period (YEAR, MONTH or YEAR TO MONTH) or a Duration
     * (the others).
     */
    private Object interval(int index) throws SQLException {
        // It's never NULL, see getObject.
        Object v = value(index);
        Column c = column(index);
        if (!c.isInterval()) {
            throw cantConvert(c, "interval");
        }
        Object p = parsed(index);
        if (p != null) {
            return p;
        }
        String s = Values.unliteral((String) v);
        Object i = Interval.isYearMonth(c.dataType()) ? Interval.period(c.dataType(), s)
                : Interval.duration(c.dataType(), s);
        keep(index, i);
        return i;
    }

    /**
     * A DATE, TIME or TIMESTAMP as a LocalDate, LocalTime, OffsetTime,
     * LocalDateTime or OffsetDateTime (or null).
     */
    private Object temporal(int index) throws SQLException {
        Object v = value(index);
        if (v == null) {
            return null;
        }
        Column c = column(index);
        Parser parser = switch (c.jdbcType()) {
            case java.sql.Types.DATE -> Values::parseDate;
            case java.sql.Types.TIME -> Values::parseTime;
            case java.sql.Types.TIME_WITH_TIMEZONE -> Values::parseTimeWithTimeZone;
            case java.sql.Types.TIMESTAMP -> Values::parseTimestamp;
            case java.sql.Types.TIMESTAMP_WITH_TIMEZONE -> Values::parseTimestampWithTimeZone;
            default -> throw cantConvert(c, "date or time");
        };
        Object p = parsed(index);
        if (p != null) {
            return p;
        }
        // A datetime is always read as a string.
        Object t = parser.parse((String) v);
        keep(index, t);
        return t;
    }

    /**
     * A local date and time. A value with a time zone is converted to the
     * zone, and a TIME WITH TIME ZONE is on 1970-01-01 (so it can be a day
     * either side of it in the zone).
     */
    private LocalDateTime localDateTime(int index, ZoneId zone) throws SQLException {
        Object t = temporal(index);
        return switch (t) {
            case null -> null;
            case LocalDate d -> d.atStartOfDay();
            case LocalDateTime d -> d;
            case OffsetDateTime d -> d.atZoneSameInstant(zone).toLocalDateTime();
            case LocalTime d -> LocalDate.EPOCH.atTime(d);
            // An OffsetTime (see temporal).
            default -> LocalDate.EPOCH.atTime((OffsetTime) t).atZoneSameInstant(zone).toLocalDateTime();
        };
    }

    @Override
    public Date getDate(int index) throws SQLException {
        Object t = temporal(index);
        if (t instanceof LocalTime || t instanceof OffsetTime) {
            throw cantConvert(column(index), "Date");
        }
        LocalDateTime d = localDateTime(index, ZoneId.systemDefault());
        return d == null ? null : Date.valueOf(d.toLocalDate());
    }

    /**
     * The time in the JVM's time zone, with its milliseconds. A TIME WITH TIME
     * ZONE (or TIMESTAMP WITH TIME ZONE) is converted to the JVM's time zone.
     */
    @Override
    public Time getTime(int index) throws SQLException {
        if (temporal(index) instanceof LocalDate) {
            throw cantConvert(column(index), "Time");
        }
        LocalDateTime t = localDateTime(index, ZoneId.systemDefault());
        return t == null ? null : time(t.toLocalTime());
    }

    /** A java.sql.Time with the milliseconds (Time.valueOf drops them). */
    private static Time time(LocalTime t) {
        return new Time(Time.valueOf(t).getTime() + t.getNano() / 1_000_000);
    }

    /**
     * The timestamp in the JVM's time zone. A TIME WITH TIME ZONE (or
     * TIMESTAMP WITH TIME ZONE) is converted to the JVM's time zone, and a
     * TIME is on 1970-01-01.
     */
    @Override
    public Timestamp getTimestamp(int index) throws SQLException {
        return switch (temporal(index)) {
            case null -> null;
            case OffsetDateTime t -> Timestamp.from(t.toInstant());
            default -> Timestamp.valueOf(localDateTime(index, ZoneId.systemDefault()));
        };
    }

    /** A value without a time zone is in the calendar's time zone. */
    private Instant instant(int index, Calendar cal) throws SQLException {
        return switch (temporal(index)) {
            case null -> null;
            case OffsetDateTime t -> t.toInstant();
            case OffsetTime t -> LocalDate.EPOCH.atTime(t).toInstant();
            default -> localDateTime(index, cal.getTimeZone().toZoneId())
                    .atZone(cal.getTimeZone().toZoneId()).toInstant();
        };
    }

    @Override
    public Date getDate(int index, Calendar cal) throws SQLException {
        if (cal == null) {
            return getDate(index);
        }
        Instant i = instant(index, cal);
        return i == null ? null : new Date(i.toEpochMilli());
    }

    @Override
    public Time getTime(int index, Calendar cal) throws SQLException {
        if (cal == null) {
            return getTime(index);
        }
        Instant i = instant(index, cal);
        return i == null ? null : new Time(i.toEpochMilli());
    }

    @Override
    public Timestamp getTimestamp(int index, Calendar cal) throws SQLException {
        if (cal == null) {
            return getTimestamp(index);
        }
        Instant i = instant(index, cal);
        return i == null ? null : Timestamp.from(i);
    }

    /**
     * The value as its Java type (see the package documentation): Integer,
     * Long, Float, Double, BigDecimal, String, byte[], Blob, Clob, Boolean,
     * java.sql.Date, java.sql.Time, OffsetTime, java.sql.Timestamp,
     * OffsetDateTime, Period or Duration.
     */
    @Override
    public Object getObject(int index) throws SQLException {
        Object v = value(index);
        if (v == null) {
            return null;
        }
        Column c = column(index);
        return switch (c.jdbcType()) {
            case java.sql.Types.SMALLINT, java.sql.Types.INTEGER -> ((Long) v).intValue();
            case java.sql.Types.DECIMAL, java.sql.Types.NUMERIC -> getBigDecimal(index);
            case java.sql.Types.BOOLEAN -> getBoolean(index);
            case java.sql.Types.DATE -> getDate(index);
            case java.sql.Types.TIME -> getTime(index);
            case java.sql.Types.TIMESTAMP -> getTimestamp(index);
            case java.sql.Types.TIME_WITH_TIMEZONE, java.sql.Types.TIMESTAMP_WITH_TIMEZONE -> temporal(index);
            case java.sql.Types.BINARY, java.sql.Types.VARBINARY -> getBytes(index);
            case java.sql.Types.BLOB -> getBlob(index);
            case java.sql.Types.CLOB -> getClob(index);
            default -> c.isInterval() ? interval(index) : v;
        };
    }

    /**
     * The value as a type: String, Boolean, Byte, Short, Integer, Long, Float,
     * Double, BigDecimal, BigInteger, byte[], Blob, Clob, LocalDate,
     * LocalTime, LocalDateTime, OffsetTime, OffsetDateTime, ZonedDateTime,
     * Instant, Period, Duration, java.sql.Date, java.sql.Time,
     * java.sql.Timestamp or Object. NULL is null.
     */
    @Override
    public <T> T getObject(int index, Class<T> type) throws SQLException {
        if (type == null) {
            throw Errors.sql("HY009", "vsql: the type can't be null");
        }
        if (value(index) == null) {
            return null;
        }
        Column c = column(index);
        Object v;
        if (type == Object.class) {
            v = getObject(index);
        } else if (type == String.class) {
            v = getString(index);
        } else if (type == Boolean.class) {
            v = getBoolean(index);
        } else if (type == Byte.class) {
            v = getByte(index);
        } else if (type == Short.class) {
            v = getShort(index);
        } else if (type == Integer.class) {
            v = getInt(index);
        } else if (type == Long.class) {
            v = getLong(index);
        } else if (type == Float.class) {
            v = getFloat(index);
        } else if (type == Double.class) {
            v = getDouble(index);
        } else if (type == BigDecimal.class) {
            v = getBigDecimal(index);
        } else if (type == BigInteger.class) {
            v = getBigDecimal(index).toBigInteger();
        } else if (type == Date.class) {
            v = getDate(index);
        } else if (type == Time.class) {
            v = getTime(index);
        } else if (type == Timestamp.class) {
            v = getTimestamp(index);
        } else if (type == byte[].class) {
            v = getBytes(index);
        } else if (type == Blob.class) {
            v = getBlob(index);
        } else if (type == Clob.class) {
            v = getClob(index);
        } else if (type == Period.class || type == Duration.class) {
            v = interval(index);
            if (!type.isInstance(v)) {
                throw cantConvert(c, type.getName());
            }
        } else {
            Object t = temporal(index);
            v = switch (t) {
                case LocalDate d when type == LocalDate.class -> d;
                case LocalDateTime d when type == LocalDate.class -> d.toLocalDate();
                case LocalTime d when type == LocalTime.class -> d;
                case LocalDateTime d when type == LocalTime.class -> d.toLocalTime();
                case LocalDateTime d when type == LocalDateTime.class -> d;
                case LocalDate d when type == LocalDateTime.class -> d.atStartOfDay();
                case OffsetTime d when type == OffsetTime.class -> d;
                case OffsetTime d when type == LocalTime.class ->
                        localDateTime(index, ZoneId.systemDefault()).toLocalTime();
                case OffsetDateTime d when type == OffsetDateTime.class -> d;
                case OffsetDateTime d when type == ZonedDateTime.class -> d.toZonedDateTime();
                case OffsetDateTime d when type == Instant.class -> d.toInstant();
                case OffsetDateTime d when type == OffsetTime.class -> d.toOffsetTime();
                case null, default -> throw cantConvert(c, type.getName());
            };
        }
        return type.cast(v);
    }

    /** Only an empty type map is supported. */
    @Override
    public Object getObject(int index, Map<String, Class<?>> map) throws SQLException {
        if (map != null && !map.isEmpty()) {
            throw Errors.unsupported("a type map");
        }
        return getObject(index);
    }

    /** The index of the first column with the label (ignoring case). */
    @Override
    public int findColumn(String label) throws SQLException {
        check();
        for (int i = 0; i < columns.length; i++) {
            if (columns[i].name().equalsIgnoreCase(label)) {
                return i + 1;
            }
        }
        throw Errors.sql("42S22", "vsql: there's no column " + label);
    }

    @Override
    public String getString(String label) throws SQLException {
        return getString(findColumn(label));
    }

    @Override
    public String getNString(String label) throws SQLException {
        return getNString(findColumn(label));
    }

    @Override
    public boolean getBoolean(String label) throws SQLException {
        return getBoolean(findColumn(label));
    }

    @Override
    public byte getByte(String label) throws SQLException {
        return getByte(findColumn(label));
    }

    @Override
    public short getShort(String label) throws SQLException {
        return getShort(findColumn(label));
    }

    @Override
    public int getInt(String label) throws SQLException {
        return getInt(findColumn(label));
    }

    @Override
    public long getLong(String label) throws SQLException {
        return getLong(findColumn(label));
    }

    @Override
    public float getFloat(String label) throws SQLException {
        return getFloat(findColumn(label));
    }

    @Override
    public double getDouble(String label) throws SQLException {
        return getDouble(findColumn(label));
    }

    @Override
    public BigDecimal getBigDecimal(String label) throws SQLException {
        return getBigDecimal(findColumn(label));
    }

    @Deprecated
    @Override
    public BigDecimal getBigDecimal(String label, int scale) throws SQLException {
        return getBigDecimal(findColumn(label), scale);
    }

    @Override
    public byte[] getBytes(String label) throws SQLException {
        return getBytes(findColumn(label));
    }

    @Override
    public InputStream getBinaryStream(String label) throws SQLException {
        return getBinaryStream(findColumn(label));
    }

    @Override
    public Blob getBlob(String label) throws SQLException {
        return getBlob(findColumn(label));
    }

    @Override
    public Clob getClob(String label) throws SQLException {
        return getClob(findColumn(label));
    }

    @Override
    public Reader getCharacterStream(String label) throws SQLException {
        return getCharacterStream(findColumn(label));
    }

    @Override
    public Reader getNCharacterStream(String label) throws SQLException {
        return getNCharacterStream(findColumn(label));
    }

    @Override
    public InputStream getAsciiStream(String label) throws SQLException {
        return getAsciiStream(findColumn(label));
    }

    @Override
    public Date getDate(String label) throws SQLException {
        return getDate(findColumn(label));
    }

    @Override
    public Date getDate(String label, Calendar cal) throws SQLException {
        return getDate(findColumn(label), cal);
    }

    @Override
    public Time getTime(String label) throws SQLException {
        return getTime(findColumn(label));
    }

    @Override
    public Time getTime(String label, Calendar cal) throws SQLException {
        return getTime(findColumn(label), cal);
    }

    @Override
    public Timestamp getTimestamp(String label) throws SQLException {
        return getTimestamp(findColumn(label));
    }

    @Override
    public Timestamp getTimestamp(String label, Calendar cal) throws SQLException {
        return getTimestamp(findColumn(label), cal);
    }

    @Override
    public Object getObject(String label) throws SQLException {
        return getObject(findColumn(label));
    }

    @Override
    public <T> T getObject(String label, Class<T> type) throws SQLException {
        return getObject(findColumn(label), type);
    }

    @Override
    public Object getObject(String label, Map<String, Class<?>> map) throws SQLException {
        return getObject(findColumn(label), map);
    }

    @Override
    public ResultSetMetaData getMetaData() throws SQLException {
        check();
        return new VsqlResultSetMetaData(columns);
    }

    /** The statement, or null for a DatabaseMetaData result set. */
    @Override
    public Statement getStatement() throws SQLException {
        check();
        return statement;
    }

    /**
     * The name of the statement's cursor, as it was given to
     * Statement.setCursorName, which a positioned UPDATE or DELETE
     * ({@code WHERE CURRENT OF}) on another statement of the connection can
     * use. A statement that wasn't given a name has a unique one that starts
     * with "SQL_CUR". A DatabaseMetaData result set doesn't have a cursor
     * (SQLSTATE 24000).
     */
    @Override
    public String getCursorName() throws SQLException {
        synchronized (lock) {
            check();
            if (statement == null) {
                throw Errors.sql("24000", "vsql: the result set doesn't have a cursor");
            }
            return Native.getCursorName(statement.stmt);
        }
    }

    /** The number of the current row (starting at 1), or 0 if there isn't one. */
    @Override
    public int getRow() throws SQLException {
        check();
        return row == null ? 0 : (int) rowNumber;
    }

    @Override
    public int getType() throws SQLException {
        check();
        return type;
    }

    @Override
    public int getConcurrency() throws SQLException {
        check();
        return ResultSet.CONCUR_READ_ONLY;
    }

    @Override
    public int getHoldability() throws SQLException {
        check();
        return ResultSet.CLOSE_CURSORS_AT_COMMIT;
    }

    @Override
    public int getFetchDirection() throws SQLException {
        check();
        return fetchDirection;
    }

    /**
     * The fetch direction is a hint, which vsql doesn't use. It can only be
     * FETCH_FORWARD for TYPE_FORWARD_ONLY.
     */
    @Override
    public void setFetchDirection(int direction) throws SQLException {
        check();
        VsqlStatement.checkFetchDirection(type, direction);
        fetchDirection = direction;
    }

    /**
     * The fetch size is a hint. The fetch size of the statement is the number
     * of rows that a forward only result set reads at a time (see
     * Statement.setFetchSize), but changing it here doesn't change that.
     */
    @Override
    public void setFetchSize(int rows) throws SQLException {
        check();
        if (rows < 0) {
            throw Errors.sql("HY024", "vsql: the fetch size can't be negative");
        }
        fetchSize = rows;
    }

    @Override
    public int getFetchSize() throws SQLException {
        check();
        return fetchSize;
    }

    /**
     * The warnings of reading the current row (and of closing the cursor after
     * the last row), which are cleared when the next row is read.
     */
    @Override
    public SQLWarning getWarnings() throws SQLException {
        synchronized (lock) {
            check();
            return warnings.get();
        }
    }

    @Override
    public void clearWarnings() throws SQLException {
        synchronized (lock) {
            check();
            warnings.clear();
        }
    }

    @Override
    public <T> T unwrap(Class<T> iface) throws SQLException {
        if (iface.isInstance(this)) {
            return iface.cast(this);
        }
        throw Errors.sql("HY000", "vsql: not a wrapper for " + iface.getName());
    }

    @Override
    public boolean isWrapperFor(Class<?> iface) {
        return iface.isInstance(this);
    }
}
