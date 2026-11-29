package io.github.elliotchance.vsql;

import java.sql.SQLException;

/**
 * A virtual table: a table whose rows are provided by Java each time it's
 * read, which is registered on a connection with
 * {@link VsqlConnection#createVirtualTable}.
 *
 * <p>For example:
 *
 * <pre>{@code
 * conn.unwrap(VsqlConnection.class).createVirtualTable(
 *         "CREATE VIRTUAL TABLE numbers (n INTEGER, word VARCHAR(10))", (rows, batch) -> {
 *     rows.add(1, "one");
 *     rows.add(2, "two");
 *     rows.end();
 * });
 * }</pre>
 */
@FunctionalInterface
public interface VsqlVirtualTable {
    /**
     * Provides rows of the table. Each time the table is read, it's called
     * again and again (with a batch of 0, then 1, and so on) until it calls
     * {@link VsqlRows#end}, so the rows can be provided in batches without
     * keeping any state between the calls.
     *
     * <p>If it throws an exception, the statement that reads the table fails
     * in the same way as a custom function (see {@link VsqlFunction#call}), and
     * it can't use a connection while it runs either.
     *
     * @param rows adds the rows, and can only be used until the method returns
     * @param batch the number of the call, from 0 for each read
     * @throws SQLException if the rows can't be provided
     */
    void read(VsqlRows rows, int batch) throws SQLException;
}
