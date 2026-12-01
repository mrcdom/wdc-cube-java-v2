# br.com.wdc.store.tests

The **automated tests** module of the WDC Store application. It contains tests that exercise everything from business services to complete workflows in the presentation layer, with no need for an HTTP server or browser.

## Structure

```mermaid
graph TD
    root["test/"]

    root --> repository["repository/ — CRUD tests"]
    repository --> AbstractTests["Abstract*RepositoryTest (bases)<br/><small>Product(38) Purchase(34) PurchaseItem(26) User(28)</small>"]
    repository --> LocalTests["*RepositoryTest<br/><small>jOOQ repositories (H2)</small>"]
    repository --> RestTests["Rest*RepositoryTest<br/><small>REST via API</small>"]
    repository --> SetTest["ProjectionSetTest<br/><small>A 1:N relation held in a Set</small>"]

    root --> LoginTest["StoreLoginTest.java<br/><small>Login flow</small>"]
    root --> CallTest["StoreCallTest.java<br/><small>Presentation calls</small>"]
    root --> WorkflowTest["StoreWorkflowTest.java<br/><small>Complete workflow (presentation)</small>"]
    root --> PlaceKeys["PlaceKeysTest.java<br/><small>Place keys and intents</small>"]
    root --> CartRestore["CartRestoreTest.java (7)<br/><small>Cart kept in the session scope and restored on reload</small>"]
    root --> RoleTestN["RoleTest.java (3)<br/><small>Parsing the roles</small>"]
    root --> Policy["DataPolicyTest (13), UserDataPolicyRestTest (8),<br/>PurchaseDataPolicyRestTest (14)<br/><small>Data access policy: rules, and the REST API with authentication on</small>"]
    root --> Wire["EntityGraphRecursionTest, RelationKeyProjectionTest,<br/>FetchByIdEndpointTest, OrderByWireCompatibilityTest,<br/>OpenApiSpecTest<br/><small>Codecs, projections, REST API</small>"]
    root --> Tx["TransactionServiceJtaTest,<br/>RemoteTransactionCoordinatorJtaTest,<br/>RemoteTransactionRestTest, RemoteTransactionOwnerRestTest,<br/>AfterCommitTest, IdempotentWritesRestTest<br/><small>Transactions (JTA, remote, owner per client, after the commit); a write once per call</small>"]
    root --> SignIn["LoginSecurityRestTest, LoginThrottleTest,<br/>PasswordMigrationTest, SessionsAcrossInstancesTest,<br/>persistence.rest.AuthRateLimitTest<br/><small>SCRAM sign-in, limits, sessions in the database across instances</small>"]
    root --> Images["ProductImageRestTest, ProductImageChangesTest<br/><small>Product images over REST; changes told after the commit</small>"]
    root --> Generated["MessagesCatalogTest, DesignTokensTest<br/><small>The UI texts and the design tokens: catalogs and generated code in step</small>"]
    root --> Misc["ApiResponseHeadersTest, StoreConfigTest,<br/>RemoteProtocolConformanceTest<br/><small>REST headers, the work directory, the remote protocol's fixtures</small>"]

    root --> contract["contract/ — local × REST properties"]
    root --> hostile["hostile/ — hostile input properties"]
    root --> fault["fault/ — fault injection properties<br/><small>FaultProxy, FaultyDataSource</small>"]

    root --> mock["mock/"]
    mock --> AppMock["StoreApplicationMock.java"]
    mock --> viewimpl["viewimpl/ — View mocks"]
    viewimpl --> AbstractVM["AbstractViewMock (base)"]
    viewimpl --> ViewMocks["Root, Login, Home, Cart,<br/>Product, ProductsPanel,<br/>PurchasesPanel, Receipt"]

    root --> util["util/ — Test setup"]
    util --> BaseBusiness["BaseBusinessTest<br/><small>H2 in-memory + jOOQ repos</small>"]
    util --> BaseRest["BaseRestApiTest<br/><small>Javalin + REST client</small>"]
    util --> BasePresentation["BasePresentationTest<br/><small>+ ApplicationMock</small>"]
    util --> Rules["ResetDatabaseRule, TestEnvironment"]
    util --> Executors["ScheduledExecutorForTest*<br/><small>Sync/Async/Delayed</small>"]
    util --> Channel["RemoteChannelListener, HostErrorLog<br/><small>A remote channel client's side; the host's ERROR lines</small>"]
```

## Approach

### Repository tests (`repository/`)

The repository tests follow an **Abstract → Concrete** hierarchy:

- **`Abstract*RepositoryTest`** — defines all test scenarios (insert, update, delete, fetch, projections, pagination, criteria, edge cases)
- **`*RepositoryTest`** — extends the abstract class using the jOOQ repositories (`TestEnvironment` in `LOCAL` mode, H2 in-memory)
- **`Rest*RepositoryTest`** — extends the abstract class using the HTTP repositories (`TestEnvironment` in `REST` mode: OkHttp + domain codecs → Javalin → jOOQ → H2)

