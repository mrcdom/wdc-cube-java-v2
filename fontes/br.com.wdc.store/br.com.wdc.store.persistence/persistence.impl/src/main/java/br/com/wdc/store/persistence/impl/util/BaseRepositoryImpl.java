package br.com.wdc.store.persistence.impl.util;

import java.math.BigDecimal;

import org.jooq.DSLContext;

import br.com.wdc.framework.domain.exception.InvalidRequestException;
import br.com.wdc.store.persistence.impl.StoreDSLContext;

public class BaseRepositoryImpl {

    protected static DSLContext dsl() {
        return StoreDSLContext.BEAN.get();
    }

    /**
     * A {@code NUMERIC} column's value.
     *
     * @throws InvalidRequestException for NaN or an infinity, which no {@code NUMERIC} holds
     */
    protected static BigDecimal decimal(Double value) {
        if (value == null) {
            return null;
        }
        if (!Double.isFinite(value)) {
            throw new InvalidRequestException("a number must be finite: " + value);
        }
        return BigDecimal.valueOf(value);
    }

    /** The key of a lookup that needs one: {@code null} is the caller's mistake, the same in-process and remotely. */
    protected static <K> K requireKey(K key, String what) {
        if (key == null) {
            throw new InvalidRequestException(what + " without the key");
        }
        return key;
    }
}
