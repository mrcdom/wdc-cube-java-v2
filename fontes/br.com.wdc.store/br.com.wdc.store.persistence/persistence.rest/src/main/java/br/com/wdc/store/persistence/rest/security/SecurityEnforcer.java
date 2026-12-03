package br.com.wdc.store.persistence.rest.security;

import br.com.wdc.framework.domain.criteria.Criteria;
import br.com.wdc.framework.domain.exception.AccessDeniedException;
import br.com.wdc.framework.domain.security.AuthenticationService;
import br.com.wdc.framework.domain.security.SecurityContext;
import br.com.wdc.framework.domain.security.policy.DataAccess;
import br.com.wdc.framework.domain.security.policy.DataPolicy;

/**
 * The requester of a REST call.
 * <p>
 * What the requester may do with the data is decided by the entity's data policy ({@code XxxDataPolicy}), asked
 * through {@link #accessTo}. If the {@link AuthenticationService} is not configured (local or test mode), there is no
 * requester, and the access is the policy's unrestricted one, asked for by name.
 */
public final class SecurityEnforcer {

    private SecurityEnforcer() {
    }

    /**
     * Requires an <b>authenticated</b> requester. Returns {@code null} if security is not active.
     *
     * @throws AccessDeniedException if security is active and there is no authenticated user
     */
    public static SecurityContext requireAuthenticated() {
        if (AuthenticationService.BEAN.get() == null) {
            return null;
        }
        var sc = SecurityContext.CURRENT.get();
        if (sc == null) {
            throw new AccessDeniedException("Authentication required");
        }
        return sc;
    }

    /**
     * What the requester may do with the entity of {@code policy}: by its roles, or everything when security is off.
     *
     * @throws AccessDeniedException if security is active and there is no authenticated user
     */
    public static <E, C extends Criteria> DataAccess<E, C> accessTo(DataPolicy<E, C> policy) {
        var sc = requireAuthenticated();
        return sc == null ? policy.unrestrictedAccess() : policy.accessFor(sc);
    }
}
