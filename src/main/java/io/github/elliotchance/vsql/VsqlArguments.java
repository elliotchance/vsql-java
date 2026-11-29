package io.github.elliotchance.vsql;

import java.math.BigDecimal;
import java.sql.Date;
import java.sql.SQLException;
import java.sql.Time;
import java.sql.Timestamp;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

/**
 * The arguments of a call of a custom function, see {@link VsqlFunction#call}.
 *
 * <p>Each argument (from 1) is read as the type of its parameter in the
 * CREATE FUNCTION, and the getters convert it in the same way as the getters of a
 * {@link java.sql.ResultSet} convert a column of that type: {@link #getObject}
 * is an Integer for an INTEGER parameter, a BigDecimal for a NUMERIC, a
 * java.sql.Date for a DATE, and so on, and {@link #getString} works for any
 * type. A NULL is null, or 0 (or false) for a primitive, which
 * {@link #wasNull} tells apart.
 *
 * <p>The arguments are read from libvsql the first time a getter is called,
 * which must be before {@code call} returns.
 */
public final class VsqlArguments {
    private final int call;
    private final int count;
    private final AtomicReference<Column[]> parameters;
    private VsqlResultSet row;

    /**
     * The count arguments of a call, where parameters is the types of the
     * function's parameters, which are described by the first call that
     * reads its arguments.
     */
    VsqlArguments(int call, int count, AtomicReference<Column[]> parameters) {
        this.call = call;
        this.count = count;
        this.parameters = parameters;
    }

    /**
     * The number of arguments.
     *
     * @return the number of arguments
     */
    public int size() {
        return count;
    }

    /** The arguments as the row of a result set, which are read once. */
    private VsqlResultSet row() throws SQLException {
        if (row == null) {
            Column[] types = parameters.get();
            if (types == null) {
                types = new Column[count];
                for (int i = 0; i < count; i++) {
                    types[i] = Native.describeArgument(call, (short) (i + 1));
                }
                parameters.set(types);
            }
            Object[] values = new Object[count];
            for (int i = 0; i < count; i++) {
                values[i] = Native.argument(call, (short) (i + 1), types[i].kind());
            }
            row = new VsqlResultSet(types, List.<Object[]>of(values));
            row.next();
        }
        return row;
    }

    /**
     * Whether the last argument that was got was NULL.
     *
     * @return true if it was NULL
     * @throws SQLException if no argument has been got
     */
    public boolean wasNull() throws SQLException {
        return row().wasNull();
    }

    /**
     * An argument as a String (a datetime is its value, such as
     * {@code 2026-11-28}).
     *
     * @param n the argument number, from 1
     * @return the value, or null for a NULL
     * @throws SQLException if there's no argument n
     */
    public String getString(int n) throws SQLException {
        return row().getString(n);
    }

    /**
     * An argument as a byte[].
     *
     * @param n the argument number, from 1
     * @return the value, or null for a NULL
     * @throws SQLException if it isn't a binary string
     */
    public byte[] getBytes(int n) throws SQLException {
        return row().getBytes(n);
    }

    /**
     * An argument as a boolean.
     *
     * @param n the argument number, from 1
     * @return the value, or false for a NULL (UNKNOWN)
     * @throws SQLException if it can't be converted
     */
    public boolean getBoolean(int n) throws SQLException {
        return row().getBoolean(n);
    }

    /**
     * An argument as a short.
     *
     * @param n the argument number, from 1
     * @return the value, or 0 for a NULL
     * @throws SQLException if it isn't a number in the range of a short
     */
    public short getShort(int n) throws SQLException {
        return row().getShort(n);
    }

    /**
     * An argument as an int.
     *
     * @param n the argument number, from 1
     * @return the value, or 0 for a NULL
     * @throws SQLException if it isn't a number in the range of an int
     */
    public int getInt(int n) throws SQLException {
        return row().getInt(n);
    }

    /**
     * An argument as a long.
     *
     * @param n the argument number, from 1
     * @return the value, or 0 for a NULL
     * @throws SQLException if it isn't a number in the range of a long
     */
    public long getLong(int n) throws SQLException {
        return row().getLong(n);
    }

    /**
     * An argument as a float.
     *
     * @param n the argument number, from 1
     * @return the value, or 0 for a NULL
     * @throws SQLException if it isn't a number
     */
    public float getFloat(int n) throws SQLException {
        return row().getFloat(n);
    }

    /**
     * An argument as a double.
     *
     * @param n the argument number, from 1
     * @return the value, or 0 for a NULL
     * @throws SQLException if it isn't a number
     */
    public double getDouble(int n) throws SQLException {
        return row().getDouble(n);
    }

    /**
     * An argument as a BigDecimal, without losing any digits of an exact
     * number.
     *
     * @param n the argument number, from 1
     * @return the value, or null for a NULL
     * @throws SQLException if it isn't a number
     */
    public BigDecimal getBigDecimal(int n) throws SQLException {
        return row().getBigDecimal(n);
    }

    /**
     * An argument as a java.sql.Date (in the JVM's time zone).
     *
     * @param n the argument number, from 1
     * @return the value, or null for a NULL
     * @throws SQLException if it isn't a DATE or TIMESTAMP
     */
    public Date getDate(int n) throws SQLException {
        return row().getDate(n);
    }

    /**
     * An argument as a java.sql.Time (in the JVM's time zone).
     *
     * @param n the argument number, from 1
     * @return the value, or null for a NULL
     * @throws SQLException if it isn't a TIME or TIMESTAMP
     */
    public Time getTime(int n) throws SQLException {
        return row().getTime(n);
    }

    /**
     * An argument as a java.sql.Timestamp (in the JVM's time zone).
     *
     * @param n the argument number, from 1
     * @return the value, or null for a NULL
     * @throws SQLException if it isn't a datetime
     */
    public Timestamp getTimestamp(int n) throws SQLException {
        return row().getTimestamp(n);
    }

    /**
     * An argument as the Java type of its parameter's type, the same as
     * {@link java.sql.ResultSet#getObject(int)} (see the README).
     *
     * @param n the argument number, from 1
     * @return the value, or null for a NULL
     * @throws SQLException if there's no argument n
     */
    public Object getObject(int n) throws SQLException {
        return row().getObject(n);
    }

    /**
     * An argument as a type, the same as
     * {@link java.sql.ResultSet#getObject(int, Class)}, such as LocalDate or
     * OffsetDateTime.
     *
     * @param <T> the type
     * @param n the argument number, from 1
     * @param type the class of the type
     * @return the value, or null for a NULL
     * @throws SQLException if it can't be converted to the type
     */
    public <T> T getObject(int n, Class<T> type) throws SQLException {
        return row().getObject(n, type);
    }
}