This guarantees that both implementations (jOOQ and REST) pass exactly the same contract tests. The one difference is in the concrete classes: the alternative groups (`anyOf`) are server-side only, so `UserRepositoryTest` tests their translation and `RestUserRepositoryTest` tests that the client and the server refuse them.

Covered scenarios:

- **Projections** (`ProjectionValues`) to verify that only the requested fields are returned
- **Filter criteria** (`Criterion` operators by ID, by specific fields, by FK)
- **Pagination** (`fetch(criteria, offset, limit)`, `fetchPage`) and **ordering** (the `OrderBy` entries, e.g.: `NEWEST_FIRST`, `NAME_A_TO_Z`)
- **Edge cases**: nonexistent IDs, delete with no results, FK constraints

Each test starts from a clean database with seed data (`ResetDatabaseRule` → `DBCreate` with reset), guaranteeing determinism.

| Base class | Repository | Tests | Implementations |
|---|---|---|---|
| `AbstractUserRepositoryTest` | `UserRepository` | 28 | jOOQ, REST |
| `AbstractProductRepositoryTest` | `ProductRepository` + `fetchImage` | 38 | jOOQ, REST |
| `AbstractPurchaseRepositoryTest` | `PurchaseRepository` | 34 | jOOQ, REST |
| `AbstractPurchaseItemRepositoryTest` | `PurchaseItemRepository` | 26 | jOOQ, REST |

### Contract properties (`contract/`)

The repository tests above check chosen cases; the contract properties look for the ones nobody chose. With jqwik (on the JUnit Platform, beside the JUnit 4 tests through the vintage engine), `ProductContractProperties`, `UserContractProperties` and `PurchaseContractProperties` generate sequences of operations with hostile values (any script, control characters, half of a surrogate pair, NaN, out-of-range prices, empty and binary images, missing ids, negative and oversized slices) and run each one against the server's repository and, from the seed again, against the HTTP client: every answer, every refusal and the final tables must match. A failure is reduced to the shortest sequence that still disagrees. Ids are compared by the order they appeared in, since a failed insert may spend a sequence number on one side only.

The jqwik database of failed samples goes to `target/jqwik-database` (`junit-platform.properties`).

### Hostile input (`hostile/`)

The surfaces a client other than this project's can reach, sent what no client of this project writes (`HostileJson`: the API's own field names with values of any type, criteria with operators and values out of place, deep nesting, text that is no JSON):

