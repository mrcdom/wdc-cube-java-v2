# Guide: How to Create a New Module (Feature)

This document explains, step by step, how to add a new feature to the WDC Store system using the Cube MVP pattern. As an example, we will create a fictional **"Wishlist"** module.

## Overview

Creating a new module involves changes in **3 layers**:

| Layer | Maven module | What to create |
|--------|-------------|-------------|
| **Presentation** | `br.com.wdc.store.presentation` | Presenter, Scope, Calls, DTOs |
| **Skeleton** (remote contract) | `br.com.wdc.store.presentation` | `CLASS_ID` in the Scope + an event code on each action (`remote.host` registers nothing) |
| **React Client** (frontend) | `remote.shell.react` | React component + registration |

---

## Step 1 — Presentation: Create the Presenter and Scope

### 1.1 Create the package structure

```
presenter/restricted/wishlist/
├── WishlistPresenter.java
├── WishlistScope.java
├── WishlistKeys.java
├── calls/
│   └── WishlistQuery.java     (if you need to access data)
└── structs/
    └── WishlistItem.java         (DTOs, if any)
```

### 1.2 Create the Scope

The Scope defines what the view displays and what it triggers. It lives in its own file, next to the presenter, with the bridge protocol `CLASS_ID`, one `Prop` per observed field, and one action per view gesture. A scope that only exists inside it (a panel, a list row) is a public static inner class of it:

```java
package br.com.wdc.store.presentation.presenter.restricted.wishlist;

public class WishlistScope extends Scope {

    // Bridge protocol classId: the remote host draws this scope with the remote view of this id
    public static final String CLASS_ID = "d1e2f3a4b5c6";

    // Observed fields: set() with a different value requests the redraw on its own
    public final Prop<List<WishlistItem>> items = prop(List.of());
    public final Prop<Integer> errorCode = prop(0);
    public final Prop<Message> errorMessage = prop();   // br.com.wdc.store.i18n.Message: a catalog key and its arguments

    // Actions the view triggers — the presenter binds them in the constructor
    public ActionOf<Long> onRemoveItem = ActionOf.noop();
    public Action onOpenProducts = Action.NOOP;

}
```

There is no serialization to write: on the remote host the `ScopeSerializer` writes the scope via reflection — `"#"` (the view id) first, then the value of each `Prop` under the field name (structs with public fields become objects, lists become arrays, blank text is omitted). Actions are left out: the client triggers them by event code. A field that holds another scope is written as `"<field>ViewId"`, and a list of scopes as `"<field>ViewIds"`.

### 1.3 Create the Presenter

The presenter contains the presentation logic. Extend `AbstractCubePresenter<StoreApplication, WishlistScope>`, made with its scope:

```java
package br.com.wdc.store.presentation.presenter.restricted.wishlist;

import br.com.wdc.framework.cube.AbstractCubePresenter;
import br.com.wdc.framework.cube.CubeIntent;
import br.com.wdc.framework.cube.FormParam;
import br.com.wdc.framework.cube.ScopeSlot;
import br.com.wdc.store.presentation.StoreApplication;
import br.com.wdc.store.presentation.presenter.restricted.home.HomeKeys;

public class WishlistPresenter extends AbstractCubePresenter<StoreApplication, WishlistScope> {

    // Slot received from the parent presenter (HomePresenter → contentSlot)
    private ScopeSlot ownerSlot;

    public WishlistPresenter(StoreApplication app) {
        // Made with its scope — read by the view (local or remote); the coded actions go to its skeleton
        super(app, new WishlistScope());
        // The event code is the contract with the remote clients (Step 3.2)
        this.scope.onRemoveItem = actionOf(1, FormParam.asLong("p.itemId"), this::removeItem);
        this.scope.onOpenProducts = action(2, () -> new HomeKeys(this.app).flip());
    }

    // :: Cube API

    @Override
    public boolean applyParameters(CubeIntent intent, boolean initialization, boolean deepest) {
        // Read on every call: a reused presenter goes wherever the parent puts it on each navigation
        this.ownerSlot = new WishlistKeys(this.app, intent).parentSlot();
        if (initialization) {
            this.loadItems();
        }

        // The parent puts the scope in its Prop<Scope> content; the parent's view requests this scope's view
        this.ownerSlot.setScope(this.scope);
        return true;
    }

    // :: User Actions — bodies of the actions bound in the constructor

    private void removeItem(Long itemId) {
        // business logic...
        this.loadItems();
    }

    // :: Data load

    private void loadItems() {
        // The new list requests the redraw (the view will be marked dirty and sent to the frontend)
        this.scope.items.set(new WishlistQuery()
                .withUserId(this.app.getSubject().getId())
                .run());
    }
}
```

