package br.com.wdc.framework.jooq;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.function.Function;

import org.jooq.Condition;
import org.jooq.Field;
import org.jooq.Table;
import org.jooq.TableField;
import org.jooq.impl.DSL;

import br.com.wdc.framework.domain.criteria.Criterion;
import br.com.wdc.framework.domain.criteria.Operator;
import br.com.wdc.framework.domain.criteria.TextCriterion;
import br.com.wdc.framework.domain.exception.InvalidRequestException;

/**
 * Translates a criteria field into a jOOQ condition.
 *
 * <p>
 * Written once, here, instead of repeated per entity: a change in the way of filtering is not multiplied across every
 * {@code ApplyConditions}, and adding a new operator means touching only this file.
 * </p>
 *
 * <p>
 * What stays per entity is only what it knows and the framework does not: which column matches each field and, when
 * the domain type differs from the column's, how to convert the value — with the types checked at compile time.
 * </p>
 *
 * <p>
 * <b>A field that is not set returns {@code null}</b> and stays out of the query; an entirely empty criteria results in
 * {@code noCondition()} — never a false condition, which would turn "no filter" into "no results".
 * </p>
 */
public final class CriterionTranslator {

    private CriterionTranslator() {
        // NOOP
    }

    /** Condition of a field whose value goes to the database as is. */
    public static <V> Condition translate(Field<V> column, Criterion<?, V> criterion) {
        return translate(column, criterion, null);
    }

    /**
     * Condition of a field whose value must be converted before reaching the column.
     *
     * @param <A> type of the value in the domain — the enum, {@code OffsetDateTime}, {@code Double}
     * @param <B> type of the column — {@code String}, {@code LocalDateTime}, {@code BigDecimal}
     */
    public static <A, B> Condition translate(Field<B> column, Criterion<?, A> criterion, Function<A, B> converter) {
        if (criterion == null || !criterion.isSet()) {
            return null;
        }
        var ofField = new ArrayList<Condition>();
        for (var predicate : criterion.predicates()) {
            var c = condition(column, predicate, converter);
            if (c != null) {
                ofField.add(c);
            }
        }
        if (ofField.isEmpty()) {
            return null;
        }
        if (ofField.size() == 1) {
            return ofField.get(0);
        }
        // AND by default — that is what makes ge(start) with le(end) mean a range, and ne(1) with ne(2) exclude both.
        // It becomes OR only when the field was marked with or(), and the disjunction stays contained in the field.
        return criterion.disjunctive() ? DSL.or(ofField) : DSL.and(ofField);
    }

    /**
     * Condition of a field that applies to <b>several</b> columns: matches the row where any of them satisfies the
     * whole field — each column gets all of the field's requests, and the columns join with {@code OR}.
     *
     * <p>
     * It is the search for a term in several places — name, login, document — with a single criteria field. The
     * repository chooses the columns, so the disjunction stays a provisioned concept, like an ordering: the client
     * asks for the term, not for an {@code OR} over columns of its choice.
     * </p>
     *
     * @return {@code null} when the field is not set, or there are no columns — as {@link #translate(Field, Criterion)}
     */
    public static <V> Condition translateAny(List<? extends Field<V>> columns, Criterion<?, V> criterion) {
        var ofColumns = new ArrayList<Condition>(columns.size());
        for (var column : columns) {
            var c = translate(column, criterion);
            if (c != null) {
                ofColumns.add(c);
            }
        }
        if (ofColumns.isEmpty()) {
            return null;
        }
        return ofColumns.size() == 1 ? ofColumns.get(0) : DSL.or(ofColumns);
    }

    /**
     * Condition of a field over the given table, not over the one that declared the column.
     *
     * <p>
     * Serves the correlated subselect, where the table instance has its own alias. The column goes in as a
     * <b>name</b>: the field that goes into the query is the one resolved in {@code t}, already qualified by its alias.
     * </p>
     */
    public static <V> Condition translate(Table<?> t, TableField<?, V> column, Criterion<?, V> criterion) {
        if (criterion == null || !criterion.isSet()) {
            return null;
        }
        return translate(column(t, column), criterion, null);
    }

    /** Like {@link #translate(Table, TableField, Criterion)}, for a field that needs conversion. */
    public static <A, B> Condition translate(Table<?> t, TableField<?, B> column, Criterion<?, A> criterion,
            Function<A, B> converter) {
        if (criterion == null || !criterion.isSet()) {
            return null;
        }
        return translate(column(t, column), criterion, converter);
    }

    /**
     * The column, resolved in {@code t}.
     *
     * <p>
     * <b>Refuses when it does not exist, instead of ignoring the filter.</b> Returning {@code noCondition()} there would
     * deliver the whole set as if the filter had been applied — a wrong answer, and a silent one.
     * </p>
     */
    public static <V> Field<V> column(Table<?> t, TableField<?, V> column) {
        var field = t.field(column);
        if (field == null) {
            throw new IllegalArgumentException(
                    "column " + column.getName() + " does not exist in " + t.getName());
        }
        return field;
    }

