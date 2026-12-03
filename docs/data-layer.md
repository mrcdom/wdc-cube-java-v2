# Data Layer — Domain, Persistence and REST API

[Context](#context)  
[The Problem This Architecture Solves](#the-problem-this-architecture-solves)  
[Module Overview](#module-overview)  
[The Domain Module — The Contract](#the-domain-module--the-contract)  
[Repositories as Injectable Interfaces](#repositories-as-injectable-interfaces)  
[Criteria — Queries without SQL Strings](#criteria--queries-without-sql-strings)  
[Selective Projection — Load Only What You Need](#selective-projection--load-only-what-you-need)  
[The Persistence Module — The Implementation](#the-persistence-module--the-implementation)  
[JsonQuery — Declarative Bean↔Table Mapping](#jsonquery--declarative-beantable-mapping)  
[Lazy Relations — Subqueries without N+1](#lazy-relations--subqueries-without-n1)  
[RBAC Security — Roles, and a Data Policy per Entity](#rbac-security--roles-and-a-data-policy-per-entity)  
[The persistence.rest Module — The HTTP Surface](#the-persistencerest-module--the-http-surface)  
[The persistence.client Module — The HTTP Mirror](#the-persistenceclient-module--the-http-mirror)  
[Full Symmetry — the Same Code, Two Worlds](#full-symmetry--the-same-code-two-worlds)  
[Resource Calls — Actions on a Resource as Objects](#resource-calls--actions-on-a-resource-as-objects)  
[Complete Flow — From the View to the Database](#complete-flow--from-the-view-to-the-database)  
[Transactions — Atomicity and Dual JTA/JDBC Mode](#transactions--atomicity-and-dual-jtajdbc-mode)  
[Client-Driven Remote Transactions](#client-driven-remote-transactions-over-rest)  
[Conclusions](#conclusions)  

---

## Context

Every system that deals with data faces the same dilemma: where does the SQL go? How do you isolate the domain from the database technology? What do you do when part of the views runs on the server and another part runs on the client (browser, mobile)?

This document describes how the WDC Store project solves these problems through a four-module architecture with a sharp separation of responsibilities — and how that separation lets **the same domain code run both with direct database access and over HTTP**, without any modification.

---

## The Problem This Architecture Solves

Imagine you have five frontend implementations for the same system. Some run on the server (Vaadin, SWT, remote mode) and access the database directly. Others run on the client (TeaVM compiled to JavaScript) and must access the data over HTTP.

The natural question is: how does the business code — Presenters, services, rules — stay **identical** in both cases?

The answer lies in the contract: repository interfaces that the domain defines, and that can be implemented in two ways — one that talks to the database through jOOQ, another that talks to the server over HTTP. Whoever uses the repository does not know which implementation is underneath.

```mermaid
graph TD
    subgraph Consumers["Consumers (identical)"]
        P["Presenters → resource calls<br/>(ProductQuery, PurchaseCreate, ...)"]
    end

    subgraph Contract["Contract (domain)"]
        R["ProductRepository.BEAN"]
    end

    subgraph Impl["Implementations"]
        DB["ProductRepositoryImpl<br/>(jOOQ + H2)"]
        HTTP["HttpProductRepository<br/>(HttpTransport + codecs)"]
    end

    P --> R
    R -->|"server mode"| DB
    R -->|"client mode"| HTTP
```

---

## Module Overview

```mermaid
graph LR
    domain["store.domain<br/><small>Contracts, models, criteria, RBAC</small>"]
    persistence["store.persistence<br/><small>jOOQ + H2 + JsonQuery</small>"]
    rest["store.persistence.rest<br/><small>HTTP endpoints (Javalin)</small>"]
    client["store.persistence.client<br/><small>REST client (HttpTransport)</small>"]

    domain --> persistence
    domain --> client
    domain --> rest
```

| Module | External dependencies | Responsibility |
|--------|-----------------------|-----------------|
| `domain` | framework.commons, framework.domain, Commons IO | Models, interfaces, criteria, RBAC |
| `persistence` | jOOQ, H2, Gson, framework.jooq | SQL implementation of the repositories |
| `persistence.rest` | Javalin, swagger-core, framework.persistence | Exposes repositories as an HTTP API |
| `persistence.client` | OkHttp (JVM transport only) | Consumes the HTTP API as repositories |

---

## The Domain Module — The Contract

The `domain` module is **purely conceptual**. It knows nothing about databases, HTTP, or any persistence framework. It only defines what exists in the system.

### Criterion: one field, several requests

Each filterable field of an `XxxCriteria` is a `Criterion`, and the field's type decides what can be requested of it:

| Class | Adds | For |
|---|---|---|
| `Criterion` | `eq` `ne` `in` `isNull` `isNotNull` | what is compared only by identity — enum, boolean, foreign key |
| `ComparableCriterion` | `gt` `ge` `lt` `le` `between` | number, date, timestamp |
| `TextCriterion` | `like` `ilike` `containing` `startingWith` | text |

```java
var criteria = new ProductCriteria();
criteria.productId().in(1L, 2L, 3L);

new UserCriteria().userName().startingWith("adm");
```

This rules out, at compile time, a `between` on a field with no useful ordering: whoever declares the field knows the column type and picks the class.

**`containing` and `startingWith` take the text literally**: a `%` or `_` in it is searched for, not taken as a wildcard (`TextCriterion.escape`; the translation declares the escape, `ESCAPE '\'`). `like` and `ilike` take a pattern, wildcards included; one that ends in an escape left alone, which escapes nothing, is refused (400) — PostgreSQL would fail on it and H2 match nothing.

**Successive requests accumulate, and by default they hold together (`AND`).** That is what makes `ge(start)` followed by `le(end)` — as they come from two screen fields — mean a range, and `ne(1)` with `ne(2)` exclude both. Were `OR` the default, these cases would return almost the whole table with nothing pointing to the error. An alternative is requested with `or()`, and the disjunction applies **within** the field; across fields it is always `AND`:

```java
criteria.userName().or().eq("admin");
criteria.userName().eq("jdoe");       // (userName = 'admin' OR userName = 'jdoe')
```

On the server, a disjunction **across** fields goes in **alternative groups**: each group is a criteria of the same entity, its fields in `AND`, and the criteria requires its own fields and at least one group. A group may have groups of its own; a group with no field matches every row.

```java
new UserCriteria()
        .withAnyOf(
                new UserCriteria()
                        .withUserName("admin"),
                new UserCriteria().name().containing("Roe"));   // userName = 'admin' OR name LIKE '%Roe%'
```

Each entity's `ApplyConditions` translates the groups with the same `apply`, through `CriterionTranslator.anyOf`. The data access policy relies on them to restrict rows. **They do not travel**: the codecs refuse them on both sides of the wire, so a client cannot send any tree of `OR`s over any columns. A client's search of one term in several columns is a criteria field of its own, which the repository translates with `CriterionTranslator.translateAny(columns, criterion)` — a provisioned disjunction, like the orderings ([docs/security-architecture.md](security-architecture.md#alternative-groups-in-the-criteria-server-side-only)).

**A null value adds no request**, instead of erasing the previous ones — this preserves the habit of building a filter from a screen, where empty means "do not filter by this". To erase, `clear()`; to compare against null, `isNull()`. The `withXxx(value)` shortcuts exist too, and are `xxx().eq(value)`.

**An empty set in `in` matches no row**: a search finds nothing, a count is 0 and a delete deletes nothing. A list of ids that came out empty (no item selected, nothing left to process) is a filter by none, never a filter by all; only `null` leaves the field out. Read the other way round, `delete(criteria.productId().in(selected))` with nothing selected would wipe the table.

The translation to jOOQ is written **once**, in `CriterionTranslator`. What remains for each entity is to say which column corresponds to each field and, when the domain type differs from the column type, how to convert the value:

```java
return CriterionTranslator.and(Arrays.asList(
        CriterionTranslator.translate(enProduct.ID, criteria.productId()),
        CriterionTranslator.translate(enProduct.NAME, criteria.name()),
        // The column is NUMERIC and the domain speaks Double: the conversion belongs to the field,
        // and applies equally to eq, between and in.
        CriterionTranslator.translate(enProduct.PRICE, criteria.price(), BigDecimal::valueOf)));
```

A field that is not a column of the table — `PurchaseCriteria.productId`, which lives in the items — comes out as `EXISTS`, but the inner condition also comes from the translator, so `in`, `between` and the disjunction work there the same way.

> **Careful when migrating:** `criteria.productId()` is never `null` — the field always exists, whether set or not. Testing `criteria.productId() == null` compiles and is always false. What decides is `hasProductId()`. That is how two `delete` guards — the ones that prevent wiping the whole table — silently stopped working during the migration, without the compiler saying a thing.

**On the wire**, the field becomes an object carrying the requests, not a bare value:

```json
"price": { "or": true, "p": [ { "o": "GE", "v": [10.0] }, { "o": "IS_NULL" } ] }
```

A bare value would not be enough: a field carries several requests, each with its own operator and arity, and the disjunction belongs to the field. Reducing that to `"price": 10.0` would discard everything but equality, and silently. A bare value is still accepted on read, as equality.

**What arrives is checked, never dropped** (`Criterion.restore`, `CriterionCodec.read`): an operator with the wrong number of values, a `null` where null never compares (`GT`, `LIKE`, `BETWEEN`…), a pattern search on a field that is not text, a value that does not read as the field's type (`""` for a number) — each is a 400. Only the JSON `null` is a null operand, and `EQ`/`NE` with it are `IS NULL`/`IS NOT NULL`; an `IN` holding it matches its other values or nothing (`IN (...) OR IS NULL`). Dropped, such a request would leave the field set with no condition behind it, and a `delete` guarded by "the key is set" would go out without a `WHERE`. The translator refuses it too, for a criterion built on the server.

### The OpenAPI specification is derived from the domain

The document served at `GET /openapi.json` does not describe the criteria by hand: it **derives** them. For each
entity there is a schema — `ProductCriteria`, `UserCriteria`, … — whose fields come from `Criteria.criterions()` and whose
`orderBy` carries the `enum` of that entity's `OrderBy`. The family of each field (identity, comparable, text) is read
from the class of the `Criterion` itself.

This exists for a concrete reason: the specification has fallen behind once already. While the lists were written by
hand, the criterion format changed and the document kept describing the old one, without anything breaking — code that only
describes does not fail when what it describes changes. By deriving, adding a field to the criterion makes it show up in the
documentation in the same build.

`OpenApiSpecTest` closes the rest: it checks that the documented fields and orderings are exactly those of the domain, and
that the document matches the API's contract committed in `docs/openapi.json` (`GenerateOpenApi`). The first check catches
the specification falling behind the domain; the second catches a change that removes a field from both at once, which
still agrees with itself: it shows as a diff of the contract, accepted by generating the file again.

### Ordering: provisioned concepts, not fields

The `OrderBy` of each `XxxCriteria` is **not** a list of sortable fields with a direction. Each constant is a **whole ordering** — a concept — whose name states the effect obtained, and the translation decides which columns achieve it:

```java
public enum OrderBy {
    OLDEST_FIRST,          // insertion order
    NEWEST_FIRST,
    NAME_A_TO_Z,           // ORDER BY NAME asc, ID asc
    CHEAPEST_FIRST,        // ORDER BY PRICE asc, ID asc
    MOST_EXPENSIVE_FIRST,
}
```

Each entry names the **perceived effect**, not the column and direction: the caller does not pick a field and a direction, it picks an ordering that the application provisioned.

**The list is short on purpose.** A new ordering comes in by decision, and it comes in together with the index that supports it — that keeps explicit what the database must withstand. Offering free ordering by any field would look generous and would produce a full scan on the first large query. The indexes live in `DBCreate`, next to the table, with a comment stating which ordering each one serves.

Two practical consequences of the design:

- **The choice of columns lives in the repository**, not in the criterion. `MOST_RECENT_PURCHASE_FIRST` orders by `BUYDATE desc, ID desc`; the caller does not need to know that.
- **Every ordering by a non-unique field breaks ties by the key.** Without that, two runs of the same query may return the rows in different orders — and, with slicing, bring different sets.

### Transport of the projected collection

Everything described so far — expressive criterion, ordering and slicing of the child collection — works the same with direct access and over REST, because the whole projection travels. The subtle point is the **projected collection**: a `ProjectionList` is not a list of results, it is *one* item shape plus the criterion that filters it and the slice to apply. On the wire, it becomes an envelope, distinct from the result array by its very format:

```json
// projection (client → server)
"items": {
  "shape":  { "id": 1, "amount": 1, "product": { "id": 1 } },
  "where":  { "productId": { "p": [ { "o": "EQ", "v": [7] } ] }, "orderBy": "MOST_EXPENSIVE_FIRST" },
  "limit":  5,
  "offset": 1
}

// result (server → client) — the usual array
"items": [ { "id": 10, ... }, { "id": 11, ... } ]
```

The reader decides by the token: an object is a projection, an array is a result — the same `items` field serves both directions, and the result format is unchanged. The `where` reuses the item's codec (`CriterionCodec`), so `in`, `between` and the disjunction work in the sub-criterion as they do at the top level. `ProjectionCollectionCodec` handles the envelope; the child entity's codec handles the criterion contents — the two collaborate.

The envelope is what makes "the items of product X, ordered, first 5" reach the server as such — without it, `writeEntity` would carry only the shape of the items, and REST would return all of them, unfiltered and unordered. The collection tests live in the `Abstract*RepositoryTest` classes and run in both modes, so parity is verified, not assumed.

### Ordered and sliced child collection

**With no order asked for, rows come by key** — at the top of a query and inside a collection: a slice of rows in no order is no page, and PostgreSQL changes the order of rows it does not sort when one is updated.

A 1:N collection declared with `addBeanListField` can be ordered and sliced by the projection itself. The order comes from the `OrderBy` of the criterion the collection carries; the slice, from `withLimit`/`withOffset`:

```java
var items = pv.singletonList(itemPrj, new PurchaseItemCriteria()
                .withOrderBy(PurchaseItemCriteria.OrderBy.MOST_EXPENSIVE_FIRST))
        .withOffset(1)
        .withLimit(2);

var prj = new Purchase()
        .withId(pv.i64)
        .withItems(items);
```

For the repository to know how to translate the `OrderBy`, it registers the translation once:

```java
.setOrdering(PurchaseItemRepositoryImpl::orderingOf)
```

**The shape of the SQL is the best each database takes.** The programmer does not write this query: the builder makes it, so it is the builder's to make it the fastest the dialect allows, even when that means a different shape for each (`JsonDialect.supportsCorrelatedDerivedTable`).

The collection comes out of a subquery correlated with the parent row (`child.fk = parent.id`). The obvious path is to cut it in a derived table, where a plain `ORDER BY ... LIMIT` fits. **PostgreSQL** takes it — a derived table there may refer to the outer row — and the rows are read once:

```sql
(select string_agg(<projection>, ',' ORDER BY "pi4"."price" desc, "pi4"."id" asc)
   from (select "pi3".* from "en_purchaseitem" as "pi3"   -- the slice: filtered, ordered and cut
          where "pi3"."purchaseid" = "p1"."id"            -- correlation with the parent
          order by "pi3"."price" desc, "pi3"."id" asc
          offset ? rows fetch next ? rows only) as "pi4")
```

**H2** does not: a derived table there cannot see the outer scope (*column parent.id not found*), and it has no `LATERAL`. What it takes, and what the framework emits for it:

```sql
(select LISTAGG(<projection>, ',') WITHIN GROUP (ORDER BY "pi2"."ID" desc)
   from "EN_PURCHASEITEM" "pi2"
  where "pi2"."PURCHASEID" = "p1"."ID"                    -- correlation with the parent
    and "pi2"."ID" in (select "pi3"."ID"                  -- slice: correlated subquery,
          from "EN_PURCHASEITEM" "pi3"                    -- which can see the parent
         where "pi3"."PURCHASEID" = "p1"."ID"
         order by "pi3"."ID" desc
         offset ? rows fetch next ? rows only))
```

That is: the **order goes inside the aggregation** on both (`LISTAGG ... WITHIN GROUP` in H2, `string_agg(... ORDER BY ...)` in PostgreSQL) — only there is it the order of the array. On H2 the **slice comes out as an `IN` over the primary key** — the PK comes from the table generated by jOOQ, with no declaration — which repeats the collection's filter, so the cut falls on the already-filtered set; it reads the rows to choose the keys and then each kept row again by its key, which the derived table avoids (about a fifth faster on PostgreSQL 18, measured over 400,000 child rows).

**Each foreign key has its index** (`DBCreate.indexForeignKeys`): it is what a row's related rows are read by. H2 makes one for each foreign key on its own; PostgreSQL does not, and without it each parent read with its collection scans the whole child table — some 300 to 500 times slower in the same measurement.

Without ordering or slicing, the query is the plain one — same SQL, same plan.

A dialect that cannot order inside the aggregate **refuses** the request with an exception, instead of returning the collection out of order: a wrongly ordered result passes as correct, and the error would only show up far away. H2 and PostgreSQL — the two the application uses — honor the order.

### An association projected only by its key generates no subselect

A 1:1 relation declared with `addBeanField` normally becomes a correlated subselect. But the most common projection brings the association **only to load the id** — and that id is already in the row, in the foreign key column. Fetching it from the other side is a query to find out what is already known.

By declaring the key in the relation, the framework builds the object from the row itself:

```java
.addBeanField("product", pi -> pi.product(), (pi, v) -> pi.withProduct(v), ProductRepositoryImpl.QUERY,
        cq -> cq.dsl().where().and(cq.getChildTable().ID.eq(cq.getSuperTable().PRODUCTID)),
        key -> key.addI64("id", t -> t.PRODUCTID))
```

The names declared in `key` are those of the **child's JSON** (`"id"`), and the columns are those of **this** table (`PRODUCTID`) — that is how the reader on the other side recognizes the object.

The shortcut is conditional: `JsonQuery.projectsBeyond(...)` asks whether the association's projection requests anything beyond the key. If it does, the query takes the subselect path. With `PurchaseItem.newProjection()`, which projects `purchase` and `product` with id only, the two per-row subselects disappear:

```sql
-- without the key declaration: two correlated subselects per row
KEY 'product' VALUE (select ... from "EN_PRODUCT" "p2" where "p2"."ID" = "pi1"."PRODUCTID")

-- with it: the key comes from the row itself
KEY 'product' VALUE JSON_OBJECT(KEY 'id' VALUE "pi1"."PRODUCTID")
```

### Organization: one package per entity

Packages follow the **entities**, not the class types. Each entity gathers in a single package everything that concerns it — model, query criterion, serialization codec and repository contract:

```
domain/
  product/      Product, ProductCriteria, ProductCodec, ProductRepository
  user/         User, UserCriteria, UserCodec, UserRepository
  purchase/     Purchase, PurchaseCriteria, PurchaseCodec, PurchaseRepository
  purchaseitem/ PurchaseItem, PurchaseItemCriteria, PurchaseItemCodec, PurchaseItemRepository

  exception/    InvalidCartItemException
  security/     Role
  StoreConfig, StoreTransactions
```

This way, touching an entity means touching a single folder, and a new entity is born as a complete package — instead of four files scattered across four technical packages.

### Models

Simple POJOs with encapsulated state and a **fluent API** — the same surface as the `XxxCriteria`: an accessor `field()` and a setter `withField(...)` that returns `this`. No persistence annotations, no mandatory inheritance (only `KeyedEntity`, which exposes the identity key to the serialization cycle detector):

```java
public class Product implements KeyedEntity {

    private Long id;

    public Long id() {
        return id;
    }

    public Product withId(Long id) {
        this.id = id;
        return this;
    }

    // ... name, price, description, image follow the same pair

    @Override
    public Long key() {
        return id;
    }
}
```

This keeps construction readable in a single expression, including relations:

```java
var prj = new PurchaseItem()
        .withId(pv.i64)
        .withAmount(pv.i32)
        .withPurchase(new Purchase()
                .withId(pv.i64));
```

No `@Entity`, `@Column`, `@JsonProperty`. The model is pure Java. The one that knows how to map it to the database is the `persistence` module. The one that knows how to serialize it to JSON is the `persistence.rest` module.

### Repositories as Injectable Interfaces

Each entity has a repository interface that defines the available operations:

```java
public interface ProductRepository extends Repository<Product, ProductCriteria, Long> {
    AtomicReference<ProductRepository> BEAN = new AtomicReference<>();

    // Inherited from Repository<E, C, K>: insert, update, insertOrUpdate(newBean, oldBean),
    // delete, count, fetch(criteria, offset, limit), fetchPage, ...

    // Lookup by key: a ProductCriteria with equality on the primary key.
    @Override
    default Product fetchById(Long productId, Product projection) {
        if (productId == null) {
            return null;
        }

        var found = fetch(new ProductCriteria()
                .withProductId(productId)
                .withProjection(projection != null ? projection : newProjection()), 0, 1);

        return found.isEmpty() ? null : found.get(0);
    }

    byte[] fetchImage(Long productId);

    boolean updateImage(Long productId, byte[] image);
}
```

The `default` lives in the entity's interface because that is what knows which criterion field is the
key; the generic `Repository` only knows the type `C`. With that, looking up by key is the
same query as the others, with the same handling of projection, security and transaction.

`Repository` extends **`ReadOnlyRepository<E, C, K>`**, which holds only the reads: `count`, `fetch`, `fetchPage`, `fetchById` and `newProjection`. An entity the application only reads (a report, a database view, a dashboard) extends the read-only contract and has no writes to refuse; the HTTP side mirrors the two levels with `HttpReadOnlyRepository` and `HttpRepository`. The four entities of the WDC Store are written, so they all extend `Repository`.

The static `BEAN` field is the injection point — a lightweight Service Locator based on `AtomicReference`. The concrete implementation is registered during application bootstrap:

```java
// Server mode (direct database access):
ProductRepository.BEAN.set(new ProductRepositoryImpl());

// Client mode (access over HTTP):
ProductRepository.BEAN.set(new HttpProductRepository(transport, new ProductCodec()));
```

All code that consumes products simply does:

```java
var products = ProductRepository.BEAN.get().fetch(criteria);
```

And it does not know — nor needs to know — how those products arrived.

---

## Criteria — Queries without SQL Strings

Instead of receiving filters as loose parameters or SQL strings, each repository works with a typed criterion object. The criterion is a class with a fluent API:

```java
var criteria = new ProductCriteria()
        .withName("Coffee")
        .withOrderBy(ProductCriteria.OrderBy.NAME_A_TO_Z);

var firstPage = ProductRepository.BEAN.get().fetch(criteria, 0, 20);   // offset and limit are fetch arguments
```

**Why is this good?**

1. **Type-safe** — there is no `fetch("name like ?", "%java%")`. If the field does not exist, it does not compile.
2. **Serializable** — the same `ProductCriteria` object travels as JSON between `persistence.client` and `persistence.rest`. The endpoint receives the criterion, deserializes it, and executes. There is no manual parameter mapping.
3. **Composable** — the `persistence` layer implements `ApplyConditions`, which translates the criterion into a jOOQ `Condition`. This lets one repository's filter be reused inside another's subqueries.

---

## Selective Projection — Load Only What You Need

An uncommon and very powerful feature: the caller controls which fields are loaded. The projection is an object of the same type as the model, where non-null fields mean "I want this field":

```java
// I only need id and name — no price, description or image
var projection = new Product()
        .withId(0L)
        .withName("");

var product = ProductRepository.BEAN.get().fetchById(42L, projection);
// Generated SQL: SELECT JSON_OBJECT('id', p.ID, 'name', p.NAME) FROM EN_PRODUCT p WHERE p.ID = 42
```

Without the projection, jOOQ would generate `SELECT JSON_OBJECT('id',...,'name',...,'price',...,'description',...,'image',...)` — including the `image` field, which may be a heavy blob. The projection makes this surgical.

The same mechanism works when serializing the criterion for HTTP: the `"projection"` field goes in the POST body, and the server applies the same filter before running the query.

---

## The Persistence Module — The Implementation

The `persistence` module implements the repositories using **jOOQ** as a type-safe query builder, **H2** as the embedded database and the **JsonQueryBuilder** framework (module `framework.jooq`) for declarative bean↔table mapping.

### The data guard

Every statement of the store's `DSLContext` goes through `DataGuardListener` (`framework.jooq`), whoever runs it — a presenter on the server or the REST API:

- a value no column can hold is refused before the statement runs (`InvalidRequestException`): text with half of a surrogate pair — H2 stores it and then fails to read the row back, so every listing of the table would fail with it — and a NaN or infinite number;
- a change the data refuses (SQLState class 23: a reference to a row that does not exist, a required field without a value, a value already taken) becomes a `ConstraintViolationException`, a 400: the request is wrong, not the server.

The JSON reader and writer refuse the same text at the edges (`JsonSyntaxException`, a 400), so a client is told before anything is sent.

Every write belongs in a transaction (see [Transactions](#transactions--atomicity-and-dual-jtajdbc-mode)), and not only for atomicity: H2 renders a `RETURNING` as `SELECT ... FROM FINAL TABLE (INSERT ...)`, which, failing a foreign key in autocommit, throws and still keeps the row. In a transaction the failure rolls it back.

### JsonQuery — Declarative Bean↔Table Mapping

Instead of an annotation-based ORM, the mapping is defined in code, in a static, immutable object called `QUERY`. Each repository defines its own:

```java
public static final JsonQuery<Product, EnProduct> QUERY = new JsonQueryBuilder<Product, EnProduct>()
        .setAlias("p")
        .setBeanFactory(Product::new)
        .setTableFactory(EN_PRODUCT::as)
        .addI64("id",          p -> p.id(),          (p, v) -> p.withId(v),          t -> t.ID)
        .addStr("name",        p -> p.name(),        (p, v) -> p.withName(v),        t -> t.NAME)
        .addF64("price",       p -> p.price(),       (p, v) -> p.withPrice(v),       t -> t.PRICE)
        .addStr("description", p -> p.description(), (p, v) -> p.withDescription(v), t -> t.DESCRIPTION)
        .addBin("image",       p -> p.image(),       (p, v) -> p.withImage(v),       t -> t.IMAGE)
        .build();
```

Each line describes a field with lambda functions:
- `getter` — how to read the field from the bean (for projection)
- `setter` — how to write the field into the bean (after deserialization)
- `column` — which jOOQ table column corresponds to it

`JsonQueryBuilder` uses these descriptors to:
1. Generate `SELECT JSON_OBJECT(...)` including only the fields with a non-null getter in the projection
2. Deserialize the JSON returned by the database straight into the bean, without reflection
3. Reuse the same mapping in lazy relation subqueries

**The query the database receives for a `fetch` without partial projection:**

```sql
SELECT JSON_OBJECT(
    'id',          p.ID,
    'name',        p.NAME,
    'price',       p.PRICE,
    'description', p.DESCRIPTION
) FROM EN_PRODUCT p
WHERE p.ID = 42
```

> The `image` field is omitted because it is `byte[]` — heavy binary served by a dedicated endpoint.

---

### Lazy Relations — Subqueries without N+1

The classic ORM problem is N+1: loading a list of purchases and, for each purchase, firing a separate query to fetch its items. `JsonQueryBuilder` solves this with **declarative correlated subqueries**:

```java
public static final JsonQuery<Purchase, EnPurchase> QUERY = new JsonQueryBuilder<Purchase, EnPurchase>()
        // ... direct fields ...
        .lazy(qb -> {
            // 1:1 relation — Purchase → User
            qb.addBeanField("user", p -> p.user(), (p, v) -> p.withUser(v),
                    UserRepositoryImpl.QUERY, cq -> {
                        var enPurchase = cq.getSuperTable();
                        var enUser = cq.getChildTable();
                        cq.dsl().where()
                            .and(enUser.ID.eq(enPurchase.USERID));
                    });

            // 1:N relation — Purchase → Items
            qb.addBeanListField("items", p -> p.items(), (p, v) -> p.withItems(v),
                    PurchaseItemRepositoryImpl.QUERY, cq -> {
                        var enPurchase = cq.getSuperTable();
                        var enPurchaseItem = cq.getChildTable();
                        cq.dsl().where()
                            .and(enPurchaseItem.PURCHASEID.eq(enPurchase.ID));
                    });
        })
        .build();
```

`lazy(...)` declares that these fields are loaded only when the projection includes them. When included, the framework generates a single query with correlated subselects:

```sql
SELECT JSON_OBJECT(
    'id',    pu.ID,
    'user',  (SELECT JSON_OBJECT('id', u.ID, 'name', u.NAME)
              FROM EN_USER u WHERE u.ID = pu.USERID),
    'items', (SELECT JSON_ARRAYAGG(JSON_OBJECT('id', pi.ID, 'amount', pi.AMOUNT, ...))
              FROM EN_PURCHASEITEM pi WHERE pi.PURCHASEID = pu.ID)
) FROM EN_PURCHASE pu WHERE ...
```

**One query. Zero N+1. Regardless of how many purchases are returned.**

---

## RBAC Security — Roles, and a Data Policy per Entity

The security contracts are defined in the `domain` module — not in the persistence layer, not in HTTP: who the requester is (`SecurityContext`), how they authenticate (`AuthenticationService`), and which roles exist (`Role`). What each role may do with the data is declared once per entity, by a **data access policy** applied at the REST boundary.

```mermaid
graph TD
    subgraph Domain["domain — Contracts"]
        Role["Role<br/><small>ADMIN, CUSTOMER, MANAGER</small>"]
        SecCtx["SecurityContext<br/><small>userId, userName, roles, privateKey</small>"]
        SecHolder["SecurityContext.CURRENT<br/><small>ThreadLocal</small>"]
        AuthSvc["AuthenticationService.BEAN"]
    end

    subgraph Persistence["persistence — Implementations"]
        AuthImpl["AuthenticationServiceImpl<br/><small>SCRAM-SHA-256 + JWT</small>"]
        AccessCtx["AccessContext<br/><small>Concrete SecurityContext with an ephemeral RSA pair</small>"]
    end

    subgraph REST["persistence.rest — HTTP Surface"]
        Filter["SecurityFilter<br/><small>Bearer JWT → SecurityContext.CURRENT</small>"]
        Policies["XxxDataPolicy<br/><small>rows, fields and writes per role</small>"]
    end

    AuthSvc -->|"implemented by"| AuthImpl
    AuthImpl -->|"produces"| AccessCtx
    Filter -->|"populates"| SecHolder
    SecHolder -->|"propagates to"| Persistence
    SecHolder -->|"roles"| Policies
```

The sign-in is **SCRAM-SHA-256**: the password never travels, and the database stores only verifiers ([security-architecture.md](security-architecture.md#sign-in-with-scram-sha-256)):

```
1. Client → POST /api/auth/challenge { userName }
   ← { nonce, salt, iterations, expiresAt }

2. proof = Scram.respond(userName, password, challenge)   // PBKDF2 over the password's MD5 digest

3. Client → POST /api/auth/login { userName, proof, nonce }
   ← { userId, accessToken, refreshToken, publicKey, expiresAt, serverSignature }   // the client checks the signature

4. Subsequent requests: Authorization: Bearer <accessToken>
```

`SecurityContext.CURRENT` propagates the context through a `ThreadLocal` — any code running on the same thread knows who the requester is and which roles they have, without receiving extra parameters.

`Role` is only the list of roles — `ADMIN`, `CUSTOMER`, `MANAGER` —, parsed from the user's `roles` column. What each one may do is in the data access policies of `persistence.rest` (`UserDataPolicy`, `ProductDataPolicy`, `PurchaseDataPolicy`, `PurchaseItemDataPolicy`): per role, the rows reached, the fields read — as they are or masked — and the fields written, decided per row, with relations going through the policy of the related entity. Details: [docs/security-architecture.md](security-architecture.md).

---

### After the commit — `afterCommit`

Some effects of a write must wait for the commit: if they happen inside the transaction and it rolls back, they announced something that never happened. `TransactionService.afterCommit(task)` schedules a task for after the commit of the current **physical** transaction:

- it runs only if the transaction commits, in scheduling order, after the connection is returned and with no transaction current; a rollback (exception or `setRollbackOnly`) discards it;
- inside a `required` that joined another transaction, it waits for the outer commit; inside a `requiresNew`, it runs at that one's commit;
- without a transaction, it runs at once;
- a task that fails goes to the log and stops neither the next tasks nor the caller, since the commit already happened.

It works the same in the three implementations: `TransactionServiceImpl` (JDBC and JTA), the server's `RemoteTransactionCoordinator` (the tasks of a remote transaction run at its commit, requested by the client), and the client's `RestTransactionService` (after the remote commit answered).

The WDC Store uses it for the **product image cache**. `ProductRepositoryImpl` keeps each image it read outside a transaction in memory (`ProductImageCache`), and drops it in an `afterCommit` of the write that changed it (`updateImage`, an `update` of the image, a `delete`). Dropping it inside the transaction would let a read in between, which still sees the committed old image, put it back. The same `afterCommit` tells whoever listens (`ProductImageCache.onChanged`): with several backend instances, their mesh, so the others drop their copy too ([running-several-instances.md](running-several-instances.md)).

## The persistence.rest Module — The HTTP Surface

The `persistence.rest` module exposes the repositories as a uniform HTTP API via Javalin. There is no business logic here — only serialization, authentication and delegation.

### Uniform Contract

All entities follow the same endpoint pattern:

| Method | Path | Body | Response |
|--------|------|-------|----------|
| `POST` | `/api/repo/product/insert` | `Product` | `boolean` |
| `POST` | `/api/repo/product/update` | `{ newEntity, oldEntity }` | `boolean` |
| `POST` | `/api/repo/product/delete` | `ProductCriteria` | `int` |
| `POST` | `/api/repo/product/count` | `ProductCriteria` | `int` |
| `POST` | `/api/repo/product/fetch` | `ProductCriteria` | `List<Product>` |
| `POST` | `/api/repo/product/fetch-page` | `ProductCriteria` + `page`, `pageSize` | `{ items, totalItems }` |
| `POST` | `/api/repo/product/fetch-by-id` | `{ id, projection }` | `Product` |
| `GET` | `/api/repo/product/{id}` | — | `Product` (404 if it does not exist) |

**Slices and the row cap.** `offset`, `limit`, `page` and `pageSize` are non-negative JSON integers; anything else is a 400. A query returns at most 1000 rows (`RowCap`, in `framework.domain.repository`): a `limit` or `pageSize` above it is refused, `pageSize` is required, and a `fetch` without `limit` that would return more is refused rather than cut short — a list cut at the cap would look complete. A projected collection is not bounded by the library: the repository a query starts from checks the projection it is asked for (`JsonQueryBuilder.setProjectionCheck`, [ADR 0036](adr/0036-the-row-cap-holds-for-collections.md)) and says which of its collections must be asked with a limit, and of how many rows at most (`RowCap.requireLimit`) — in the Store, the items of a purchase, at most `PurchaseRepository.MAX_ITEMS` — and which nesting of its data is a repetition: an item's purchase with its items, and a purchase's items with their purchase's items again, are refused. The cap is part of the repository's contract, not of the API: `ProductRepositoryImpl` applies it as the HTTP client does, so a presenter that asks for too much fails the same in every shell.

> The last two exist for consumers of the API from outside. This project's HTTP client
> does **not** use them: its `fetchById` is the interface's `default`, which builds the criterion and goes
> through `/fetch`. They are covered by `FetchByIdEndpointTest`.

The criterion and the projection travel as JSON in the body — a structure identical to the Java object. There is no manual mapping between HTTP parameters and domain objects.

### Response headers

Every answer under `/api/*`, errors and refusals included, carries:

| Header | Value | Why |
|---|---|---|
| `X-Content-Type-Options` | `nosniff` | the browser does not guess a type other than the one declared |
| `X-Frame-Options` | `DENY` | no page frames the API |
| `Referrer-Policy` | `no-referrer` | addresses of the API do not leak to other sites |
| `Cache-Control` | `no-store`, unless the route set its own | the answers carry user data |
| `Server-Timing` | `total;dur=<ms>` | the time the server spent, shown by the browser's developer tools next to the network time |

They are set in one place, `ApiResponseHeaders`, registered by `RepositoryApiRoutes`.

### SecurityFilter

A before-filter registered on `/api/repo/*` extracts the JWT from the `Authorization: Bearer` header, validates it via `AuthenticationService`, and populates `SecurityContext.CURRENT`. The after-handler clears the context at the end of each request. Reading a product image (`GET /product/{id}/image`) is public — the catalog's pictures; changing one (`PUT`) needs a signed-in user, and the product's data policy decides whether that user may write the image.

---

## The persistence.client Module — The HTTP Mirror

The `persistence.client` module implements the same repository interfaces from `domain`, but each call becomes an HTTP request. Almost everything lives in `HttpRepository`, the generic base: the seven contract operations have the same shape for every entity, and only the `basePath` and the codec change.

```java
public class HttpProductRepository extends HttpRepository<Product, ProductCriteria, Long>
        implements ProductRepository {

    public HttpProductRepository(HttpTransport transport, ModelCodec<Product, ProductCriteria> codec) {
        super(transport, codec, "/api/repo/product");
    }

    // Only what is specific to the entity: the image, which travels as bytes, not JSON.
    @Override
    public byte[] fetchImage(Long productId) {
        return transport().getBytes(basePath() + "/" + productId + "/image");
    }
}
```

**There is no reflection-based mapping.** Serialization uses the domain's own codecs (`JsonStreamWriter`/`JsonStreamReader`), the same ones the server side uses to read — that is what guarantees criterion and projection cross the wire with the same meaning on both sides:

```java
public List<E> fetch(C criteria, int offset, int limit) {
    var writer = new JsonStreamWriter();
    writer.beginObject();
    codec.writeCriteriaFields(writer, criteria);     // the whole expressive criterion
    writeProjection(writer, codec.getProjection(criteria));
    if (offset > 0) writer.name("offset").value(offset);
    if (limit > 0) writer.name("limit").value(limit);
    writer.endObject();

    var responseJson = transport.postJson(basePath + "/fetch", writer.result());
    // ... reads "items" with codec.readEntityList
}
```

### The transport is an interface

`HttpTransport` (in `framework.commons.http`) is what the repository sees: `postJson`, `getJson`, `getBytes`, `putBytes`. Two implementations:

| Implementation | Where | How |
|---|---|---|
| `OkHttpTransport` | JVM (`persistence.client`; used by the tests) | OkHttp |
| `FetchHttpTransport` | browser (`teavm.web`) | the browser's `XMLHttpRequest`, suspended through TeaVM `@Async` |

That is why `persistence.client` runs compiled to JavaScript: nothing in it depends on OkHttp — that dependency lives only in the JVM transport. `OkHttpTransport` handles the Bearer token (via `setAccessTokenSupplier`) and the remote transaction's `X-Tx-Id` (via `setTransactionIdSupplier`).

The **bootstrap** is a single call that registers all implementations in the BEANs:

```java
RestRepositoryBootstrap.initialize(transport, storage);
// From here on, ProductRepository.BEAN.get() returns HttpProductRepository
```

Besides the four repositories, it registers the `AuthenticationService` (HMAC challenge-response login
against the API) and `StoreTransactions.BEAN` (`RestTransactionService`, the client-driven remote
transaction).

---

## Full Symmetry — the Same Code, Two Worlds

This is the central point of the architecture. The code that consumes repositories — Presenters, services, business rules — is **literally the same Java file** running in two completely different contexts:

```
Server mode (Vaadin, SWT, remote mode):
  ProductRepository.BEAN → ProductRepositoryImpl → jOOQ → H2

Client mode (TeaVM):
  ProductRepository.BEAN → HttpProductRepository → HttpTransport → /api/repo/product/fetch → ProductRepositoryImpl → jOOQ → H2
```

The `CartPresenter` that fetches products to display in the cart does not have a single line of code that differs between the two modes. The difference lies only in the bootstrap — in which implementation is registered in the `BEAN`.

### The symmetry is checked, not assumed

The same code only behaves the same if both implementations answer the same — including to what goes wrong. The contract properties (`store.tests`, package `contract`, with jqwik) generate sequences of operations per entity — inserts, updates in their three modes, deletes, lookups, searches with every criterion and slice — with values chosen to break things: text in any script, control characters, half of a surrogate pair, prices out of range, NaN, empty and binary images, ids that do not exist. Each sequence runs against the server's repository (each operation in a transaction, as the REST server runs a call) and then, from the seed again, against the HTTP client; every answer, every refusal and the final tables must match. A failure comes back reduced to the shortest sequence that still disagrees.

What they established, and what keeps them passing:

- **A refusal is the same on both sides.** A value no column holds, a slice out of range, a key missing where one is needed: `InvalidRequestException` in-process, 400 through REST. A body that is not JSON, a value of another type or out of range for its field (`InvalidInputException`, from the JSON reader and `InputCoerceUtils`), a path id that is no number: a 400 too, never a 500.
- **The image travels in the entity** (Base64, only when written or projected); `""` in a projection marks the field. An empty image is no image: both are stored as `NULL`.
- **`User.password` holds a verifier in the repository**, and the repository refuses anything else. The REST API takes the password and stores its verifier: the one difference by design, so the properties never generate a password, and `PasswordStorageTest` covers both sides of it.

---

## Resource Calls — Actions on a Resource as Objects

The presenters do not talk to the repositories themselves. Each action they need on a resource — read a product, record a purchase, check the credentials — is a small class, a **resource call**, kept in the `calls/` package of the presenter's module. The request is gathered with fluent `withXxx(...)` setters and `run()` answers it; a new instance per use:

```java
var product = new ProductQuery()
        .withProductId(id)
        .run();
```

This keeps the presenter about the screen — what to show, where to go — and gives every access to the data a name, a single place in the code and a test of its own (`StoreCallTest` exercises them directly, without a view).

### Named by a verb, as in HTTP

The suffix of a call is a verb, in the spirit of the HTTP methods, and each verb has a base class in the framework (`br.com.wdc.framework.domain.resource`) that keeps its guarantees:

| Suffix | HTTP | Safe | Idempotent | Base | The call implements |
|--------|------|------|------------|------|---------------------|
| `Query` | `GET` / `QUERY` | yes | yes | `ResourceQuery<R>` | `run()` |
| `Create` | `POST` | no | no | `ResourceCreate<R>` | `create()` |
| `Save` | `PUT` | no | yes | `ResourceSave<R>` | `save()` |
| `Update` | `PATCH` | no | not in general | `ResourceUpdate<R>` | `update()` |
| `Delete` | `DELETE` | no | yes | `ResourceDelete<R>` | `delete()` |

What gives the HTTP verbs their value is what each one promises. *Safe* means it changes nothing; *idempotent*, that running the same request again leaves the same state — which is what tells whether a call may be repeated after a failure. A `Query` may; a `Create` never may on its own, since each run creates another record (that is why the checkout is `PurchaseCreate`: every run records one more purchase).

An action that fits none of the verbs gets a verb of its own that says what it does, and extends the root `ResourceCall<R>` directly: `CredentialsCheck` checks the login credentials (and issues the auto-login token). There is no generic `XxxCall`.

```mermaid
classDiagram
    class ResourceCall~R~ {
        +run() R
    }
    class ResourceQuery~R~
    class ResourceWrite~R~ {
        +run() R
    }
    ResourceCall <|-- ResourceQuery
    ResourceCall <|-- ResourceWrite
    ResourceWrite <|-- ResourceCreate
    ResourceWrite <|-- ResourceSave
    ResourceWrite <|-- ResourceUpdate
    ResourceWrite <|-- ResourceDelete
    ResourceQuery <|-- ProductQuery
    ResourceCreate <|-- PurchaseCreate
    ResourceCall <|-- CredentialsCheck
```

### Writes always run in a transaction

The four write verbs share `ResourceWrite<R>`, whose `run()` is `final`: it opens the transaction (or joins the caller's) and hands over to the verb's method, so no write is left outside one. Its constructor is package-private, which keeps the list of write verbs closed.

The framework has no global `TransactionService` — each module has its own holder ([Per-module context](#per-module-context-hexagonal)). So a write call names its module's in the constructor, as a `Supplier` read only when the call runs:

```java
public class PurchaseCreate extends ResourceCreate<Long> {

    public PurchaseCreate() {
        super(StoreTransactions.BEAN::get);
    }

    @Override
    protected Long create() {
        // purchase + items: one insert, inside the transaction opened by run()
    }
}
```

A read has no transaction of its own: it reads in the caller's, if there is one.

### Same call, two worlds

A call reaches the repositories it uses through their `BEAN` (`ProductRepository.BEAN.get()`), and the transaction through its module's holder — both filled by the bootstrap. So the call, like the presenter, does not know which world it runs in: in the Host the `BEAN` is the jOOQ implementation and the transaction is `TransactionServiceImpl`; in teavm.web the `BEAN` is the HTTP repository and the transaction is `RestTransactionService`, which makes the REST calls of the write atomic on the server ([Client-Driven Remote Transactions](#client-driven-remote-transactions-over-rest)).

The table of the app's calls, and how to write a new one, are in the [presentation README](../fontes/br.com.wdc.store/br.com.wdc.store.presentation/README.md#calls) and its [guide for a new module](../fontes/br.com.wdc.store/br.com.wdc.store.presentation/GUIDE_NEW_MODULE.md).

---

## Complete Flow — From the View to the Database

The diagram below shows the path of a product query started by the Presenter, through its call, in both modes:

```mermaid
sequenceDiagram
    participant Presenter
    participant Call as ProductQuery
    participant BEAN as ProductRepository.BEAN
    participant Impl as ProductRepositoryImpl
    participant QUERY as JsonQuery
    participant DB as H2

    note over Presenter,DB: Server Mode
    Presenter->>Call: withProductId(id).run()
    Call->>BEAN: fetchById(id, projection)
    BEAN->>Impl: fetch(criteria)
    Impl->>QUERY: fetchToList(projection, conditions)
    QUERY->>DB: SELECT JSON_OBJECT(...) WHERE ...
    DB-->>QUERY: JSON rows
    QUERY-->>Impl: List<Product>
    Impl-->>Call: Product
    Call-->>Presenter: ProductInfo
```

```mermaid
sequenceDiagram
    participant Presenter
    participant Call as ProductQuery
    participant BEAN as ProductRepository.BEAN
    participant Http as HttpProductRepository
    participant Transport as HttpTransport
    participant API as /api/repo/product/fetch
    participant Impl as ProductRepositoryImpl
    participant DB as H2

    note over Presenter,DB: Client Mode (TeaVM)
    Presenter->>Call: withProductId(id).run()
    Call->>BEAN: fetchById(id, projection)
    BEAN->>Http: fetch(criteria)
    Http->>Transport: POST /api/repo/product/fetch (criterion and projection via the codec)
    Transport->>API: request + Bearer token
    API->>Impl: fetch(criteria read by the same codec)
    Impl->>DB: SELECT JSON_OBJECT(...)
    DB-->>Impl: JSON rows
    Impl-->>API: List<Product>
    API-->>Transport: JSON response
    Transport-->>Http: JSON
    Http-->>Call: Product
    Call-->>Presenter: ProductInfo
```

From the Presenter's point of view — and the call's — the two sequences are indistinguishable.

---

## Transactions — Atomicity and Dual JTA/JDBC Mode

A business operation is rarely a single SQL statement. Completing a purchase, for example, inserts the purchase row **and** one row for each item. If the insertion fails halfway, what is left in the database? In *autocommit* mode — where each `INSERT` is committed on its own — an **orphan purchase** is left, with no items. The classic solution is the transaction: either everything is committed, or nothing is.

The project solves this with a **programmatic transaction layer in the style of EJB CMT (Container-Managed Transaction)**, with a rare property: the same domain code works with a **direct JDBC** transaction (default) or **JTA/XA** (Narayana), switched by configuration — and **without the repositories changing a single line**.

### The contract — `TransactionService`

The abstraction lives in `framework.domain.transaction` (pure contract, no technology). The transaction boundary is always the supplied work (a lambda): on normal return it **commits**, on any exception it **rolls back** and rethrows. The `TransactionContext` handed to the work serves to mark rollback and for introspection.

```java
// per-module holder, populated by the backend (e.g.: StoreTransactions.BEAN.get())
StoreTransactions.BEAN.get().required(tx -> {
    purchaseRepository.insert(purchase);   // purchase + items
    if (businessRuleFailed) {
        tx.setRollbackOnly();              // aborts without throwing an exception
    }
});
```

The propagation attributes mirror EJB (each with a `void` form and a value-returning `…Call` form, avoiding lambda overload ambiguity):

| Propagation | Behavior |
|------------|---------------|
| `required` | Joins the active transaction or opens a new one |
| `requiresNew` | Suspends the active one, opens a new one, resumes at the end |
| `mandatory` | Requires an active transaction (otherwise `TransactionRequiredException`) |
| `supports` | Participates if there is one; otherwise runs without a transaction |
| `notSupported` | Suspends the active one and runs without a transaction |
| `never` | Forbids an active transaction (otherwise `TransactionNotAllowedException`) |

**A participant that fails dooms the transaction.** If a block that joined the current transaction (`required`, `mandatory`, `supports`) throws, the transaction rolls back even when its caller catches the exception and carries on — and whoever opened it gets `TransactionSystemException` instead of the result. Returning the result would report as done a write that was undone. Only `setRollbackOnly()` rolls back without throwing; `isRollbackOnly()` is `true` in both cases. The three implementations behave the same: `TransactionServiceImpl`, the server's remote coordinator (the commit of a doomed transaction is refused) and the client's `RestTransactionService`.

### The engine — `TransactionScope` (dual mode)

The implementation (`framework.persistence`) is a *frame* bound to the thread (`ThreadLocal`) that operates in two modes, decided at runtime:

- **JDBC** (default): manages the transaction directly on the `Connection` (`autoCommit=false`, `commit`/`rollback`). No external coordinator.
- **JTA**: delegates `begin`/`commit`/`rollback` to a `TransactionManager` (Narayana); the connection, obtained from a *JTA-aware* `DataSource`, is enlisted as an **XA** resource — enabling 2PC when there is more than one resource.

Re-entrant `required` calls share the **same physical connection** as the *owner*; only the *owner* commits/closes (participants are no-ops).

### How the repositories take part — unchanged

The `*RepositoryImpl` classes stay declarative: they use the shared `DSLContext` and never touch connections or transactions. The link happens at a single point — the `DSLContext` is built on top of a **`TransactionAwareConnectionProvider`** (in `framework.jooq`):

- **inside a transaction**: it hands out the current `TransactionScope`'s connection → all queries in the block share the same physical transaction;
- **outside**: it borrows a standalone connection from the pool (autocommit).

The result: wrapping an operation in `required(...)` makes atomic every query the repositories run inside it — in JDBC and in JTA — without any change to the repositories.

### Where the transaction is opened

The boundary sits in the **write use cases**, not in the repositories:

- **Presentation** (the presenters, in any host): every write is a [resource call](#resource-calls--actions-on-a-resource-as-objects) whose base, `ResourceWrite`, opens the transaction in its `run()`. Completing the purchase (`PurchaseCreate`, run by `CartManager.commit`) wraps the `insert` of the purchase+items. The transaction is the module's: `TransactionServiceImpl` where the presenters run on the server, `RestTransactionService` in teavm.web, where the presenters run in the browser over HTTP repositories — so the purchase is atomic in both.
- **REST flow** (`persistence.rest`): a `RepositoryApiRoutes.transactional(...)` decorator wraps the write handlers (`insert`/`update`/`delete`) when the routes are registered, preserving the original exception type so that Javalin's *exception mappers* keep working. This decorator has **two behaviors**: without `X-Tx-Id`, it opens an isolated transaction per request (the case above); with `X-Tx-Id`, it joins a client-driven remote transaction (next section). The read handlers get `RepositoryApiRoutes.reading(...)`, which only does the second: with `X-Tx-Id` the read runs in the remote transaction, without it as it is.

### Configuration and neutrality

The mode is chosen in `application.toml`:

```toml
[database]
# "jta" = Narayana TransactionManager + Agroal pool enlisted in XA
# "non-jta" = direct JDBC (autocommit per statement) — default
transaction = "jta"
```

One principle guides the separation: **the concrete technology (Agroal, Narayana, XA driver) lives in the host** (`cube.backend`), which builds the `DataSource` and the `TransactionManager` and injects them into neutral holders. The `framework.persistence` module stays agnostic — it depends only on `javax.sql.DataSource` and `jakarta.transaction` (standards), never on a pool or TM implementation. Swapping Agroal/Narayana for another stack is a change isolated to the host.

### Per-module context (hexagonal)

There is no global holder for `DataSource` or `TransactionService`. Each **module** exposes its holders as an SPI — `StoreDSLContext` (DSLContext) and `StoreTransactions` (TransactionService) — populated by the **backend (composition root)**, which knows all modules. `TransactionServiceImpl` receives the module's `DataSource` at construction (`Supplier<DataSource>`), so each module has its transaction bound to **its own** database.

Whether the backend gives two modules the same `DataSource` (shared database) or distinct databases is its decision — **transparent to the module**, which only uses its own holder. The JTA `TransactionManager` remains **single per JVM** (coordinator): it is what lets a transaction span several modules/datasources in XA — that is why it is *not* contextualized per module.

---

## Client-Driven Remote Transactions (over REST)

The previous section makes atomic a block that runs **inside a boundary**: a use case in the Host, or *one* REST write request (the `transactional` decorator). But what about a frontend that talks to the backend **over HTTP** (teavm.web — using the `persistence.client` repositories) and needs **several separate REST calls** — insert the purchase, then insert each item — to be atomic? Each HTTP call is its own request, with its own connection on the server; the per-request decorator cannot span them all.

The solution keeps the physical transaction **alive across requests** on the server, identified by a `txId`, while the client demarcates the boundary remotely. The key point: this reuses the **same `TransactionService` contract** — `StoreTransactions.BEAN.get().required(...)` works identically in-process (Host) or over HTTP (client). Just like the repositories, **the transaction boundary is symmetric** between the two worlds.

### The client — `RestTransactionService`

On the client, `StoreTransactions.BEAN` resolves to `RestTransactionService` (an implementation of `TransactionService` over HTTP, in `persistence.client`). A `required(...)`:

1. names the transaction (`HttpTransport.newId()`, a UUID), does `POST /api/tx/begin` with `{"txId": …}` and binds it to the thread (`ThreadLocal`) — a begin that gets no answer is rolled back by that id, and the block fails;
2. propagates the `txId` in the **`X-Tx-Id`** header on every repository call in the block (via `HttpTransport.setTransactionIdSupplier`) — the server joins them into the same physical transaction;
3. on normal return does `POST /api/tx/commit`; on exception (or after `setRollbackOnly`), `POST /api/tx/rollback`.

A commit whose response was lost — the transport got none (`NoResponseException`: a dropped connection, a timeout, or a gateway's `502`/`504` in the server's place) — may have committed, and one answered with a conflict (`409`) may be in the middle of being finished. The client asks the server (`GET /api/tx/status`): `committed` is a success, `afterCommit` tasks included; `open` is rolled back — and if the server refuses that rollback as being finished, the client asks again, a few times, until the outcome shows; anything else fails. Without that, the application would believe nothing was written, and the user would buy again. Any other error the server answered is final. A begin whose answer was lost, a gateway's included, is rolled back by its id.

**Each call goes once.** The JVM transport (`OkHttpTransport`) does not let OkHttp send a call again on its own when the connection it reused drops before the response: the server may have carried the call out, and an insert in the block would be made twice — in a transaction that then commits. A call with no response rises as `NoResponseException`, which the block treats as any failure (it rolls back). So that a pooled connection is not reused after the server closed it for being idle, the pool keeps one idle for less time than the server does.

The propagation matrix (`requiresNew`, `mandatory`, `supports`, `notSupported`, `never`) mirrors the in-process implementation — single-threaded, like the server coordinator. A `requiresNew` inside a `notSupported` block runs beside the transaction the block set aside, as one directly inside it does.

### The server — `RemoteTransactionCoordinator`

On the server side, `TxApiController` exposes `/api/tx/{begin,commit,rollback}`, delegating to a `RemoteTransactionCoordinator`. It keeps, per `txId`, a **suspended** `TransactionScope` (a live physical transaction, with no owning thread):

| Operation | Effect |
|----------|--------|
| `begin` | opens the tx under the client's `txId` and suspends it; the same begin again is that tx, an id another owner holds or already finished is refused (`409`) |
| `resume` / `suspend` | binds/unbinds the tx on the thread serving each request |
| `commit` / `rollback` | finish it and remove it from the registry |

The link to the requests is the pair of decorators mentioned above: when the request carries `X-Tx-Id`, `transactional` (writes) or `reading` (reads) `resume`s the remote tx, runs the handler as a participant and `suspend`s — **without committing** (the boundary belongs to the client). Reads join it too: they see the transaction's own writes, and on a database that locks reads they do not wait on the transaction's own locks. A request that fails halfway dooms the transaction — the purchase was written, its item was not — and the client's commit then rolls back and gets `409`, instead of confirming what the request left behind. Without `X-Tx-Id`, a write falls into the case of the previous section (isolated tx per request). On a server without a coordinator, `X-Tx-Id` is refused (`400`): the client believes it is in a transaction, and the request would run outside it.

```
client (RestTransactionService)           server (TxApiController + coordinator)
  begin {txId} ──────────────────────────▶ opens physical tx under txId, suspends
  insert(purchase) [X-Tx-Id: txId] ───────▶ resume → runs in the tx → suspend
  insert(item)     [X-Tx-Id: txId] ───────▶ resume → runs in the tx → suspend
  commit           [X-Tx-Id: txId] ───────▶ resume → COMMIT → remove
```

It works in **both modes** of `TransactionScope`: JDBC (keeps a single connection open across requests) and JTA (suspend/resume on the `TransactionManager`).

### Where each piece lives (and why)

The coordinator is a **purely server-side persistence** SPI — that is why it lives in `framework.persistence.transaction`, **not** in `framework.domain`. The presentation layer (the frontends) depends transitively on the domain; exposing a server mechanism there would be a leak. The domain holds only the **demarcation** contract (`TransactionService`/`TransactionContext`), which the use cases do use.

The `RemoteTransactions.COORDINATOR` holder lives in `persistence.rest` (server side), populated by the **composition roots** — `BusinessContext` (backend) and `TestEnvironment` (tests) — bound to the module's `DataSource`. `StoreTransactions` (domain) holds only the application's `TransactionService`. It is the same hexagonal principle as the previous section: the neutral contract in the domain, the technology and server-side holders outside it.

### Security and lifecycle

- **Authentication and owner:** the `/api/tx/*` routes sit behind the same filter as `/api/repo/*` (registered only when security is enabled). The **owner** (`ownerKey`, derived in `TxApiController.currentOwnerKey`) is the client context within the user's namespace: `user:<userId>:<X-Client-Id>` when authenticated (two tabs of one user each own theirs), or `anon:<X-Client-Id>` with security disabled — separate namespaces so an anonymous client cannot collide with (or impersonate) a real user ([ADR 0031](adr/0031-remote-transaction-owned-by-user-and-client.md)). The coordinator revalidates the owner on `resume`/`commit`/`rollback` — another user cannot hijack a tx by its `txId`.
- **Atomicity guard:** if a write arrives **without** `X-Tx-Id` but the owner **has an open remote transaction** (`hasOpenTransactionForOwner`, O(1) index), the `transactional` decorator **rejects** it (`409 Conflict`, via `TransactionConflictException`) instead of autocommitting an orphan write outside the transaction — a server-side defense against the client failing to propagate the header.
- **One transaction per user (pool protection):** each open transaction holds a connection, so a user has one of its own at a time, whatever client it opens it from (the count is per user, not per `X-Client-Id`). A `begin` while the user's turn is taken waits, in order, up to 10 s; up to 4 wait, and past that — or past the wait — it is refused with `429` and `Retry-After`. A **global** cap (by default the pool's size less 10 reserved connections) and a **per-owner** cap still hold ([ADR 0033](adr/0033-one-remote-transaction-per-user-at-a-time.md)).
- **`requiresNew`:** a transaction opened beside an open one carries its `parentTxId` in the `begin`. It belongs to the same owner, waits for no turn, and is one at a time beside each transaction — a second one is refused (`409`), and so is one beside a transaction that itself runs beside another: a user holds at most its turn and one beside it. While it is open the outer one is not reaped for idleness, and its idle time starts when the one beside it ends.
- **Unknown txs:** a call with a `txId` this server does not know — never begun here, ended, reaped, or held by another instance of the backend — gets `410 Gone` (`UnknownTransactionException`). With several instances, a client keeps its transaction's calls on one instance by routing on `X-Client-Id` ([running-several-instances.md](running-several-instances.md)).
- **Abandoned txs:** each `txId` holds a live connection/transaction until the end. A *reaper* rolls back and removes by **idleness** (5 s) **or** by **absolute lifetime** (30 s — stops the client that "pings" to never expire): remote transactions are for short units of work, and an abandoned tab frees its user's turn within the queue's wait. It sweeps on every `begin` and periodically (every second), on the backend's scheduled executor (`startReaper`): a quiet server does not keep an abandoned transaction — its connection and its row locks — until someone opens another.
- **Idempotency:** `commit`/`rollback` remember the outcome for a retention window — a retry (previous response lost) with the same outcome is a successful no-op; the opposite conflicts (`409`). `GET /api/tx/status` (`open`/`committed`/`rolledback`/`unknown`) disambiguates. Without `X-Tx-Id`, `commit`/`rollback`/`status` are malformed (`400`). A rollback of an id never begun here is recorded as rolled back: the client rolling back a begin whose answer it lost, the begin arriving after it is refused — whichever of the two comes first, each checks for the other after recording itself. Such records are bounded (10 000, counting only these, not the outcomes of transactions that ran); past the bound, the rollback answers the id as unknown. A commit that fails on the server (the database refused it) may or may not have been applied: its outcome is recorded as undetermined — the status says `unknown`, a retry is refused (`409`), and the id is never begun again. The status reads the recorded outcome first: a transaction is committed from the moment its outcome is recorded, while its after-commit tasks still run.
- **Writes once per call:** every call carries `X-Request-Id`, an id per call. A write is carried out once per owner and id (`IdempotentWrites`, in `transactional`): the answer of one that succeeded is kept for two minutes, and the same call again — an HTTP client's own retry, a browser's included — gets it without running; a copy arriving while the first runs waits for it. A write that failed left nothing behind and is not kept. In this instance's memory: an API client stays on one instance ([ADR 0032](adr/0032-a-call-is-carried-out-once.md)).
- **Concurrency:** a tx is single-threaded; concurrent use of the same `txId` is rejected (`409`) — the client must serialize a transaction's requests. Nor is a transaction finished under a request that is using it (a slow write the client gave up on): a commit then is refused (`409`), and a rollback counts at once — no other request joins — but closes the connection only when that request is done, not under its running statement.
- **Observability:** the coordinator exposes `stats()` (gauges of open txs/owners + cumulative counters) and logs reaper runs/rejections.
- **Configuration:** timeouts (idle/lifetime), outcome retention, caps, the user's queue and the sweep interval come from `application.toml` (`[database]` → `remoteTransaction.*`, in seconds), via `RemoteTransactionOptions.fromConfig`; when absent → the coordinator's defaults.

> **In-depth design:** who owns a transaction, how that identifier is generated with uniqueness (local strategy vs. server-issued), the trust model against forged ids and the **ownership per client context (tab)** are in [Remote Transaction — Client Identity and Transaction Ownership](remote-transaction-identity-and-ownership.md).

---

## Conclusions

The WDC Store data layer shows that it is possible to have **zero duplication of business logic** between a server frontend and a client frontend, as long as the boundary is defined in the right place — in the repository interfaces.

The points that make this architecture robust:

- **Domain without infrastructure dependencies** — models and interfaces that any module can reference without dragging in unwanted dependencies
- **Typed, serializable criteria** — the same object that builds the SQL query travels as JSON between client and server, with no manual mapping
- **Declarative JsonQuery** — bean↔table mapping without runtime reflection, with selective projection and lazy relations that eliminate N+1
- **Security as a domain contract** — permissions defined in `Role`, propagated via `SecurityContext.CURRENT`, checked in the REST controllers
- **Symmetric transaction** — the same `TransactionService.required(...)` makes writes atomic in-process (Host) or across several REST calls (client), without the use case knowing which world it runs in
- **Bootstrap symmetry** — switching from server mode to client mode is a single initialization line

The practical consequence: when a new frontend is added to the system, it inherits all data-access behavior for free — including security, projection and pagination — simply by registering the appropriate implementation in the BEAN.