**Key points:**
- The presenter **does not create a view**: it hands the scope to its parent (`ownerSlot.setScope(this.scope)`), and each rendering technology chooses who draws it (its own view catalog); the presenter never releases a view either
- `applyParameters()` is called by the navigation system
- The presenter is made with its scope (`super(app, new WishlistScope())`), kept by the base in `scope`, typed and never null: `set` with a different value on a `Prop` marks the view as "dirty" to be sent to the frontend, without `this.update()`. That is only needed when you change something *inside* an already-assigned value (an item of a list)
- Actions are scope fields (`Action`, `ActionOf<T>`, `ActionOf2<T, U>`) bound in the constructor with `action(...)`/`actionOf(...)`/`actionOf2(...)`. The guard sends any unhandled failure to `app.alertUnexpectedError()` and, at the end, republishes the address — the body has no generic `try/catch`, it only handles the expected failures
- Validation errors use `errorCode` + `errorMessage` in the scope; the message comes from a generated factory (`this.scope.errorMessage.set(Messages.errorWishlistItemNotFound())`), never a text: each key goes in the catalog of **every** language ([`br.com.wdc.store.i18n`](../br.com.wdc.store.i18n/README.md)), and the views translate it

### 1.4 Create the calls (optional)

Each operation on the repositories is a class in `calls/`: the request accumulates in fluent `withXxx(...)` setters and `run()` answers it. The suffix is a verb, as in the HTTP methods: a read is `XxxQuery extends ResourceQuery<R>`; a write extends the verb that fits it — `ResourceCreate` (`create()`, a new record), `ResourceSave` (`save()`, the record whole), `ResourceUpdate` (`update()`, some fields) or `ResourceDelete` (`delete()`) — and the base class's `run()` opens the transaction of the module the call names in its constructor (`super(StoreTransactions.BEAN::get)`). The bases come from the framework (`br.com.wdc.framework.domain.resource`). The verbs and their guarantees are in the [presentation README](README.md#calls). The call reaches the repositories it uses through their `BEAN` (`WishlistRepository.BEAN.get()`).

```java
package br.com.wdc.store.presentation.presenter.restricted.wishlist.calls;

/** The wishlist items of a user. */
public class WishlistQuery extends ResourceQuery<List<WishlistItem>> {

    private Long userId;

    public WishlistQuery withUserId(Long userId) {
        this.userId = userId;
        return this;
    }

    @Override
    public List<WishlistItem> run() {
        return WishlistRepository.BEAN.get()
                .fetch(new WishlistCriteria()
                        .withUserId(userId))
                .stream().map(WishlistItem::create).toList();
    }
}
```

The response is an existing type; or a struct in `structs/`, when other calls or the scope also use it; or an inner class of the call, when it only carries the response back to the caller.

---

## Step 2 — Register the Navigation Route

### 2.1 Create `WishlistKeys`

Every place has a keys class, in its presenter's package, that **declares the place** and is the only one that knows the names it reads and writes in the intent. It extends the keys of the parent place — under `HomeKeys`, the wishlist requires authentication. The place name goes into the address (`#wishlist?...`) and must be unique in the tree; the prefix (two letters) must be unique in the application.

```java
public final class WishlistKeys extends HomeKeys {

    public static final String PREFIX = "wl";

    public static final CubePlace PLACE = HomeKeys.PLACE.child("wishlist", WishlistPresenter::new);

    private static final class P {
        /** The filtered category. */
        static final String CATEGORY = PREFIX + "-category";
    }

    public WishlistKeys(StoreApplication app) {
        this(app, null);
    }

    public WishlistKeys(StoreApplication app, CubeIntent intent) {
        super(app, intent, PLACE);
    }

    // Getter that never throws (the address comes from outside); setter that removes the name from the address at the default value
    public String category() { ... }
    public WishlistKeys withCategory(String category) { ... }
}
```

### 2.2 Register in `StoreApplication.PLACES`

```java
public static final List<CubePlace> PLACES = List.of(
        RootKeys.PLACE,
        // ...
        WishlistKeys.PLACE);
```

The list loads the keys classes — without it, an F5 on `#wishlist` would fall back to the root, because the place only enters the tree when `WishlistKeys` loads. `PlaceKeysTest` fails if any is left out.

The **hierarchical path** comes from the tree: `new WishlistKeys(app).flip()` instantiates the required presenters (Root → Restricted → Home → Wishlist) and calls `applyParameters` on each one.

---

## Step 3 — Skeleton: expose the presenter to the bridge (backend)

### 3.1 Choose the `CLASS_ID` (classId)

A 12-character hexadecimal identifier, unique among scopes (e.g. `"d1e2f3a4b5c6"`), declared in the scope itself as `public static final String CLASS_ID` (Step 1.2). It is the same one the remote shells use to find the view (`VIEW_ID` in TeaVM, `CID` in the remote SWT shell, `BaseViewClass.FC` in React).

