package io.github.elliotchance.vsql;

import java.sql.SQLException;

/**
 * The rows of a read of a virtual table, see {@link VsqlVirtualTable#read}.
 * It can only be used until {@code read} returns.
 */
public final class VsqlRows {
    private final int table;
    private final short[] types;

    /** The rows of a read, and the types of the columns (see Values.param). */
    VsqlRows(int table, short[] types) {
        this.table = table;
        this.types = types;
    }

    /**
     * Adds a row. Each value is cast to the type of its column (from the first
     * column) in the same way as a parameter of {@code setObject} (see the
     * README), so a String such as "12" can be added to an INTEGER column. A
     * column that isn't given (or is null) is NULL.
     *
     * @param values the values of the columns
     * @throws SQLException if a value can't be cast to the type of its column,
     *     or there are more values than columns
     */
    public void add(Object... values) throws SQLException {
        for (int i = 0; i < values.length; i++) {
            if (values[i] != null) {
                Native.setColumn(table, (short) (i + 1), Values.param(values[i], i < types.length ? types[i] : 0));
            }
        }
        Native.addRow(table);
    }

    /**
     * Ends the read, so {@code read} isn't called again until the table is read
     * again. The rows that were added are still used, including rows that are
     * added after {@code end} by the same call.
     *
     * @throws SQLException if {@code read} has returned
     */
    public void end() throws SQLException {
        Native.endTable(table);
    }
}
