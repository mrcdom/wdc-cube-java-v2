# WDC Store — Presentation

Presentation layer of the WDC Store system, implemented with the **Cube MVP** pattern. It contains the presenters, scopes, calls, DTOs and the navigation system. This layer is view-technology agnostic — it does not depend on React, Javalin or any UI framework.

## Dependencies

| Artifact | Role |
|----------|-------|
| `br.com.wdc.store.domain` | Entities, repositories, criteria |
| `framework-cube` | Cube MVP engine (presenters, scopes, views, navigation) |
| `jsr305` | `@Nullable` annotations (scope provided) |

Logging uses the framework's `Log` facade (`framework-commons`).

## Package Structure

```mermaid
graph TD
    root["br.com.wdc.store.presentation"]
    root --> StoreApp["StoreApplication.java"]
    root --> StorageKeys["StorageKeys.java"]

    root --> exception["exception/"]
    exception --> WrongParams["WrongParametersException.java"]
    exception --> ProductNotFound["ProductNotFoundException.java"]
    exception --> PurchaseNotFound["PurchaseNotFoundException.java"]

    root --> presenter["presenter/"]
    presenter --> RootK["RootKeys.java"]
    presenter --> RootP["RootPresenter.java"]
    presenter --> RootS["RootScope.java"]

    presenter --> open["open/"]
    open --> OpenP["OpenPresenter.java, OpenKeys.java"]
    open --> login["login/"]
    login --> LoginP["LoginPresenter.java, LoginKeys.java"]
    login --> LoginS["LoginScope.java"]
    login --> CredentialsChecks["calls/CredentialsCheck.java"]
    login --> LoginStructs["structs/Subject.java"]

    presenter --> restricted["restricted/"]
    restricted --> RestrictedP["RestrictedPresenter.java, RestrictedKeys.java"]
    restricted --> home["home/"]
    home --> HomeP["HomePresenter.java, HomeKeys.java"]
    home --> HomeS["HomeScope.java (with ProductsPanelScope and PurchasesPanelScope)"]
    home --> HomeStructs["structs/PurchaseInfo.java"]
    home --> HomeCalls["calls/PurchasesPageQuery.java"]

    restricted --> products["products/"]
    products --> ProductP["ProductPresenter.java, ProductKeys.java"]
    products --> ProductS["ProductScope.java"]
    products --> ProductCalls["calls/ProductQuery.java, ProductListQuery.java"]
    products --> ProductStructs["structs/ProductInfo.java"]

    restricted --> cart["cart/"]
    cart --> CartP["CartPresenter.java, CartKeys.java"]
    cart --> CartS["CartScope.java (with CartItemScope)"]
    cart --> CartMgr["CartManager.java"]
    cart --> CartCalls["calls/PurchaseCreate.java, ProductPricesQuery.java"]
    cart --> CartStructs["structs/CartItem.java"]

    restricted --> receipt["receipt/"]
    receipt --> ReceiptP["ReceiptPresenter.java, ReceiptKeys.java"]
    receipt --> ReceiptS["ReceiptScope.java"]
    receipt --> ReceiptCalls["calls/ReceiptQuery.java"]
    receipt --> ReceiptStructs["structs/ReceiptForm.java, ReceiptItem.java"]
```

## Navigation Hierarchy

The system has 8 places organized in 4 levels:

```mermaid
graph TD
    ROOT["ROOT (public)"]
    ROOT --> OPEN["OPEN (open)<br/><small>guard: if authenticated → RESTRICTED</small>"]
    ROOT --> RESTRICTED["RESTRICTED (restricted)<br/><small>guard: if not authenticated → OPEN</small>"]
    OPEN --> LOGIN["LOGIN (login)<br/><small>public area</small>"]
    RESTRICTED --> HOME["HOME (home)<br/><small>restricted area (requires Subject)</small>"]
    HOME --> PRODUCT["PRODUCT (product)<br/><small>?pr-id=N</small>"]
    HOME --> CART["CART (cart)"]
    HOME --> RECEIPT["RECEIPT (receipt)<br/><small>?rc-id=N</small>"]
```