### 3.2 Give each action an event code

The code goes in the action binding itself (Step 1.3), along with how to read the values from the `formData` the client sends: `actionOf(1, FormParam.asLong("p.itemId"), this::removeItem)`.

- `FormParam.asLong/asInteger/asString(name)` cover the common cases; `FormParam.of(name, conversion)` covers a value that arrives encoded (the login password arrives encrypted).
- The code is the contract with the remote clients: it must be the same in the shells. A duplicate code fails when the presenter is constructed; an unknown code coming from the client is an error.
- The local views (Vaadin, SWT, teavm.web) do not use the code: they call `scope.onRemoveItem.run(id)` directly.

### 3.3 The skeleton

The presenter does not declare a skeleton: it belongs to the scope. With `bind(...)`, the scope shares the presenter's event map, and `scope.skeleton(CLASS_ID)` dispatches each event to the action with its code — the remote view is the one that requests it.

If the client also syncs fields before the events, register the `syncScope` in the presenter's constructor with `onSync` (as the login does with the user name; `setSilently` because the client already shows what it sent):

```java
this.scope.onSync(formData -> {
    if (formData.containsKey("userName")) {
        scope.userName.setSilently(CoerceUtils.asString(formData.get("userName")));
    }
});
```

### 3.4 The remote host

Nothing to register: the remote host (`RemoteApplicationSupport.viewOf`) draws any scope with `RemoteViewImpl.forScope`, which reads its `CLASS_ID` via reflection.

`RemoteViewImpl` serializes the scope (the value of each `Prop`; actions are left out; a `Prop<Scope>` is written as `"<field>ViewId"`) and forwards events to the scope's skeleton. When it is written again, the views it no longer refers to are released and the client is told (`releasedViews`).

---

## Step 4 — React Client: Create the Component

### 4.1 Create the view file

Each view lives in the folder of its feature. Create `src/scripts/views/wishlist/WishlistView.tsx` (the components are the Spectrum Web Components re-exported by `@root/swc`):

```tsx
import React from "react"
import bridge, { type ViewProps } from "@root/bridge"
import { BaseViewClass } from "@root/utils/ViewUtils"
import { Button, ActionButton } from "@root/swc"
import * as NumberUtils from "@root/utils/NumberUtils"
import { type Message, t, tm } from "@root/utils/I18n" // over the generated messages.ts

// :: Actions (must match the event codes of the presenter's actions)

const ON_REMOVE_ITEM = 1
const ON_OPEN_PRODUCTS = 2

// :: View

// Mirrors the fields the ScopeSerializer writes from WishlistScope
export type WishlistScope = {
  items?: { id: number; name: string; price: number }[]
  errorMessage?: Message // {key, args}: tm(...) translates it in the browser's language
}

class WishlistViewClass extends BaseViewClass<ViewProps, WishlistScope> {
  override render({ className }: ViewProps) {
    const { scope } = this

    return (
      <div className={className}>
        <h2>{t("wishlist.title")}</h2>

        {scope.errorMessage && <span>{tm(scope.errorMessage)}</span>}

        {scope.items?.map((item) => (
          <div key={item.id}>
            <span>
              {item.name} — {NumberUtils.formatCurrency(item.price)}
            </span>
            <ActionButton quiet size="s" onClick={() => this.emitRemoveItem(item.id)}>
              {t("wishlist.remove")}
            </ActionButton>
          </div>
        ))}

        <Button variant="accent" onClick={this.emitOpenProducts}>
          {t("wishlist.back")}
        </Button>
      </div>
    )
  }

  // :: Emissors

  readonly emitRemoveItem = (itemId: number) => {
    const { vsid } = this
    bridge.setFormField(vsid, "p.itemId", itemId) // read by FormParam.asLong("p.itemId")
    bridge.submit(vsid, ON_REMOVE_ITEM)
  }

  readonly emitOpenProducts = () => {
    bridge.submit(this.vsid, ON_OPEN_PRODUCTS)
  }
}

// The view id MUST be identical to WishlistScope.CLASS_ID
export default BaseViewClass.FC(WishlistViewClass, "d1e2f3a4b5c6")
```

**Important rules:**
- The **event codes** (1, 2, ...) must match the codes the presenter bound the actions with (`actionOf(1, ...)`, `action(2, ...)`)
- The **view id** in `BaseViewClass.FC()` must be identical to the scope's `CLASS_ID` in Java
- The **scope type** must mirror the fields the `ScopeSerializer` writes from the scope (Step 1.2)
- Send form data with `bridge.setFormField()` before `bridge.submit()`; the field name is the one the `FormParam` reads (`"p.itemId"`)
- Texts come from the catalog (`t(key)`, `tm(message)`), with each key in every language of [`br.com.wdc.store.i18n`](../br.com.wdc.store.i18n/README.md), and colors from the design tokens of [`br.com.wdc.store.design`](../br.com.wdc.store.design/README.md) (the generated `_tokens.scss`), never literals

