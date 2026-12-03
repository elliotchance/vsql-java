package io.github.elliotchance.vsql;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The number of parameters and the return type of a CREATE FUNCTION statement
 * for a custom function. libvsql describes the type of each parameter (see
 * VSQLDescribeArgument), but not the return type, which a result is converted
 * to first (see Values.param).
 *
 * <p>The parameters end at the parenthesis that matches the first one, and
 * they're split at the commas that aren't inside parentheses. The return type
 * is after RETURNS, up to the first routine characteristic (such as LANGUAGE)
 * or EXTERNAL.
 *
 * <p>It's parsed before libvsql checks the statement, so it doesn't fail: a
 * type it doesn't know is a CHARACTER VARYING, and libvsql rejects the
 * statement if it isn't valid.
 */
record Prototype(int parameters, Column result) {
    private static final Pattern SIZE = Pattern.compile("\\(\\s*(\\d+)\\s*(?:,\\s*(\\d+)\\s*)?\\)");
    private static final Pattern RETURNS = Pattern.compile("(?is)^\\s*RETURNS\\s+(.+?)(?=\\s+(?:LANGUAGE|NO|CALLED"
            + "|RETURNS|NOT|DETERMINISTIC|PARAMETER|EXTERNAL|SPECIFIC|CONTAINS|READS|MODIFIES)\\b|\\s*$)");
    private static final Column UNKNOWN = new Column("", Native.SQL_VARCHAR, 0, (short) 0, true);

    static Prototype parse(String createFunction) {
        int parameters = 0;
        int open = createFunction.indexOf('(');
        int close = -1;
        int depth = 0;
        int start = open + 1;
        for (int i = start; open >= 0 && close < 0 && i < createFunction.length(); i++) {
            char c = createFunction.charAt(i);
            if (c == '(') {
                depth++;
            } else if (c == ')' && depth > 0) {
                depth--;
            } else if (c == ')' || (c == ',' && depth == 0)) {
                if (!createFunction.substring(start, i).isBlank()) {
                    parameters++;
                }
                start = i + 1;
                close = c == ')' ? i : -1;
            }
        }
        Matcher m = RETURNS.matcher(close < 0 ? "" : createFunction.substring(close + 1));
        Column result = m.find() ? type(m.group(1)) : null;
        return new Prototype(parameters, result == null ? UNKNOWN : result);
    }

    /**
     * A type, such as "NUMERIC(5, 2)", "TIME(3) WITH TIME ZONE" or
     * "INTERVAL DAY(2) TO SECOND(3)", or null if it isn't one. The size and
     * digits are from the first parentheses (the leading field precision of
     * an interval), and an interval's type is only its fields.
     */
    static Column type(String text) {
        String name = text.trim().toUpperCase(Locale.ROOT);
        int size = 0;
        int digits = 0;
        Matcher m = SIZE.matcher(name);
        if (m.find()) {
            size = Integer.parseInt(m.group(1));
            digits = m.group(2) == null ? 0 : Integer.parseInt(m.group(2));
            name = name.substring(0, m.start()) + " " + name.substring(m.end());
        }
        String key = name.trim().replaceAll("\\s+", " ");
        short type = key.startsWith("INTERVAL ") ? interval(key.substring(9).replaceAll("\\s*\\([^)]*\\)", ""))
                : switch (key) {
            case "SMALLINT" -> Native.SQL_SMALLINT;
            case "INT", "INTEGER" -> Native.SQL_INTEGER;
            case "BIGINT" -> Native.SQL_BIGINT;
            case "REAL" -> Native.SQL_REAL;
            case "DOUBLE PRECISION", "FLOAT" -> Native.SQL_DOUBLE;
            case "DECIMAL" -> Native.SQL_DECIMAL;
            case "NUMERIC" -> Native.SQL_NUMERIC;
            case "DECFLOAT" -> Native.SQL_DECFLOAT;
            case "CHARACTER", "CHAR" -> Native.SQL_CHAR;
            case "CHARACTER VARYING", "CHAR VARYING", "VARCHAR" -> Native.SQL_VARCHAR;
            case "CHARACTER LARGE OBJECT", "CHAR LARGE OBJECT", "CLOB" -> Native.SQL_CLOB;
            case "BINARY" -> Native.SQL_BINARY;
            case "BINARY VARYING", "VARBINARY" -> Native.SQL_VARBINARY;
            case "BINARY LARGE OBJECT", "BLOB" -> Native.SQL_BLOB;
            case "BOOLEAN" -> Native.SQL_BOOLEAN;
            case "DATE" -> Native.SQL_TYPE_DATE;
            case "TIME", "TIME WITHOUT TIME ZONE" -> Native.SQL_TYPE_TIME;
            case "TIME WITH TIME ZONE" -> Native.SQL_TYPE_TIME_WITH_TIMEZONE;
            case "TIMESTAMP", "TIMESTAMP WITHOUT TIME ZONE" -> Native.SQL_TYPE_TIMESTAMP;
            case "TIMESTAMP WITH TIME ZONE" -> Native.SQL_TYPE_TIMESTAMP_WITH_TIMEZONE;
            case "JSON" -> Native.SQL_JSON;
            default -> (short) 0;
        };
        return type == 0 ? null : new Column("", type, size, (short) digits, true);
    }

    /** The type of an interval's fields (such as "DAY TO SECOND"), or 0. */
    private static short interval(String fields) {
        for (short type = Native.SQL_INTERVAL_YEAR; type <= Native.SQL_INTERVAL_MINUTE_TO_SECOND; type++) {
            if (Interval.qualifier(type).equals(fields)) {
                return type;
            }
        }
        return 0;
    }
}
