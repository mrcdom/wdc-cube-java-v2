package br.com.wdc.framework.domain.criteria;

/**
 * Criterion for a text field.
 *
 * <p>
 * Extends {@link ComparableCriterion} because text is ordered too — {@code name().ge("M")} is a legitimate query — and
 * adds pattern searches.
 * </p>
 *
 * <p>
 * <b>The wildcards are part of the value</b> of {@code like} and {@code ilike}: {@code like("%CAFE%")} differs from
 * {@code like("CAFE")}, exactly as in SQL, and {@link #ESCAPE} makes a wildcard literal. Adding them automatically
 * would seem convenient, but would take from whoever writes the query the ability to anchor at the start — which is
 * precisely what decides whether an index is used.
 * </p>
 *
 * @param <C> type of the {@code XxxCriteria} that holds this field
 */
public class TextCriterion<C> extends ComparableCriterion<C, String> {

    public TextCriterion(C owner, String name) {
        super(owner, name);
    }

    // Covariant return: without it, or() would return the superclass and the chain would lose like and ilike.
    @Override
    public TextCriterion<C> or() {
        super.or();
        return this;
    }

    @Override
    public TextCriterion<C> and() {
        super.and();
        return this;
    }

    /** {@code LIKE}, case-sensitive. Null or empty text adds no request. */
    public C like(String pattern) {
        return empty(pattern) ? owner() : add(Operator.LIKE, pattern);
    }

    /** {@code ILIKE}, case-insensitive. Null or empty text adds no request. */
    public C ilike(String pattern) {
        return empty(pattern) ? owner() : add(Operator.ILIKE, pattern);
    }

    /**
     * {@code ILIKE '%value%'} — the most common substring search, with the wildcards added for convenience. The value is
     * literal: a {@code %} or {@code _} in it is searched for, not taken as a wildcard.
     */
    public C containing(String fragment) {
        return empty(fragment) ? owner() : ilike("%" + escape(fragment) + "%");
    }

    /**
     * {@code ILIKE 'value%'} — anchored at the start, which is what lets the database use an index. The value is
     * literal, as in {@link #containing}.
     */
    public C startingWith(String prefix) {
        return empty(prefix) ? owner() : ilike(escape(prefix) + "%");
    }

    /** The escape character of patterns; the SQL translation declares it ({@code ESCAPE '\'}). */
    public static final char ESCAPE = '\\';

    /** The text as a literal inside a pattern: {@code %}, {@code _} and {@link #ESCAPE} itself get the escape in front. */
    public static String escape(String text) {
        var out = new StringBuilder(text.length() + 4);
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (ch == '%' || ch == '_' || ch == ESCAPE) {
                out.append(ESCAPE);
            }
            out.append(ch);
        }
        return out.toString();
    }

    private static boolean empty(String s) {
        return s == null || s.isEmpty();
    }
}
