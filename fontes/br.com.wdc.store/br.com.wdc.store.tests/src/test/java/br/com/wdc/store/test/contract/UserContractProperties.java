package br.com.wdc.store.test.contract;

import static br.com.wdc.store.test.contract.ContractRun.text;
import static br.com.wdc.store.test.contract.Gen.label;
import static br.com.wdc.store.test.contract.Gen.limits;
import static br.com.wdc.store.test.contract.Gen.offsets;
import static br.com.wdc.store.test.contract.Gen.orderOrNone;
import static br.com.wdc.store.test.contract.Gen.refs;
import static br.com.wdc.store.test.contract.Gen.texts;
import static br.com.wdc.store.test.contract.Gen.weighted;

import java.util.ArrayList;
import java.util.List;

import br.com.wdc.framework.domain.projection.ProjectionValues;
import br.com.wdc.framework.domain.security.PasswordVerifiers;
import br.com.wdc.store.domain.user.User;
import br.com.wdc.store.domain.user.UserCriteria;
import br.com.wdc.store.domain.user.UserRepository;
import br.com.wdc.store.test.contract.Gen.Ref;
import br.com.wdc.store.test.util.TestEnvironment;
import net.jqwik.api.Arbitraries;
import net.jqwik.api.Arbitrary;
import net.jqwik.api.Combinators;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.Provide;
import net.jqwik.api.statistics.Statistics;
import net.jqwik.api.lifecycle.AfterContainer;
import net.jqwik.api.lifecycle.BeforeContainer;

/**
 * The user repository answers the same through the REST API as it does locally (see
 * {@link ProductContractProperties}).
 */
class UserContractProperties {

    private static TestEnvironment env;

    private static final String PASSWORD = "s3cret";
    private static final String VERIFIER = PasswordVerifiers.fromPassword(PASSWORD);

    @BeforeContainer
    static void start() {
        env = new TestEnvironment(TestEnvironment.Mode.REST);
        env.start();
    }

    @AfterContainer
    static void stop() {
        env.stop();
    }

    @Property(tries = 200)
    void localAndRestAgree(@ForAll("operations") List<Op> operations) {
        env.resetDatabase();
        // The same password, as each side takes it: to the repository it is already the verifier, through REST it is
        // the password (with security off it comes as typed), and the server stores its verifier
        var local = run(ContractRun.local(), new Side(UserRepository.BEAN.get(), VERIFIER), operations);
        env.resetDatabase();
        var rest = run(ContractRun.rest(), new Side(env.userRepo(), PASSWORD), operations);
        ContractRun.assertAgree(local, rest);
        // Writes that only ever fail would agree too: some runs must insert a user
        boolean inserted = local.lines.stream().anyMatch(l -> l.startsWith("Insert[") && l.contains("-> true"));
        Statistics.label("inserts a user")
                .collect(inserted)
                .coverage(c -> c.check(true).percentage(p -> p >= 10));
    }

    /** One side of the comparison: its repository, and the password as it takes one. */
    record Side(UserRepository repo, String password) {
    }

    private static ContractRun run(ContractRun run, Side side, List<Op> operations) {
        var repo = side.repo();
        var ids = new ArrayList<Long>();
        for (var u : repo.fetch(new UserCriteria()
                .withOrderBy(UserCriteria.OrderBy.OLDEST_FIRST))) {
            ids.add(u.id());
        }
        for (var op : operations) {
            run.record(op.toString(), () -> op.apply(side, ids));
        }
        run.record("final table", () -> {
            var rows = new ArrayList<String>();
            for (var u : repo.fetch(new UserCriteria()
                    .withOrderBy(UserCriteria.OrderBy.OLDEST_FIRST))) {
                rows.add(render(u, ids));
            }
            return String.join("\n    ", rows);
        });
        return run;
    }

    static String render(User u, List<Long> ids) {
        // The password is not compared: through REST it never comes back, by design
        return "User{id=" + label(u.id(), ids) + ", userName=" + text(u.userName()) + ", name=" + text(u.name())
                + ", roles=" + text(u.roles()) + "}";
    }

    // :: Operations

    sealed interface Op {
        String apply(Side side, List<Long> ids);
    }

    /** What a write carries; the password, when it has one, is the side's ({@link Side#password()}): never compared. */
    record Values(String userName, String name, String roles, boolean withPassword) {
        User toUser(Side side) {
            return new User()
                    .withUserName(userName)
                    .withPassword(withPassword ? side.password() : null)
                    .withName(name)
                    .withRoles(roles);
        }

        @Override
        public String toString() {
            return "{userName=" + text(userName) + ", name=" + text(name) + ", roles=" + text(roles) + ", password="
                    + withPassword + "}";
        }
    }

    /** The fields a projection marks: bit 0 id, 1 userName, 2 password, 3 name, 4 roles. */
    static User projection(int mask, boolean withPassword) {
        var pv = ProjectionValues.INSTANCE;
        return new User()
                .withId((mask & 1) != 0 ? pv.i64 : null)
                .withUserName((mask & 2) != 0 ? pv.str : null)
                .withPassword(withPassword && (mask & 4) != 0 ? pv.str : null)
                .withName((mask & 8) != 0 ? pv.str : null)
                .withRoles((mask & 16) != 0 ? pv.str : null);
    }

