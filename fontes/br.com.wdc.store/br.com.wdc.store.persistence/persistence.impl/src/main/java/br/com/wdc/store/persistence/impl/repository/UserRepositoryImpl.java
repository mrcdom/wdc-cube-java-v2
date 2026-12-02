package br.com.wdc.store.persistence.impl.repository;

import static br.com.wdc.framework.domain.repository.Repository.changed;
import static br.com.wdc.store.persistence.impl.scheme.Sequences.SQ_USER;
import static br.com.wdc.store.persistence.impl.scheme.tables.EnUser.EN_USER;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;

import org.jooq.Condition;
import org.jooq.SortField;
import org.jooq.impl.DSL;

import br.com.wdc.framework.domain.exception.InvalidRequestException;
import br.com.wdc.framework.domain.repository.RowCap;
import br.com.wdc.framework.domain.security.PasswordVerifiers;
import br.com.wdc.framework.domain.security.ScramVerifier;
import br.com.wdc.framework.jooq.CriterionTranslator;
import br.com.wdc.framework.jooq.JsonChildQueryBuilder;
import br.com.wdc.framework.jooq.JsonQuery;
import br.com.wdc.framework.jooq.JsonQueryBuilder;
import br.com.wdc.store.domain.user.User;
import br.com.wdc.store.domain.user.UserCriteria;
import br.com.wdc.store.domain.user.UserRepository;
import br.com.wdc.store.persistence.impl.scheme.tables.EnUser;
import br.com.wdc.store.persistence.impl.util.BaseRepositoryImpl;

public class UserRepositoryImpl extends BaseRepositoryImpl  implements UserRepository {
    
    // @formatter:off
    public static final JsonQuery<User, EnUser> QUERY = new JsonQueryBuilder<User, EnUser>()
            .setAlias("u")
            .setBeanFactory(User::new)
            .setTableFactory(EN_USER::as)
            .setDSLContextSupplier(UserRepositoryImpl::dsl)
            .setOrdering(UserRepositoryImpl::orderingOf)
            .addI64("id", u -> u.id(), (u, v) -> u.withId(v), t -> t.ID)
            .addStr("userName", u -> u.userName(), (u, v) -> u.withUserName(v), t -> t.USERNAME)
            .addStr("password", u -> u.password(), (u, v) -> u.withPassword(v), t -> t.PASSWORD)
            .addStr("name", u -> u.name(), (u, v) -> u.withName(v), t -> t.NAME)
            .addStr("roles", u -> u.roles(), (u, v) -> u.withRoles(v), t -> t.ROLES)
            .build();
    // @formatter:on

    /**
     * Translates the requested ordering into {@code ORDER BY}, against the given table.
     *
     * <p>
     * This is where a provisioned ordering becomes columns: the criteria name the effect, and the choice of columns — and
     * of the tie-breaker — lives in the repository, which is what knows the schema. Every ordering by a non-unique field
     * breaks ties by the key; without that, two runs of the same query could return the rows in different orders.
     * </p>
     *
     * <p>
     * Takes {@code Object} because it is also called from another repository's child collection, where the criteria may
     * not be of this type — in that case, as with no order asked for, by key.
     * </p>
     */
    public static List<SortField<?>> orderingOf(EnUser t, Object criteriaObj) {
        if (!(criteriaObj instanceof UserCriteria criteria) || criteria.orderBy() == null) {
            return List.of(t.ID.asc()); // none asked for: by key — a slice of rows in no order is no page
        }
        return switch (criteria.orderBy()) {
        case OLDEST_FIRST -> List.of(t.ID.asc());
        case NEWEST_FIRST -> List.of(t.ID.desc());
        case NAME_A_TO_Z -> List.of(t.NAME.asc(), t.ID.asc());
        case LOGIN_A_TO_Z -> List.of(t.USERNAME.asc(), t.ID.asc());
        };
    }

    // :: Query helpers

    public static Condition applyConditions(JsonChildQueryBuilder<?, EnUser> cq) {
        if (cq.getCriteria() instanceof UserCriteria criteria) {
            return new ApplyConditions(cq.getChildTable()).apply(criteria);
        }
        return DSL.noCondition();
    }

    private static Condition applyConditions(EnUser t, UserCriteria criteria) {
        return new ApplyConditions(t).apply(criteria);
    }

    // :: UserRepository implementation

    @Override
    public boolean insert(User user) {
        requireVerifier(user.password());
        var dsl = dsl();

        if (user.id() == null) {
            user.withId(dsl.nextval(SQ_USER));
        }

        var step = dsl.insertInto(EN_USER)
                .set(EN_USER.ID, user.id());

        if (user.userName() != null) {
            step.set(EN_USER.USERNAME, user.userName());
            step.set(EN_USER.USERNAME_KEY, loginKey(user.userName()));
        }
        if (user.password() != null) {
            step.set(EN_USER.PASSWORD, user.password());
        }
        if (user.name() != null) {
            step.set(EN_USER.NAME, user.name());
        }
        if (user.roles() != null) {
            step.set(EN_USER.ROLES, user.roles());
        }

        return step.execute() > 0;
    }

    /**
     * The login as it is unique: trimmed, in lower case ({@code EN_USER.USERNAME_KEY}, under a unique constraint).
     * "Admin" and "admin " are the same login — a second one is refused as taken — and a sign-in finds the user by it.
     */
    public static String loginKey(String userName) {
        return userName.trim()
                .toLowerCase(Locale.ROOT);
    }

