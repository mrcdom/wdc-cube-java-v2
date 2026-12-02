package br.com.wdc.framework.jooq;

import org.jooq.DSLContext;

/**
 * Execution context of a query: manages unique aliases and gives access to the {@link DSLContext}.
 * <p>
 * The {@code DSLContext} is <b>injected</b> (not read from a global holder), so that each application supplies its own — see
 * {@code JsonQueryBuilder.setDSLContextSupplier}.
 * </p>
 */
public class QueryContext {

    private final DSLContext jooq;
    private int uniqueInt;

    /** A mapping whose projection is being built, and whether it was reached as the one row of a 1:1 relation. */
    private record Step(Object query, boolean single) {
    }

    /** The mappings being projected, from the root of the query down to the relation being built. */
    private final java.util.ArrayList<Step> path = new java.util.ArrayList<>();

    public QueryContext(DSLContext jooq) {
        this.jooq = jooq;
    }

    public String alias(String name) {
        return name + nextUniqueInt();
    }

    public int nextUniqueInt() {
        return ++uniqueInt;
    }

    public DSLContext dsl() {
        return jooq;
    }

    /** Builds a relation's subquery with {@code query} on the path: one row ({@code single}), or a collection. */
    <R> R within(Object query, boolean single, java.util.function.Supplier<R> build) {
        path.add(new Step(query, single));
        try {
            return build.get();
        } finally {
            path.remove(path.size() - 1);
        }
    }

    /** Builds a projection with {@code query} as the root of the path, when nothing is on it yet. */
    <R> R withRoot(Object query, java.util.function.Supplier<R> build) {
        return path.isEmpty() ? within(query, false, build) : build.get();
    }

    /**
     * Whether a collection of {@code elements}, asked from the mapping now being projected, would repeat for each
     * element the collection it already belongs to: the mapping was reached as an element's 1:1 relation, and
     * {@code elements} is already on the way down to it (an item's purchase, and that purchase's items).
     */
    boolean repeatsAnElementOf(Object elements) {
        if (path.isEmpty() || !path.get(path.size() - 1)
                .single()) {
            return false;
        }
        for (var step : path) {
            if (step.query() == elements) {
                return true;
            }
        }
        return false;
    }
}