- `ApiHostileInputProperties` — every repository operation of `docs/openapi.json`, with hostile bodies and path ids, security off so every write reads its body: never a 5xx, and every table still reads afterwards; and, beside the generated calls, every field of every entity schema with each value of the wrong type, one by one;
- `AuthHostileInputProperties` — the sign-in endpoints with hostile bodies (the per-address limit off, so no call stops at a 429), and the repository API with forged tokens: never a 5xx, and a forged token never reads anything;
- `RemoteHostileInputProperties` — the remote channel after a real handshake, signed in or not: request ids of any type, events for the views the host sent and for made-up ones, codes out of range, formData of any shape (values ciphered with the connection's key too), messages that are no object or no JSON. The session must still answer a valid navigation, and the host must log no error — it watches both SLF4J and the framework `Log`'s own output.

### Fault injection (`fault/`)

What a network and a database lose, injected where the code under test cannot tell it from the real thing:

- `RemoteTransactionFaultProperties` — writes through the REST API, in remote transactions and outside them, over `FaultProxy`, an HTTP proxy that drops a request before it arrives or its response after the server carried it out, or delivers it twice (as an HTTP client sending it again by itself does), on a connection of its own or on one kept alive. What the client was told must be what the database holds: a block that returned committed all of its writes, each once; one the server refused committed none; one that got no answer committed all or none. Once the abandoned transactions are swept, none is left open;
- `DatabaseFaultProperties` and `RemoteDatabaseFaultProperties` — writes in-process and through the REST API with `FaultyDataSource` failing one JDBC operation (getting a connection, switching autocommit, preparing, running, committing, rolling back): the same agreement between outcome and data, a `requiresNew` block standing on its own, and no connection left borrowed, no transaction left bound to the thread or open on the server;
- `RemoteChannelFaultProperties` — a signed-in user opens a product, adds it to the cart and buys it over the remote channel while the connection drops right after a step is sent, at once or a moment later; the client reconnects to the same session and sends the step again, with the same request id, as the browser does. Each step takes effect once (one purchase, with the quantity asked), each step's view comes, and the host logs no error.

### Mutation testing (`mutation.sh`)

Not part of the build: what the tests would not notice. `./mutation.sh` runs PIT with the tests of this module and of each framework and store module, mutating the classes every one of those modules compiled (the Maven plugin's cross-module support stops at a groupId); `./mutation.sh 'br.com.wdc.framework.jooq.*'` narrows it to a few. It needs a `mvn install` of `fontes/` first, takes about ten minutes for everything, and writes `target/pit-reports/index.html` and `mutations.csv`. Generated code (the jOOQ schema, the UI texts, the design tokens) and the randomized properties (`*Properties`, whose samples would kill a mutant one run and not the next) stay out. A surviving mutant is either a test to write, a defect, or a change nobody can observe — the last kind is most of them.

### Call tests (`StoreCallTest`)

They directly exercise the presentation calls (`CredentialsCheck`, `ProductQuery`, `ReceiptQuery`, `PurchasesPageQuery`, a `ResourceCreate` that fails and rolls back) and the domain repositories over an in-memory H2 database populated with seed data (`DBReset`).

### Presentation tests (`StoreLoginTest`, `StoreWorkflowTest`)

They simulate user interaction **at the presentation level** using view mocks. Each view mock exposes the `scope` it draws, making it possible to:

1. Fire the scope's actions as the user would (e.g.: `loginView.scope.onEnter.run("admin", "admin")`)
2. Inspect the resulting scope (e.g.: `homeView.scope.errorCode.get()`)
3. Navigate between screens, verifying transitions (e.g.: login → home → product → cart → receipt)

#### Example: complete purchase workflow

```java
public class StoreWorkflowTest extends BasePresentationTest {

    @Test
    public void testBuyProduct() {
        new LoginKeys(this.app).flip();
        var rootView = this.app.getRootView();

        // Sign in
        var loginView = LoginViewMock.cast(this.app.viewOf(rootView.scope.content.get()));
        loginView.scope.onEnter.run("admin", "admin");

        // Navigate to the product (the action belongs to the home's products panel)
        var homeView = HomeViewMock.cast(this.app.viewOf(rootView.scope.content.get()));
        homeView.getProductsPanelScope().onOpenProduct.run(DBReset.FLASH_DRIVE_2GB_ID);

        // Add to cart
        var productView = ProductViewMock.cast(this.app.viewOf(homeView.scope.content.get()));
        productView.scope.onAddToCart.run(1);

        // Check out
        var cartView = CartViewMock.cast(this.app.viewOf(homeView.scope.content.get()));
        cartView.scope.onBuy.run();

        // Verify the receipt
        var receiptView = ReceiptViewMock.cast(this.app.viewOf(homeView.scope.content.get()));
        Assert.assertNotNull(receiptView.scope.receipt.get());
    }
}
```

The full test (`testBuyProduct`) navigates through **5 screens** (login → home → product → cart → receipt), exercising real presenters with real repositories — only the views are mocks.

## Test infrastructure

### `BaseBusinessTest`

- Creates an Agroal pool over an in-memory H2 database (`jdbc:h2:mem:wedocode-store`)
- Configures `StoreConfig` directories, `ScheduledExecutor.BEAN`, `CryptoProvider.BEAN` and `StoreRepositoryBootstrap.initialize(...)` (jOOQ `DSLContext`, repository `BEAN`s, `StoreTransactions.BEAN`)
- In each test's `@Before`, runs `DBCreate` with reset (a clean database for every test)

### `TestEnvironment` and `ResetDatabaseRule`

`TestEnvironment` is a JUnit `@ClassRule` with two modes: `LOCAL` exposes the jOOQ repositories; `REST` also starts an embedded Javalin with `RepositoryApiRoutes` and the `RemoteTransactions.COORDINATOR`, and exposes `Http*Repository` clients over an `OkHttpTransport`. `withSecurity()` turns authentication on, as the backend does with a JWT secret; `withDataSource(...)` hands the repositories and the transactions a decorator of the pool in its place (the fault properties' `FaultyDataSource`); each test then logs in with `RestSession.signIn(env, userName)`, which gives it its own transport and HTTP repositories (`UserDataPolicyRestTest`, `PurchaseDataPolicyRestTest`). `ResetDatabaseRule` resets the database before each test.

### `BasePresentationTest`

Extends `BaseBusinessTest` and instantiates `StoreApplicationMock`, the tests' rendering technology: its own catalog with one view mock per scope class (`CartScope.class, (app, s) -> new CartViewMock(app, (CartScope) s)`) and `viewOf(scope)`, which makes the mock the first time it is asked for and keeps it while the scope is alive (weakly, by scope). `getRootView()` returns the root scope's view (`viewOf(getRootPresenter().scope)`); the others are obtained with `app.viewOf(...)` on the scope the parent holds (`scope.content.get()`).

### View mocks

Each mock (`LoginViewMock`, `CartViewMock`, `CartItemViewMock`, etc.) extends `AbstractViewMock<S extends Scope>`, is constructed with `(app, scope)` (`new CartViewMock(app, scope)`) and exposes:
- `scope` — the scope the view draws (reading its values and firing the actions, as the user would)
- `app` — the `StoreApplicationMock`, for requesting the views of inner scopes (`app.viewOf(...)`)
- `cast(Object)` — static method to get the mock with a type assertion

## Dependencies

- `persistence.impl` — real jOOQ repositories
- `br.com.wdc.store.presentation` — real presenters and calls
- `br.com.wdc.store.scripts` — `DBCreate` / `DBReset` for database setup
- `persistence.rest` — REST controllers (for the REST tests)
- `persistence.client` — REST client (OkHttp)
- Agroal + Narayana — connection pool and JTA (JTA tests)
- H2 Database — in-memory database
- Javalin — embedded HTTP server for the REST tests
- JUnit 4 — test framework
- Logback — logging in the tests
