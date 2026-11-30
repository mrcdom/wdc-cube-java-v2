package br.com.wdc.store.persistence.rest;

import java.util.List;

import br.com.wdc.framework.domain.exception.InvalidRequestException;

/**
 * The most rows a query of the repository API returns ({@code fetch}, {@code fetch-page}).
 *
 * <p>
 * A {@code limit} or {@code pageSize} above it is refused (400). A {@code fetch} without {@code limit} that would bring
 * more rows is refused too, instead of cut short: a list cut at the cap would look complete to whoever shows it. The
 * client pages it with {@code limit} and {@code offset}, or with {@code fetch-page}.
 * </p>
 */
public final class RowCap {

    public static final int MAX_ROWS = 1000;

    private RowCap() {
        // NOOP
    }

    /**
     * The limit to query with: the requested one, or, when there is none ({@code 0}), one row past the cap — which
     * tells "exactly the cap" from "more than it".
     *
     * @throws InvalidRequestException if the requested limit is above the cap
     */
    static int fetchLimit(int limit) {
        if (limit > MAX_ROWS) {
            throw new InvalidRequestException("limit above the maximum of " + MAX_ROWS + " rows");
        }
        return limit == 0 ? MAX_ROWS + 1 : limit;
    }

    /**
     * The rows of a {@code fetch}, checked against the cap when the request had no limit.
     *
     * @throws InvalidRequestException if a query without limit brought more rows than the cap
     */
    static <E> List<E> fetched(int requestedLimit, List<E> items) {
        if (requestedLimit == 0 && items.size() > MAX_ROWS) {
            throw new InvalidRequestException(
                    "more than " + MAX_ROWS + " rows: page the query with limit and offset");
        }
        return items;
    }

    /**
     * @throws InvalidRequestException if the page size is not between 1 and the cap — a page of 0 rows would be the
     *         whole table
     */
    static int pageSize(int pageSize) {
        if (pageSize < 1 || pageSize > MAX_ROWS) {
            throw new InvalidRequestException("pageSize must be between 1 and " + MAX_ROWS);
        }
        return pageSize;
    }
}