    record Insert(Values values) implements Op {
        public String apply(Side side, List<Long> ids) {
            var user = values.toUser(side);
            boolean ok = side.repo().insert(user);
            if (ok && user.id() != null) {
                ids.add(user.id());
            }
            return ok + " id=" + label(user.id(), ids);
        }
    }

    enum UpdateMode {
        ONLY_VALUES, AGAINST_OLD_STATE, WITH_PROJECTION
    }

    record Update(Ref ref, Values values, UpdateMode mode, int mask) implements Op {
        public String apply(Side side, List<Long> ids) {
            var repo = side.repo();
            var id = ref.resolve(ids);
            var user = values.toUser(side)
                    .withId(id);
            return switch (mode) {
                case ONLY_VALUES -> String.valueOf(repo.update(user));
                case AGAINST_OLD_STATE -> String.valueOf(repo.update(user, repo.fetchById(id, null)));
                case WITH_PROJECTION -> String.valueOf(repo.update(user, null, projection(mask, true)));
            };
        }
    }

    record Delete(Ref ref) implements Op {
        public String apply(Side side, List<Long> ids) {
            return String.valueOf(side.repo().delete(new UserCriteria()
                    .withUserId(ref.resolve(ids))));
        }
    }

    record FetchById(Ref ref, int mask) implements Op {
        public String apply(Side side, List<Long> ids) {
            // The password is not asked for: through REST it is never read, by design
            var u = side.repo()
                    .fetchById(ref.resolve(ids), mask == 0 ? null : projection(mask, false));
            return u == null ? "null" : render(u, ids);
        }
    }

    enum Filter {
        USERNAME_CONTAINING, USERNAME_STARTING_WITH, USERNAME_EQ, NAME_ILIKE, NAME_LIKE, ROLES_CONTAINING, ID_NE, ID_IN,
        ID_GT
    }

    record Search(Filter filter, String fragment, List<Ref> refs, UserCriteria.OrderBy order, int offset, int limit)
            implements Op {

        UserCriteria criteria(List<Long> ids) {
            var c = new UserCriteria()
                    .withOrderBy(order);
            Long first = refs.isEmpty() ? null : refs.get(0).resolve(ids);
            switch (filter) {
                case USERNAME_CONTAINING -> c.userName().containing(fragment);
                case USERNAME_STARTING_WITH -> c.userName().startingWith(fragment);
                case USERNAME_EQ -> c.userName().eq(fragment);
                case NAME_ILIKE -> c.name().ilike(fragment);
                case NAME_LIKE -> c.name().like(fragment);
                case ROLES_CONTAINING -> c.roles().containing(fragment);
                case ID_NE -> c.userId().ne(first);
                case ID_IN -> c.userId().in(refs.stream().map(r -> r.resolve(ids)).toList());
                case ID_GT -> c.userId().gt(first);
            }
            return c;
        }

        public String apply(Side side, List<Long> ids) {
            var repo = side.repo();
            var found = repo.fetch(criteria(ids), offset, limit).stream().map(u -> render(u, ids)).toList();
            return "count=" + repo.count(criteria(ids)) + " " + found;
        }

        @Override
        public String toString() {
            return "Search[" + filter + " text=" + text(fragment) + " refs=" + refs + " order=" + order + " offset="
                    + offset + " limit=" + limit + "]";
        }
    }

    // :: Generators

    @Provide
    Arbitrary<List<Op>> operations() {
        return Arbitraries.frequencyOf(
                weighted(4, insert()),
                weighted(4, update()),
                weighted(1, delete()),
                weighted(2, fetchById()),
                weighted(3, search()))
                .list()
                .ofMinSize(1)
                .ofMaxSize(12);
    }

    static Arbitrary<String> roles() {
        return Arbitraries.frequencyOf(
                weighted(4, Arbitraries.of("CUSTOMER", "ADMIN", "MANAGER", "ADMIN,MANAGER", "CUSTOMER,ADMIN", "")),
                weighted(1, texts()));
    }

    static Arbitrary<Values> values() {
        // Mostly with a password: a user without one is refused on insert (the column is NOT NULL)
        var withPassword = Arbitraries.integers()
                .between(0, 4)
                .map(n -> n != 0);
        return Combinators.combine(texts(), texts(), roles(), withPassword).as(Values::new);
    }

    static Arbitrary<Op> insert() {
        return values().map(Insert::new);
    }

    static Arbitrary<Op> update() {
        return Combinators.combine(refs(), values(), Arbitraries.of(UpdateMode.class), Arbitraries.integers()
                .between(0, 31)).as(Update::new);
    }

    static Arbitrary<Op> delete() {
        return refs().map(Delete::new);
    }

    static Arbitrary<Op> fetchById() {
        return Combinators.combine(refs(), Arbitraries.integers()
                .between(0, 31)).as(FetchById::new);
    }

    static Arbitrary<Op> search() {
        return Combinators.combine(Arbitraries.of(Filter.class), texts(), refs().list()
                .ofMaxSize(3), orderOrNone(UserCriteria.OrderBy.class), offsets(), limits()).as(Search::new);
    }
}