    /**
     * What a user's sessions stand on — the login, the roles and the password's verifier — as one digest (SHA-256,
     * Base64): it changes when any of them does, and a password written again gets a new salt, so even the same password
     * changes it. It never leaves the server.
     */
    public static String sessionStampOf(String userName, String roles, String verifier) {
        try {
            var digest = java.security.MessageDigest.getInstance("SHA-256");
            for (var part : new String[] { userName, roles, verifier }) {
                digest.update((part == null ? "" : part).getBytes(java.nio.charset.StandardCharsets.UTF_8));
                digest.update((byte) 0);
            }
            return java.util.Base64.getEncoder()
                    .encodeToString(digest.digest());
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new AssertionError("SHA-256 not available", e);
        }
    }

    /** The {@link #sessionStampOf(String, String, String) stamp} of the user as stored now; {@code null} when absent. */
    public static String sessionStampOf(long userId) {
        var row = dsl().select(EN_USER.USERNAME, EN_USER.ROLES, EN_USER.PASSWORD)
                .from(EN_USER)
                .where(EN_USER.ID.eq(userId))
                .fetchOne();
        return row == null ? null : sessionStampOf(row.value1(), row.value2(), row.value3());
    }

    /**
     * {@code EN_USER.PASSWORD} holds verifiers ({@link PasswordVerifiers}), never a password: whoever writes one here
     * has already turned the password into its verifier (the REST API does it for its clients).
     */
    private static void requireVerifier(String password) {
        if (password != null && ScramVerifier.parse(password) == null) {
            throw new InvalidRequestException("the password must be stored as its verifier");
        }
    }

    @Override
    public boolean update(User newBean, User oldBean, User projection) {
        if (newBean == null) {
            throw new InvalidRequestException("update of User without the new state");
        }

        if (newBean.id() == null) {
            throw new InvalidRequestException("update of User without the key (id)");
        }

        if (projection == null) {
            projection = this.newProjection();
            if (oldBean == null) {
                oldBean = new User(); // neither a projection nor the old state: the fields with a value
            }
        }

        var dsl = dsl();
        var step = dsl.update(EN_USER).set(EN_USER.ID, newBean.id());

        boolean hasChanges = false;

        if (changed(newBean, oldBean, projection, u -> u.userName())) {
            step.set(EN_USER.USERNAME, newBean.userName());
            step.set(EN_USER.USERNAME_KEY, newBean.userName() == null ? null : loginKey(newBean.userName()));
            hasChanges = true;
        }
        // The column is required: a password without a value is never written, whatever the old state says. One read
        // here carries the verifier, one read through the API never does — the same update means the same in both.
        if (newBean.password() != null && changed(newBean, oldBean, projection, u -> u.password())) {
            requireVerifier(newBean.password());
            step.set(EN_USER.PASSWORD, newBean.password());
            hasChanges = true;
        }
        if (changed(newBean, oldBean, projection, u -> u.name())) {
            step.set(EN_USER.NAME, newBean.name());
            hasChanges = true;
        }
        if (changed(newBean, oldBean, projection, u -> u.roles())) {
            step.set(EN_USER.ROLES, newBean.roles());
            hasChanges = true;
        }

        if (!hasChanges) {
            return false;
        }

        return step.where(EN_USER.ID.eq(newBean.id())).execute() > 0;
    }

    @Override
    public int delete(UserCriteria criteria) {
        // The field always exists; what matters is whether it is set. Without this guard, empty criteria would
        // translate to noCondition() and the DELETE would wipe the whole table.
        if (criteria == null || !criteria.hasUserId()) {
            throw new InvalidRequestException("delete of User without the key (id)");
        }

        var dsl = dsl();
        return dsl.deleteFrom(EN_USER)
                .where(applyConditions(EN_USER, criteria))
                .execute();
    }

    @Override
    public int count(UserCriteria criteria) {
        var dsl = dsl();
        return dsl.selectCount()
                .from(EN_USER)
                .where(applyConditions(EN_USER, criteria))
                .fetchOne()
                .value1();
    }

    @Override
    public List<User> fetch(UserCriteria criteria, int offset, int limit) {
        var queryLimit = RowCap.queryLimit(offset, limit);
        var prjBean = projectionFrom(criteria);

        return RowCap.fetched(limit, QUERY.fetchToList(prjBean, (t, q) -> {
            var cond = applyConditions(t, criteria);
            var step = q.where(cond);

            step.orderBy(orderingOf(t, criteria));

            step.limit(queryLimit);
            if (offset > 0) {
                step.offset(offset);
            }
        }));
    }


    // :: Internal

    private User projectionFrom(UserCriteria criteria) {
        if (criteria != null && criteria.projection() != null) {
            var prj = criteria.projection();
            if (prj.id() == null) {
                prj.withId(0L);
            }
            return prj;
        }
        return this.newProjection();
    }

    static class ApplyConditions {

        EnUser enUser;

        ApplyConditions(EnUser t) {
            this.enUser = t;
        }

        /**
         * The conditions for the fields that are set.
         *
         * <p>
         * Walking the fields and assembling the {@code AND} live in {@link CriterionTranslator}; here is only what is
         * specific to the entity — the column of each field and, for the password, the value conversion. Empty criteria
         * result in {@code noCondition()}, not in a false condition.
         * </p>
         */
        public Condition apply(UserCriteria criteria) {
            if (criteria == null) {
                return DSL.noCondition();
            }
            return CriterionTranslator.and(Arrays.asList(
                    CriterionTranslator.translate(enUser.ID, criteria.userId()),
                    CriterionTranslator.translate(enUser.USERNAME, criteria.userName()),
                    CriterionTranslator.translate(enUser.NAME, criteria.name()),
                    CriterionTranslator.translate(enUser.ROLES, criteria.roles()),
                    CriterionTranslator.anyOf(criteria.anyOf(), this::apply)));
        }
    }
}
