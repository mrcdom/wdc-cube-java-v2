package br.com.wdc.framework.domain.repository;

import java.util.List;

import br.com.wdc.framework.domain.exception.InvalidRequestException;

/**
 * The most rows a query of a repository returns, and the slices it accepts — part of the repository's contract, the
 * same in-process and through the REST API.
 *
 * <p>
 * A negative {@code offset} or {@code limit} is refused, and so is a {@code limit} or page size above the cap. A
 * {@code fetch} without a limit that would bring more rows is refused too, instead of cut short: a list cut at the cap
 * would look complete to whoever shows it. The caller pages it with {@code limit} and {@code offset}, or with
 * {@code fetchPage}.
 * </p>
 */
public final class RowCap {

    public static final int MAX_ROWS = 1000;

    private RowCap() {
        // NOOP
    }

    /**
     * Checks the slice of a {@code fetch}, as the client of a remote repository does before sending it.
     *
     * @throws InvalidRequestException if the offset or the limit is negative, or the limit is above the cap
     */
    public static void checkSlice(int offset, int limit) {
        if (offset < 0) {
            throw new InvalidRequestException("'offset' must not be negative");
        }
        if (limit < 0) {
            throw new InvalidRequestException("'limit' must not be negative");
        }
        if (limit > MAX_ROWS) {
            throw new InvalidRequestException("limit above the maximum of " + MAX_ROWS + " rows");
        }
    }

    /**
     * The limit to query with: the requested one, or, when there is none ({@code 0}), one row past the cap — which
     * tells "exactly the cap" from "more than it".
     *
     * @throws InvalidRequestException if the slice is refused ({@link #checkSlice})
     */
    public static int queryLimit(int offset, int limit) {
        checkSlice(offset, limit);
        return limit == 0 ? MAX_ROWS + 1 : limit;
    }

    /**
     * The rows of a {@code fetch}, checked against the cap when the request had no limit.
     *
     * @throws InvalidRequestException if a query without limit brought more rows than the cap
     */
    public static <E> List<E> fetched(int requestedLimit, List<E> rows) {
        if (requestedLimit == 0 && rows.size() > MAX_ROWS) {
            throw new InvalidRequestException("more than " + MAX_ROWS + " rows: page the query with limit and offset");
        }
        return rows;
    }

    /**
     * @throws InvalidRequestException if the page is negative, or the page size is not between 1 and the cap — a page
     *         of 0 rows would be the whole table
     */
    public static void checkPage(int page, int pageSize) {
        if (page < 0) {
            throw new InvalidRequestException("page must not be negative");
        }
        if (pageSize < 1 || pageSize > MAX_ROWS) {
            throw new InvalidRequestException("pageSize must be between 1 and " + MAX_ROWS);
        }
    }

    /**
     * For a repository's check of the projections it is asked for: the collection {@code name} of a row may grow so
     * that it must be asked with a limit, of at most {@code max} rows — a slice the caller pages with its offset. A
     * collection not projected ({@code null} or empty) asks for nothing.
     *
     * @throws InvalidRequestException if the collection is projected without a limit, or with one above {@code max}
     */
    public static void requireLimit(java.util.Collection<?> collection, String name, int max) {
        if (collection == null || collection.isEmpty()) {
            return;
        }
        var limit = collection instanceof br.com.wdc.framework.commons.util.HasSlice slice ? slice.getLimit() : null;
        if (limit == null || limit < 1) {
            throw new InvalidRequestException("the collection '" + name + "' must be asked with a limit (at most " + max
                    + ")");
        }
        if (limit > max) {
            throw new InvalidRequestException("the 'limit' of the collection '" + name + "' must be at most " + max);
        }
    }
}
