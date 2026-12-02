package br.com.wdc.framework.jooq;

import java.util.List;

import org.jooq.ExecuteContext;
import org.jooq.ExecuteListener;
import org.jooq.Query;

import br.com.wdc.framework.domain.exception.ConstraintViolationException;
import br.com.wdc.framework.domain.exception.InvalidRequestException;

/**
 * What every statement of a repository goes through, whoever calls it — a presenter in the server or the REST API:
 *
 * <ul>
 * <li>a value no column can hold is refused before the statement runs ({@link InvalidRequestException}): text with half
 * of a surrogate pair, which a database may store and then fail to read back (every listing of the table would fail
 * with it), and a NaN or infinite number;</li>
 * <li>a change the data refuses (SQLState class 23: a reference to a row that does not exist, a required field without
 * a value, a value already taken) becomes a {@link ConstraintViolationException}: the request is wrong, not the
 * server;</li>
 * <li>a value the column cannot hold as it is (SQLState 22001: a text longer than the column; 22003: a number out of
 * its range; 22021: a character the database does not store in text, PostgreSQL's NUL) becomes an
 * {@link InvalidRequestException}, for the same reason.</li>
 * </ul>
 */
public class DataGuardListener implements ExecuteListener {

    private static final long serialVersionUID = 1L;

    @Override
    public void executeStart(ExecuteContext ctx) {
        check(ctx.query());
        var batch = ctx.batchQueries();
        if (batch != null) {
            for (var query : batch) {
                check(query);
            }
        }
    }

    private static void check(Query query) {
        if (query == null) {
            return;
        }
        check(query.getBindValues());
    }

    static void check(List<Object> values) {
        for (var value : values) {
            if (value instanceof String text && !wellFormed(text)) {
                throw new InvalidRequestException("text with an unpaired surrogate: not Unicode");
            }
            if (value instanceof Double d && !Double.isFinite(d) || value instanceof Float f && !Float.isFinite(f)) {
                throw new InvalidRequestException("a number must be finite: " + value);
            }
        }
    }

    static boolean wellFormed(String text) {
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (Character.isHighSurrogate(c) && i + 1 < text.length() && Character.isLowSurrogate(text.charAt(i + 1))) {
                i++;
            } else if (Character.isSurrogate(c)) {
                return false;
            }
        }
        return true;
    }

    @Override
    public void exception(ExecuteContext ctx) {
        var sql = ctx.sqlException();
        var state = sql == null ? null : sql.getSQLState();
        if (state == null) {
            return;
        }
        var unfit = switch (state) {
            case "22001" -> "a text longer than its field holds";
            case "22003" -> "a number out of its field's range";
            case "22021" -> "a character a text field cannot hold";
            default -> null;
        };
        if (unfit != null) {
            ctx.exception(new InvalidRequestException(unfit));
            return;
        }
        if (!state.startsWith("23")) {
            return;
        }
        ctx.exception(new ConstraintViolationException(switch (state) {
            case "23502" -> "a required field has no value";
            case "23503", "23506" -> "a reference to a row that does not exist, or a row that is still referenced";
            case "23505" -> "a value that is already taken";
            default -> "the data refuses the change";
        }));
    }
}