### 4.2 Register the view

In the file `src/scripts/index.tsx`, import it and add it to the `bridge.registerComponents(...)` call:

```tsx
import WishlistView from "./views/wishlist/WishlistView"

bridge.registerComponents(
  BrowserView,
  SlotView,
  RootView,
  LoginView,
  RestrictedView,
  CartView,
  CartItemView,
  ReceiptView,
  ProductView,
  ProductsPanel,
  PurchasesPanel,
  WishlistView, // NEW
)
```

---

## Step 5 — Invoke Navigation

You can navigate to the new module from any presenter:

```java
// In HomePresenter: a field in the scope and the binding in the constructor
public Action onOpenWishlist = Action.NOOP;              // HomeScope
this.scope.onOpenWishlist = action(() -> new WishlistKeys(this.app).flip());
```

And in the frontend, add a button or link that emits the corresponding event.

---

## Summary — Checklist

- [ ] **Presentation**
  - [ ] Create `WishlistScope extends Scope` (`Prop` fields, created with `prop(...)`)
  - [ ] Create `WishlistPresenter extends AbstractCubePresenter<StoreApplication, WishlistScope>`
  - [ ] Create the calls in `calls/` (`XxxQuery extends ResourceQuery<R>`, or the write verb: `XxxCreate`/`XxxSave`/`XxxUpdate`/`XxxDelete`) if you need data
  - [ ] Create DTOs in `structs/` with `projection()` + `create()`
  - [ ] Create `WishlistKeys extends HomeKeys` (unique prefix, `PLACE = HomeKeys.PLACE.child(...)`)
  - [ ] Register `WishlistKeys.PLACE` in `StoreApplication.PLACES`

- [ ] **Skeleton**
  - [ ] Declare a unique `public static final String CLASS_ID` (12 hex chars) in `WishlistScope`
  - [ ] Give each action an event code (`action(1, ...)`, `actionOf(2, FormParam..., ...)`)
  - [ ] `scope.onSync(...)` in the constructor, if the client syncs fields
  - [ ] In each local host, add the view to the host's view catalog (in `StoreVaadinApplication.VIEWS`: `WishlistScope.class, (app, s) -> new WishlistViewVaadin(app, (WishlistScope) s)`); the remote host registers nothing

- [ ] **React Client**
  - [ ] Create `views/wishlist/WishlistView.tsx` with `BaseViewClass.FC(Class, CLASS_ID)`
  - [ ] Define event codes (must match the codes of the presenter's actions)
  - [ ] Define the scope type (must match the Java scope's fields; `errorMessage?: Message`)
  - [ ] Add the view's texts (`wishlist.*`, the `error.wishlist.*` of the presenter) to the catalog of every language and run `GenerateMessages`; colors from the design tokens
  - [ ] Register in `index.tsx` via `bridge.registerComponents()`

---

## Variant: Segment (Panel)

If the new module is a **panel embedded** in another view (like the products panel inside Home), it **does not get a presenter** or a file: it is a smaller scope, a public static inner class of the scope of whoever shows it. The owning presenter binds its actions and puts it in the scope; the host chooses the view:

```java
public class HomeScope extends Scope {

    public static class WishlistPanelScope extends Scope {
        public static final String CLASS_ID = "e1f2a3b4c5d6";   // the segment's remote view

        public final Prop<List<WishlistItem>> items = prop(List.of());
        public ActionOf<Long> onRemoveItem = ActionOf.noop();
    }

    public final Prop<WishlistPanelScope> wishlistPanel = prop();
}

// In HomePresenter: in the constructor, the actions (with event code, on the segment's skeleton)
wishlistPanel.onRemoveItem = actionOf(wishlistPanel, 1, FormParam.asLong("p.itemId"), this::removeItem);

// On initialization: just put it in the Home scope
this.scope.wishlistPanel.set(this.wishlistPanel);

// In each local host: the host's own view catalog (here, StoreVaadinApplication.VIEWS)
HomeScope.WishlistPanelScope.class,
        (app, s) -> new WishlistPanelViewVaadin(app, (HomeScope.WishlistPanelScope) s)
```

The segment:
- Has **no** presenter, keys class, or place
- Its view is created when the parent's view requests it while drawing (`this.viewOf(scope.wishlistPanel.get())`); from then on, a change in the segment redraws only that view (until then, it redraws the owner). The presenter never releases it: when the parent's view draws without it (the segment left the `Prop`, or the parent itself was let go), the rendering technology releases it
- On the remote host `RemoteViewImpl.forScope` reads the `CLASS_ID`: nothing to register; the parent references it as `"wishlistPanelViewId"`
