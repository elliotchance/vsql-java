package io.github.elliotchance.vsql;

import java.sql.SQLException;

/**
 * A custom function: an SQL function that's written in Java, which is
 * registered on a connection with {@link VsqlConnection#createFunction}.
 *
 * <p>For example:
 *
 * <pre>{@code
 * conn.unwrap(VsqlConnection.class).createFunction(
 *         "CREATE FUNCTION no_pennies(amount DOUBLE PRECISION) RETURNS DOUBLE PRECISION "
 *                 + "LANGUAGE C NO SQL EXTERNAL", args -> {
 *     double amount = args.getDouble(1);
 *     if (args.wasNull()) {
 *         return null;
 *     }
 *     if (amount < 0) {
 *         throw new SQLException("amount is negative", "22003");
 *     }
 *     return Math.round(amount / 0.05) * 0.05;
 * });
 * }</pre>
 */
@FunctionalInterface
public interface VsqlFunction {
    /**
     * Calls the function, each time the SQL function is called (even when an
     * argument is NULL, unless it's RETURNS NULL ON NULL INPUT).
     *
     * <p>The result is cast to the return type of the function in the same way
     * as a parameter of {@code setObject} (see the README), and null is NULL.
     *
     * <p>If it throws an exception, the statement that called it fails with
     * the SQLSTATE of the SQLException (or 38000, external routine exception,
     * for any other exception), and the exception is the cause of the
     * statement's SQLException. It can't use a connection (any vsql connection)
     * while it runs, which is an IllegalStateException.
     *
     * @param arguments the arguments of the call, which can only be used until
     *     the method returns
     * @return the result
     * @throws SQLException if the function fails
     */
    Object call(VsqlArguments arguments) throws SQLException;
}
