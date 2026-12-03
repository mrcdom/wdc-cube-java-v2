# persistence.rest

The **REST API** of the WDC Store repositories. It exposes the domain repositories as HTTP endpoints on **Javalin**, with SCRAM-SHA-256 sign-in, JWT authorization through per-entity data policies, client-driven remote transactions and an OpenAPI document. The bodies are written and read by the domain's codecs (`ProductCodec`, ...) — the same ones the HTTP client (`persistence.client`) uses on the other side.

> Full architectural view: [docs/data-layer.md → The persistence.rest Module](../../../../docs/data-layer.md#the-persistencerest-module--the-http-surface).

## Dependencies

| Artifact | Role |
|----------|------|
| `br.com.wdc.store.domain` | Repository interfaces, codecs, `StoreTransactions`, security contracts |
| `framework-persistence` | `RemoteTransactionCoordinator` (the SPI behind `/api/tx/*`) |
| `io.javalin:javalin` | HTTP server |
| `io.swagger.core.v3:swagger-core` | OpenAPI model for `/openapi.json` |

The module depends on the repository *interfaces* only: the backend registers the jOOQ implementations (`persistence.impl`) in the `BEAN`s.

## Package Structure

```mermaid
graph TD
    root["br.com.wdc.store.persistence.rest"]
    root --> Routes["RepositoryApiRoutes<br/><small>routes, filters, exception mapping, transactional()</small>"]
    root --> AuthCtrl["AuthApiController<br/><small>challenge, login, refresh, logout</small>"]
    root --> AuthLimit["AuthRateLimit<br/><small>/api/auth requests per address and minute</small>"]
    root --> UserCtrl["UserApiController"]
    root --> ProductCtrl["ProductApiController<br/><small>+ images</small>"]
    root --> PurchaseCtrl["PurchaseApiController"]
    root --> PurchItemCtrl["PurchaseItemApiController"]
    root --> TxCtrl["TxApiController<br/><small>begin, commit, rollback, status</small>"]
    root --> RemoteTx["RemoteTransactions<br/><small>holder of the RemoteTransactionCoordinator</small>"]
    root --> security["security/"]
    security --> Filter["SecurityFilter<br/><small>Bearer JWT → SecurityContext.CURRENT</small>"]
    security --> Enforcer["SecurityEnforcer<br/><small>the authenticated requester</small>"]
    security --> Policies["UserDataPolicy, ProductDataPolicy,<br/>PurchaseDataPolicy, PurchaseItemDataPolicy<br/><small>rows, fields, masks and writes per role</small>"]
    root --> doc["doc/"]
    doc --> Docs["RepositoryApiDocs<br/><small>assembles the OpenAPI document</small>"]
    doc --> DocHelpers["Doc<br/><small>operation builders</small>"]
```

## Endpoints

### Authentication (`/api/auth/`)

| Method | Path | Description |
|--------|------|-------------|
| POST | `/api/auth/challenge` | `{userName}` → a single-use nonce for that user, and the `salt` and `iterations` of its SCRAM verifier |
| POST | `/api/auth/login` | `{userName, proof, nonce}`: checks the SCRAM proof; returns `{userId, accessToken, refreshToken, publicKey, expiresAt, serverSignature}` |
| POST | `/api/auth/refresh` | Renews the tokens with the `refreshToken` |
| POST | `/api/auth/logout` | Invalidates the refresh token |

Challenge, login and refresh count against the per-address limit (`AuthRateLimit`, `[security] auth.requestsPerMinute`, default 60); five failed sign-ins in a row make the account wait (`LoginThrottle`). Both answer 429 with `Retry-After`. Details: [security-architecture.md](../../../../docs/security-architecture.md#sign-in-with-scram-sha-256).

### Repositories (`/api/repo/`)

Every entity has the same set:

| Method | Path | Description |
|--------|------|-------------|
| POST | `/api/repo/{entity}/insert` | Inserts an entity |
| POST | `/api/repo/{entity}/update` | Updates an entity (new values, old values for optimistic locking, projection) |
| POST | `/api/repo/{entity}/delete` | Deletes by criteria |
| POST | `/api/repo/{entity}/count` | Counts by criteria |
| POST | `/api/repo/{entity}/fetch` | Fetches by criteria, with projection, ordering, offset and limit |
| POST | `/api/repo/{entity}/fetch-page` | Fetches one page by criteria, with the total |
| POST | `/api/repo/{entity}/fetch-by-id` | Fetches by id, with projection |
| GET | `/api/repo/{entity}/{id}` | Fetches by id, default projection |

`{entity}` is `user`, `product`, `purchase` or `purchase-item`. The product also has:

| Method | Path | Description |
|--------|------|-------------|
| GET | `/api/repo/product/{id}/image` | Image download (PNG) — **public**, no authentication |
| PUT | `/api/repo/product/{id}/image` | Image upload (bytes) |

### Remote transactions (`/api/tx/`)

| Method | Path | Description |
|--------|------|-------------|
| POST | `/api/tx/begin` | Opens a transaction owned by the requester; returns `{txId}` |
| POST | `/api/tx/commit` | Commits the transaction named in `X-Tx-Id` |
| POST | `/api/tx/rollback` | Rolls it back |
| GET | `/api/tx/status` | Its state: `open`, `committed`, `rolledback` or `unknown` — what a client whose commit response was lost asks |

Without `X-Tx-Id`, `commit`, `rollback` and `status` are malformed (400).

### OpenAPI

`GET /openapi.json` returns the OpenAPI 3.0 document. Each controller describes its own paths in private `*Doc()` methods next to the handlers; `RepositoryApiDocs` adds the shared schemas and assembles the whole.

## Transactions

The write handlers (`insert`, `update`, `delete`, the image upload) are wrapped by `RepositoryApiRoutes.transactional(...)`, which behaves in one of three ways:

- **With `X-Tx-Id`**: the write joins that client-driven remote transaction (resumed and suspended around the handler) as a participant; the commit belongs to the client, through `/api/tx/commit`. A write that fails halfway dooms the transaction: the client's commit then rolls back and gets 409, instead of committing what the write left behind.
- **Without `X-Tx-Id`, while the requester has a remote transaction open**: the write is refused with 409 — the header got lost, and committing it on its own would break the block's atomicity.
- **Otherwise**: one transaction for the request (`StoreTransactions.BEAN.get().required(...)`), so a purchase and its items commit or roll back together.

The read handlers (`count`, `fetch`, `fetch-page`, `fetch-by-id`, the image) are wrapped by `RepositoryApiRoutes.reading(...)`: with `X-Tx-Id` they run in that remote transaction too — they see its own writes, and do not wait on the locks it holds; without it, as they are. On a server without remote transactions, a call with `X-Tx-Id` is refused (400): the client believes it is in a transaction, and the call would run outside it.

Two requests at once in the same transaction: the second gets 409. A commit while a request is using the transaction gets 409 too; a rollback then counts at once, and the connection closes when that request is done.

The owner of a remote transaction is the client context that opened it (`X-Client-Id`), within the user's namespace: `user:<userId>:<X-Client-Id>` for an authenticated requester, `anon:<X-Client-Id>` when security is off ([ADR 0031](../../../../docs/adr/0031-remote-transaction-owned-by-user-and-client.md)). A call with a `txId` this server does not know — ended, reaped, or held by another backend instance — gets 410. `RemoteTransactions.COORDINATOR` is filled by the composition root (the backend, or the tests). Details: [docs/data-layer.md → Client-Driven Remote Transactions](../../../../docs/data-layer.md#client-driven-remote-transactions-over-rest) and [docs/remote-transaction-identity-and-ownership.md](../../../../docs/remote-transaction-identity-and-ownership.md).

## Security

When `AuthenticationService.BEAN` is registered, `RepositoryApiRoutes` registers the authentication endpoints and puts `SecurityFilter` before `/api/repo/*` and `/api/tx/*`:

1. Reads `Authorization: Bearer <token>`.
2. Resolves the JWT through `AuthenticationService.resolveToken()`.
3. Sets `SecurityContext.CURRENT` (userId, roles); an `after` handler clears it.
4. Routes ending in `/image` are public and skip it.
5. A missing or invalid token gets 401.

Each entity has a **data access policy** (`XxxDataPolicy`). Its controller gets the requester's access with `SecurityEnforcer.accessTo(XxxDataPolicy.POLICY)` and calls one method per operation — `prepareRead` (whose plan shapes each returned row; fetch, fetch-page and fetch-by-id), `restrictCount`, `checkCreate`, `checkUpdate`, `restrictDelete`; the image upload is checked as an update of the product's `image`. The policy refuses with `AccessDeniedException` (403) naming the fields at fault, restricts the rows through the criteria's alternative groups — those of a projected collection too —, and decides each row's fields by the grants that reach it: as they are, masked, or absent. What a request asks inside a relation goes through the related entity's policy. The password is cleared from every user response. Details: [docs/security-architecture.md](../../../../docs/security-architecture.md).

Without an `AuthenticationService` (local or test mode), the checks are skipped: the access is the policy's `unrestrictedAccess()`. `accessFor(null)` is refused, so a requester that did not come never reads as security being off.

`UserApiController` accepts a password encrypted with the session's RSA public key and decrypts it before persisting.

### Error responses

The body is `{"error": "<message>"}`; `HttpFailure` in `persistence.client` turns it back into the same exception.

| Exception | Status |
|-----------|--------|
| `InvalidRequestException` (e.g. an ordering name this server does not know) | 400 |
| Missing or invalid token | 401 |
| `AccessDeniedException` | 403 |
| `TransactionConflictException` | 409 |
| `UnknownTransactionException` (a remote transaction this server does not know: ended, reaped, or held by another instance) | 410 |
| `TooManyRequestsException` (cap of open remote transactions, sign-in limits) | 429, with `Retry-After` and `retryAfter` when the wait is known |

## Usage

```java
Javalin.create(config -> RepositoryApiRoutes.configure(config, ""));
```

The `prefix` puts the API under a context (`/<context>/api/repo/...`), so a single-page app served under that context reaches it without CORS.
