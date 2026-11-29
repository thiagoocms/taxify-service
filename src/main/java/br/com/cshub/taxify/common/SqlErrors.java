package br.com.cshub.taxify.common;

import org.hibernate.exception.ConstraintViolationException;
import org.springframework.dao.PessimisticLockingFailureException;

import java.sql.SQLException;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A safe line about an error for the routines' logs: the class and, when there is a {@link SQLException} in the chain,
 * its vendor code, SQLState and the name of the constraint - never the message, which quotes the values (an access key,
 * a CNPJ in "Duplicate entry '...'"). The SQL error lines of Hibernate stay off (application.yaml); this is what is left
 * to diagnose with.
 */
public final class SqlErrors {

    private static final Pattern KEY = Pattern.compile("for key '([^']+)'");
    private static final Pattern CONSTRAINT = Pattern.compile("CONSTRAINT `([^`]+)`");

    private SqlErrors() {
    }

    /** {@code ExceptionClass} or {@code ExceptionClass[sqlCode=1062 sqlState=23000 constraint=uk_x]}. */
    public static String describe(Throwable error) {
        if (error == null) {
            return "null";
        }
        String constraint = null;
        SQLException sql = null;
        for (Throwable cause = error; cause != null; cause = cause.getCause() == cause ? null : cause.getCause()) {
            if (constraint == null && cause instanceof ConstraintViolationException violation) {
                constraint = violation.getConstraintName();
            }
            if (sql == null && cause instanceof SQLException found) {
                sql = found;
            }
        }
        if (sql == null) {
            return error.getClass().getSimpleName();
        }
        if (constraint == null) {
            constraint = constraintIn(sql.getMessage());
        }
        return error.getClass().getSimpleName() + "[sqlCode=" + sql.getErrorCode() + " sqlState=" + sql.getSQLState()
                + (constraint == null ? "" : " constraint=" + constraint) + "]";
    }

    /**
     * A row lock that was not granted: MySQL 1205 (lock wait timeout) or 1213 (deadlock), or Spring's
     * {@link PessimisticLockingFailureException} (CannotAcquireLockException). Transient: the same work done again later
     * passes once the other transaction ends.
     */
    public static boolean isLockWait(Throwable error) {
        for (Throwable cause = error; cause != null; cause = cause.getCause() == cause ? null : cause.getCause()) {
            if (cause instanceof PessimisticLockingFailureException) {
                return true;
            }
            if (cause instanceof SQLException sql && (sql.getErrorCode() == 1205 || sql.getErrorCode() == 1213)) {
                return true;
            }
        }
        return false;
    }

    /** Only the name the database gives the constraint (letters, digits, dots and underscores) - never a value. */
    static String constraintIn(String message) {
        if (message == null) {
            return null;
        }
        for (Pattern pattern : new Pattern[]{KEY, CONSTRAINT}) {
            Matcher matcher = pattern.matcher(message);
            if (matcher.find() && matcher.group(1).matches("[A-Za-z0-9_.]+")) {
                return matcher.group(1);
            }
        }
        return null;
    }
}
