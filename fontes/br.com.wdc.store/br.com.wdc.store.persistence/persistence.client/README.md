# persistence.client

The **HTTP client** of the WDC Store repositories. It implements the domain's repository, authentication and transaction contracts over the REST API (`persistence.rest`), so code written against `XxxRepository.BEAN` — presenters, resource calls — runs unchanged when the data is on the other side of HTTP.

The HTTP itself sits behind the `HttpTransport` interface (`framework.commons`): the repositories only build the request and read the answer, with the domain's codecs. On the JVM the transport is `OkHttpTransport`; in the browser, teavm.web plugs in its own (`FetchHttpTransport`).

> Full architectural view: [docs/data-layer.md → The persistence.client Module](../../../../docs/data-layer.md#the-persistenceclient-module--the-http-mirror).

## Dependencies

| Artifact | Role |
|----------|------|
| `br.com.wdc.store.domain` | Repository interfaces, codecs, `StoreTransactions`; brings `framework-domain` and `framework-commons` (`HttpTransport`, `ClientStorage`, JSON streaming) |
| `com.squareup.okhttp3:okhttp-jvm` | HTTP client used by `OkHttpTransport` (JVM only) |

There is no JSON library: the bodies are written and read by the domain's `ModelCodec`s over the framework's `JsonStreamWriter`/`JsonStreamReader`, the same code the server uses.

## Classes

```mermaid
graph TD
    pkg["br.com.wdc.store.persistence.client"]
    pkg --> HttpRepository["HttpRepository<br/><small>generic Repository over HTTP + ModelCodec</small>"]
    HttpRepository --> HttpUser["HttpUserRepository"]
    HttpRepository --> HttpProduct["HttpProductRepository<br/><small>+ fetchImage / updateImage</small>"]
    HttpRepository --> HttpPurchase["HttpPurchaseRepository"]
    HttpRepository --> HttpPurchaseItem["HttpPurchaseItemRepository"]
    pkg --> HttpFailure["HttpFailure<br/><small>error response → domain exception</small>"]
    pkg --> OkHttp["OkHttpTransport<br/><small>HttpTransport on OkHttp</small>"]
    pkg --> RestAuthSvc["RestAuthenticationService<br/><small>AuthenticationService over /api/auth/*</small>"]
    pkg --> RestAuthClient["RestAuthClient<br/><small>tokens + SCRAM-SHA-256 sign-in</small>"]
    pkg --> RestTx["RestTransactionService<br/><small>TransactionService over /api/tx/*</small>"]
    pkg --> Bootstrap["RestRepositoryBootstrap<br/><small>fills the BEANs</small>"]
```

### HttpRepository and the entity repositories

`HttpReadOnlyRepository<E, C, K>` implements the reads of `ReadOnlyRepository` once, and `HttpRepository<E, C, K>` extends it with the writes of `Repository`; each `HttpXxxRepository` only names its base path and adds what its interface has beyond it.

| Operation | HTTP | Path |
|-----------|------|------|
| `insert(entity)` | POST | `/api/repo/{entity}/insert` |
| `update(newEntity, oldEntity, projection)` | POST | `/api/repo/{entity}/update` |
| `delete(criteria)` | POST | `/api/repo/{entity}/delete` |
| `count(criteria)` | POST | `/api/repo/{entity}/count` |
| `fetch(criteria, offset, limit)` | POST | `/api/repo/{entity}/fetch` |
| `fetchPage(criteria, page, pageSize)` | POST | `/api/repo/{entity}/fetch-page` |

`fetchById` and `insertOrUpdate` are defaults of the interfaces, so they go through `fetch` and `insert`/`update`. `HttpProductRepository` also has `fetchImage(id)` → `GET /api/repo/product/{id}/image` (`null` when the product has no image, `NotFoundException` when there is no such product) and `updateImage(id, bytes)` → `PUT` on the same path (PNG bytes).

The criteria, projection and entities travel in the JSON written by the entity's codec (`ProductCodec`, ...), which the server reads back with the same codec.

### HttpFailure

The inverse of the server's exception mapping: an error response becomes the exception the server threw, so the caller of a remote repository gets what it would get from the local one.

| Status | Exception |
|--------|-----------|
| 400 | `InvalidRequestException` |
| 403 | `AccessDeniedException` |
| 404 | `NotFoundException` (except in `postJsonNullable`, where it is `null`: a fetch by id of a row that is not there) |
| 409 | `TransactionConflictException` |
| 410 | `UnknownTransactionException` (a remote transaction this server does not know) |
| 429 | `TooManyRequestsException`, with the wait of `retryAfter` (the cap of open remote transactions, the sign-in limits) |
| other | `BusinessException` |

### OkHttpTransport

`HttpTransport` on OkHttp. It adds `Authorization: Bearer <token>` from the access-token supplier the authentication service registers, `X-Tx-Id` while a remote transaction is active (on every authenticated call: JSON, image reads and image writes), and `X-Client-Id` — an id per transport instance: the client context that, with the user, owns its remote transactions on the server.

An authenticated call refused with 401 — the access token expired — renews the session through the renewer the authentication service registers (`setSessionRenewer`, `RestAuthClient.renew`, by the refresh token) and is repeated once with the new token; when the session cannot be renewed, the 401 rises. A call that got no response at all (a dropped connection, a timeout) is `NoResponseException`: it may or may not have been carried out.

### RestAuthenticationService and RestAuthClient

`RestAuthenticationService` implements `AuthenticationService` over `/api/auth/*`; `RestAuthClient` holds the tokens and does the whole SCRAM-SHA-256 sign-in; `AuthJson` writes and reads the bodies of `/api/auth`, for these and for teavm.web.

| Method | Delegation |
|--------|-----------|
| `challenge(userName)` | `POST /api/auth/challenge` → `ChallengeResult` |
| `login(userName, proof, nonce)` | `POST /api/auth/login` → `AuthResult` (with the server's signature) |
| `refresh(refreshToken)` | `POST /api/auth/refresh` → `AuthResult` |
| `logout(refreshToken)` | `POST /api/auth/logout` |
| `tryRestore()` | refreshes with the stored refresh token, if any (auto-login) |
| `createPersistentToken(...)` | the stored refresh token: for a REST client it *is* the persistent token |
| `loginWithPersistentToken(token)` | `refresh(token)` |
| `resolveToken(jwt)` | `null` — a server-side operation |

The tokens are kept in the secure view of the `ClientStorage` it receives (`storage.secure()`, AES-GCM).

```
1. POST /api/auth/challenge { userName }   → { nonce, salt, iterations, expiresAt }
2. response = Scram.respond(userName, password, challenge)
3. POST /api/auth/login { userName, proof, nonce }
                                          → { userId, accessToken, refreshToken, publicKey, expiresAt, serverSignature }
4. response.serverIsAuthentic(serverSignature), or the session is dropped
5. next requests: Authorization: Bearer <accessToken>
```

### RestTransactionService

`TransactionService` for the client side: `required(...)` opens a remote transaction (`POST /api/tx/begin` → `txId`), the transport sends the `txId` in `X-Tx-Id` on every repository call of the block — which join the same physical transaction on the server — and it ends with `/api/tx/commit` or `/api/tx/rollback`. That makes several REST writes atomic. A nested `required` joins the active transaction; if a block that joined it fails, the transaction is doomed even when its caller catches the exception — the owner rolls back and throws `TransactionSystemException`. A commit whose response was lost (`NoResponseException`: the transport got no response) is checked with `GET /api/tx/status`: committed counts as a success. Details: [docs/data-layer.md → Client-Driven Remote Transactions](../../../../docs/data-layer.md#client-driven-remote-transactions-over-rest).

### RestRepositoryBootstrap

Fills the domain's `BEAN`s with the HTTP implementations, for a JVM client:

```java
var transport = new OkHttpTransport("http://localhost:8080");
RestRepositoryBootstrap.initialize(transport, storage);
// CryptoProvider.BEAN          → JceCryptoProvider
// UserRepository.BEAN          → HttpUserRepository        (and Product, Purchase, PurchaseItem)
// AuthenticationService.BEAN   → RestAuthenticationService
// StoreTransactions.BEAN       → RestTransactionService

RestRepositoryBootstrap.release();   // on shutdown
```

## Consumers

| Consumer | Context |
|----------|---------|
| **teavm.web** (`view.teavm/teavm.web`) | The presenters run in the browser: `TeaVMRepositoryBootstrap` registers the `HttpXxxRepository`s and `RestTransactionService` over its `FetchHttpTransport`, with its own authentication service |
| **Tests** (`store.tests`) | `RestXxxRepositoryTest` run the repository suite through `OkHttpTransport` against an embedded Javalin; `RemoteTransactionRestTest` covers the remote transaction |