    /**
     * Condition of the alternative groups ({@code Criteria.anyOf()}): at least one of them has to hold.
     *
     * <p>
     * Each group is translated by the same {@code apply} that translates the outer criteria, so a group has every
     * operator, and groups of its own. <b>A group that translates to no condition holds for every row</b>, and makes
     * the whole alternative hold: the result is then {@code null}, as for a field that is not set. Skipping that group
     * instead would turn "or anything" into "only the other groups".
     * </p>
     *
     * @return {@code null} when there are no groups, or when one of them does not filter
     */
    public static <C> Condition anyOf(List<C> groups, Function<C, Condition> apply) {
        if (groups == null || groups.isEmpty()) {
            return null;
        }
        var alternatives = new ArrayList<Condition>(groups.size());
        for (var group : groups) {
            var c = apply.apply(group);
            if (c == null || DSL.noCondition().equals(c)) {
                return null;
            }
            alternatives.add(c);
        }
        return alternatives.size() == 1 ? alternatives.get(0) : DSL.or(alternatives);
    }

    /** Joins the remaining conditions; an empty list returns {@code noCondition()}. */
    public static Condition and(List<Condition> conditions) {
        var useful = new ArrayList<Condition>();
        for (var c : conditions) {
            if (c != null) {
                useful.add(c);
            }
        }
        return useful.isEmpty() ? DSL.noCondition() : DSL.and(useful);
    }

    private static <A, B> Condition condition(Field<B> column, Criterion.Predicate<A> predicate,
            Function<A, B> converter) {

        var op = predicate.operator();

        if (op == Operator.IS_NULL) {
            return column.isNull();
        }
        if (op == Operator.IS_NOT_NULL) {
            return column.isNotNull();
        }

        var values = convert(predicate.values(), converter);
        if (!op.accepts(values.size())) {
            // Refused, not dropped: dropping it would leave the field set with no condition behind it, and a delete
            // guarded by "the key is set" would go out without a WHERE. From the wire, Criterion.restore refuses first.
            throw new IllegalArgumentException(
                    "criterion: " + op + " doesn't accept " + values.size() + " value(s)");
        }

        return switch (op) {
        // equal to nothing is IS NULL, as the criterion promises: "= NULL" would match no row, in silence
        case EQ -> values.get(0) == null ? column.isNull() : column.eq(values.get(0));
        case NE -> values.get(0) == null ? column.isNotNull() : column.ne(values.get(0));
        case GT -> column.gt(compared(op, values.get(0)));
        case GE -> column.ge(compared(op, values.get(0)));
        case LT -> column.lt(compared(op, values.get(0)));
        case LE -> column.le(compared(op, values.get(0)));
        // the escape is declared: it is what containing/startingWith use, and not every database has a default one
        case LIKE -> textual(column).like(pattern(op, values.get(0)), TextCriterion.ESCAPE);
        case ILIKE -> textual(column).likeIgnoreCase(pattern(op, values.get(0)), TextCriterion.ESCAPE);
        case BETWEEN -> column.between(compared(op, values.get(0)), compared(op, values.get(1)));
        case IN -> in(column, values);
        default -> null;
        };
    }

    /**
     * {@code like} and {@code ilike} are offered only on {@code TextCriterion}, which whoever declares the field picks by
     * the column type — so this cast is reached only for a textual column.
     */
    @SuppressWarnings("unchecked")
    private static <B> Field<String> textual(Field<B> column) {
        return (Field<String>) column;
    }

    /**
     * The pattern of a {@code LIKE}: text, or a refusal (400). {@code Criterion.restore} refuses first. A pattern that
     * ends in an escape left alone escapes nothing: some databases refuse it (PostgreSQL), others match nothing (H2) —
     * it is refused here, the same everywhere.
     */
    private static String pattern(Operator op, Object value) {
        if (!(value instanceof String text)) {
            throw new InvalidRequestException("criterion: " + op + " only applies to text");
        }
        int escapes = 0;
        for (int i = text.length() - 1; i >= 0 && text.charAt(i) == TextCriterion.ESCAPE; i--) {
            escapes++;
        }
        if (escapes % 2 != 0) {
            throw new InvalidRequestException("criterion: " + op + " pattern ends in an escape that escapes nothing");
        }
        return text;
    }

    /** A value compared by order: nothing is not before or after anything — refused (400) rather than matching no row. */
    private static <B> B compared(Operator op, B value) {
        if (value == null) {
            throw new InvalidRequestException("criterion: " + op + " needs a value");
        }
        return value;
    }

    /** In a list that may hold nothing ({@code null}): the values given, or no value. An empty list matches no row. */
    private static <B> Condition in(Field<B> column, List<B> values) {
        if (values.isEmpty()) {
            return DSL.falseCondition();
        }
        var given = values.stream()
                .filter(java.util.Objects::nonNull)
                .toList();
        if (given.size() == values.size()) {
            return column.in(values);
        }
        return given.isEmpty() ? column.isNull() : column.in(given)
                .or(column.isNull());
    }

    private static <A, B> List<B> convert(Collection<A> values, Function<A, B> converter) {
        var result = new ArrayList<B>(values.size());
        for (var v : values) {
            @SuppressWarnings("unchecked")
            var converted = converter == null ? (B) v : converter.apply(v);
            result.add(converted);
        }
        return result;
    }
}