Each place has a keys class (`XxxKeys`, in its presenter's package) that **declares the place** from the place of the keys it extends — `RootKeys → RestrictedKeys → HomeKeys → ProductKeys` — and is the only one that knows the names the place reads and writes in the intent, all with its two-letter prefix (`pr-id`, `rc-id`). The getters validate and never throw (the address comes from outside); the setter removes the name from the address when it receives the default. `StoreApplication.PLACES` lists all places, which loads the classes before an address is resolved by name. The full convention is in the Javadoc of `RootKeys`; `PlaceKeysTest` checks prefixes and the tree.

```java
// Navigate to a product's detail, from the current state
new ProductKeys(app)
        .withProductId(productId)
        .flip();

// Inside applyParameters: read, and redirect with the in-transit intent
var keys = new ProductKeys(this.app, intent);
if (keys.productId() == null) {
    new HomeKeys(this.app, intent).flip();
    return false;
}
```

The `OpenPresenter` and `RestrictedPresenter` presenters act as **navigation guards**: they redirect automatically based on the presence/absence of the `Subject`.

## Presenter Hierarchy

```mermaid
graph TD
    RootP["RootPresenter<br/><small>contentSlot → child scope<br/>Scope: RootScope</small>"]

    RootP --> OpenP["OpenPresenter<br/><small>Guard: redirects if authenticated</small>"]
    RootP --> RestrictedP["RestrictedPresenter<br/><small>Guard: redirects if not authenticated</small>"]

    OpenP --> LoginP["LoginPresenter<br/><small>Authentication<br/>Scope: LoginScope<br/>Call: CredentialsCheck</small>"]

    RestrictedP --> HomeP["HomePresenter<br/><small>contentSlot + panels (segments) + CartManager<br/>Scope: HomeScope ⊃ ProductsPanelScope, PurchasesPanelScope</small>"]

    HomeP --> ProductP["ProductPresenter<br/><small>Detail + add to cart<br/>Scope: ProductScope</small>"]
    HomeP --> CartP["CartPresenter<br/><small>Editing + purchase checkout<br/>Scope: CartScope</small>"]
    HomeP --> ReceiptP["ReceiptPresenter<br/><small>Receipt<br/>Scope: ReceiptScope</small>"]
```

### Presenters and segments

| What | How | Use |
|------|------|-----|
| **Presenter** | `AbstractCubePresenter<StoreApplication, XxxScope>`, made with its scope, managed by navigation via `applyParameters` | Places with their keys class (`XxxKeys`) |
| **Segment** | inner scope (`HomeScope.ProductsPanelScope`), actions bound by the presenter, view from each rendering technology's catalog, requested by the parent's view while it draws | Panels embedded in Home: no presenter of their own |

## Module Components

### StoreApplication

Abstract class that extends `CubeApplication`. Holds the global state:

- `subject` — authenticated user (`Subject`)
- `cart` — shopping cart (`CartManager`)
- `go(String)` / `go(CubeIntent)` — programmatic navigation (from `CubeApplication`)
- `PLACES` — the list of all places
- `alertUnexpectedError(...)` — error display via `RootPresenter`

### Repositories and authorization

Each call reaches the repositories it needs through the domain's service locator, read on each use (`ProductRepository.BEAN.get()`); the transaction of a write is opened by `ResourceWrite`, the base of the write verbs. Authorization (RBAC) sits at the trust boundary: in the REST endpoints (a data access policy per entity), which teavm.web goes through, since its presenters run in the browser. In the hosts where the presenters run on the server (Vaadin, local SWT, remote host), the client only triggers actions and the presenter decides each query.

### Scope

Each presenter has its `Scope` in **its own file**, next to it (`XxxScope.java`). A scope that only exists inside it — a Home panel, the cart row — is a public static inner class of it (`HomeScope.ProductsPanelScope`, `CartScope.CartItemScope`). Each observed field is a `Prop`, created with `prop(...)`; the presenter binds the scope to itself with `bind(...)`, and then `set` with a different value (`equals`) requests the redraw on its own — the presenter does not call `this.update()` afterwards. The view reads with `get()`. The scope declares its `CLASS_ID` (the bridge protocol classId); the presenter neither creates nor releases a view — each rendering technology draws the scope with the view its own catalog registers for the class, and lets go of it when the scope leaves the screen. Remote serialization is automatic (`ScopeSerializer`, via reflection over the public fields, writing the value of each `Prop`; a `Prop<Scope>`, like the `content` of Root and Home, is written as `"<field>ViewId"`):

```java
public class ProductScope extends Scope {
    public static final String CLASS_ID = "48b693f67410";

    public final Prop<ProductInfo> product = prop();
    public final Prop<Integer> errorCode = prop(0);
    public final Prop<Message> errorMessage = prop();
}

// ProductPresenter is made with it
public class ProductPresenter extends AbstractCubePresenter<StoreApplication, ProductScope> {
    public ProductPresenter(StoreApplication app) {
        super(app, new ProductScope());
        ...
    }
}
```

**Changing something inside an already-assigned value** (an item of a list) does not go through the prop: in that case, either assign a new value or call `this.update()`. A notice that may repeat with the same text carries a counter instead: `RootPresenter.alertUnexpectedError` increments `RootScope.errorSeq`, and the view shows the unexpected error as a toast whenever the count changes. A list whose items change gets one row scope per item instead (`CartScope.CartItemScope`, reconciled by `CartPresenter.syncRows`), so only the changed row redraws.

The JSON generated by the serializer uses `"#"` as the key for the `instanceId`:

```json
{ "#": "view-instance-id", "product": {...}, "errorCode": 0, "errorMessage": null }
```

A `Message` (`br.com.wdc.store.i18n`) is written as an object with its key and arguments, which the client translates in the user's language:

```json
{ "#": "view-instance-id", "product": {...}, "errorCode": 3, "errorMessage": { "key": "error.home.productNotFound", "args": {} } }
```

### Calls

Each operation the presenter requests from the repositories is a class in the module's `calls/` package (sibling of `structs/`), named by a verb as the suffix, in the spirit of the HTTP methods (table below). The request accumulates on the instance through fluent `withXxx(...)` setters and `run()` answers it; a new instance for each use:

```java
var product = new ProductQuery()
        .withProductId(id)
        .run();
```

The bases are generic and come from the framework (`br.com.wdc.framework.domain.resource`). The root is `ResourceCall<R>`, which only declares `run()`; each call reaches the repositories it uses itself, through their `BEAN` (`ProductRepository.BEAN.get()`). Below it:

| Suffix | HTTP | Safe | Idempotent | Base | The call implements |
|--------|------|------|------------|------|---------------------|
| `Query` | `GET` / `QUERY` | yes | yes | `ResourceQuery<R>` | `run()` |
| `Create` | `POST` | no | no | `ResourceCreate<R>` | `create()` |
| `Save` | `PUT` | no | yes | `ResourceSave<R>` | `save()` |
| `Update` | `PATCH` | no | not in general | `ResourceUpdate<R>` | `update()` |
| `Delete` | `DELETE` | no | yes | `ResourceDelete<R>` | `delete()` |

*Safe* means it changes nothing; *idempotent*, that running the same request again leaves the same state — what tells whether a call may be repeated (a `Create` never is: each run creates another record). A read has no transaction of its own (it reads in the caller's, if there is one). The four write verbs extend `ResourceWrite<R>`, whose final `run()` opens the transaction (or joins the caller's) and hands over to the verb's method, so no write is left outside one; its constructor is package-private, which keeps the list of write verbs closed. A write call hands over the transaction service of its module in the constructor, read when it runs: `super(StoreTransactions.BEAN::get)`.

What fits none of the verbs gets a verb of its own that says what it does, and extends `ResourceCall<R>` directly: `CredentialsCheck` authenticates the login (it checks the credentials, and also issues the auto-login token).

The response is an existing type; or a module struct (`structs/`), when other calls or the scope also use it; or an inner class of the call itself, when it only carries the response back to the caller (`CredentialsCheck.Result`).

| Call | Request | Response |
|---------|------------|----------|
| `CredentialsCheck` | `withUserName`, `withPassword` | `CredentialsCheck.Result` (SCRAM-SHA-256 exchange via `AuthenticationService`, checking the server's signature; without it, the password against the stored verifier) |
| `ProductQuery` | `withProductId` | `ProductInfo` |
| `ProductListQuery` | `withLimit` | `List<ProductInfo>` (without description) |
| `PurchasesPageQuery` | `withUserId`, `withPage`, `withPageSize` | `Page<PurchaseInfo>` (most recent first) |
| `ReceiptQuery` | `withPurchaseId` | `ReceiptForm` |
| `ProductPricesQuery` | `withProductIds` | `Map<Long, Double>` (current price by product id; a product gone is absent) |
| `PurchaseCreate` | `withUserId`, `withItems` | `Long` (purchase id) |

### DTOs (structs)

`Serializable` objects used to transfer data between layers:

- **Public fields** (no getters/setters) — except `Subject`, which keeps its fields private behind getters
- **`projection()`** (static, in the DTOs built from an entity: `Subject`, `ProductInfo`, `ReceiptItem`) — returns an entity instance indicating which fields to load
- **`create(...)`** (static) — factory that converts from the entity (or, for `CartItem`, from a `ProductInfo` and a quantity) to the DTO

| DTO | Package | Main fields |
|-----|--------|------------------|
| `Subject` | `open/login/structs/` | id, nickName |
| `ProductInfo` | `restricted/products/structs/` | id, image, name, description, price |
| `CartItem` | `restricted/cart/structs/` | id, image, name, price, quantity |
| `PurchaseInfo` | `restricted/home/structs/` | id, date, total, items (names) |
| `ReceiptForm` | `restricted/receipt/structs/` | date, total, items |
| `ReceiptItem` | `restricted/receipt/structs/` | id, description, value, quantity |

### Constants

- **`XxxKeys`** (one per place, in `presenter/**`) — the names each place reads and writes in the intent, typed
- **`StorageKeys`** — the client storage keys: the authentication tokens and the cart (`CART`, in the session scope — it survives a page reload, not the end of the session)

### CartManager

In-memory cart manager with an event system, kept across page reloads through a snapshot in the client's session storage (`HomePresenter` writes it on each change, restores it when Home starts for the same user, and removes it on sign-out):

- `addProduct(ProductInfo, quantity)` — adds or increments an item; answers what it holds (`Kept`), at most `MAX_QUANTITY` (9,999), with `limited` when more was asked
- `modifyProductQuantity(productId, quantity)` — changes the quantity, within the same bound; `null` when the product is not in the cart
- `reprice(prices)` — takes the current prices and drops the products gone, before a purchase ([ADR 0038](../../../docs/adr/0038-the-cart-buys-at-the-total-it-shows.md))
- `removeProduct(productId)` — removes an item
- `commit(Subject)` — persists the purchase through `PurchaseCreate` (one transaction) and returns its id
- `addCommitListener(ThrowingRunnable)` / `addChangeListener(ThrowingRunnable)` — listeners to reload panels
- `snapshot(userId)` / `Snapshot.parse(text)` — the kept form of the cart (`userId|productId:quantity,...`; names and prices are read again from the products on restore)

## Conventions

### Package organization by feature

Each feature follows the structure:
```mermaid
graph TD
    feature["presenter/restricted/&lt;feature&gt;/"]
    feature --> Presenter["&lt;Feature&gt;Presenter.java"]
    feature --> Scope["&lt;Feature&gt;Scope.java"]
    feature --> calls["calls/ (optional)"]
    calls --> Call["&lt;Thing&gt;Query.java, &lt;Thing&gt;Save.java"]
    feature --> structs["structs/ (optional)"]
    structs --> DTO["&lt;FeatureDTO&gt;.java"]
```

### Presenter pattern

```java
public class XxxPresenter extends AbstractCubePresenter<StoreApplication, XxxScope> {

    // 1. Logger
    private static final Log LOG = Log.getLogger(XxxPresenter.class);

    // 2. Internal fields — the scope is the base's `scope`, typed XxxScope (it lives in XxxScope.java, alongside;
    //    observed fields are Props; serialization via reflection)
    private ScopeSlot ownerSlot;

    // 3. Constructor: made with its scope, then binds the scope's actions with their bridge event codes
    public XxxPresenter(StoreApplication app) { super(app, new XxxScope()); }

    // 4. Cube API (applyParameters — ends with ownerSlot.setScope(this.scope) —, publishParameters)
    // 5. User Actions (onXxx)
    // 6. Messages (alertXxx, errorXxx)
}
```

### Error pattern

Presenters do not throw exceptions to the view. Instead, they use `errorCode` + `errorMessage` in the Scope — and `set` already requests the redraw. The message is a `Message` (a catalog key and its arguments), made by the generated factories of `Messages` ([`br.com.wdc.store.i18n`](../br.com.wdc.store.i18n/README.md)); the presenter carries no text, and each view shows it in the user's language:

```java
private void alertProductNotFound() {
    this.scope.errorCode.set(3);
    this.scope.errorMessage.set(Messages.errorHomeProductNotFound());
}
```

Unexpected errors do not need `try/catch`: actions are guarded. Each action is a Scope field, bound once in the presenter's constructor; the guard sends the unhandled failure to `RootPresenter` (via `app.alertUnexpectedError`) and, at the end, republishes the address:

```java
// CartScope.java
public class CartScope extends Scope {
    // ...
    public Action onBuy = Action.NOOP;
    public Action onOpenProducts = Action.NOOP;
}

public CartPresenter(StoreApplication app) {
    super(app);
    this.cart = app.getCart();
    this.scope.onBuy = action(1, this::buy);   // buy() only handles InvalidCartItemException and OfflineException
    this.scope.onOpenProducts = action(3, () -> new HomeKeys(this.app).flip());
}

// a row (segment) gets its own actions, reading the formData
row.onModifyQuantity = actionOf(row, 2, FormParam.asInteger("p.quantity"),
        quantity -> this.modifyQuantity(productId, quantity));
```

The view triggers the action through the scope it draws (`scope.onBuy.run()`), and the scope's remote skeleton (`scope.skeleton(CLASS_ID)`) maps the event code to it; a scope that reads form fields on sync does it with `scope.onSync(formData -> ...)` in the constructor (`LoginPresenter`).
