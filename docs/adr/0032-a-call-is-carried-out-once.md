# 0032. A call is carried out once: the client names its transactions and its writes

- **Date:** 2026-12-01
- **Status:** Accepted (supersedes the `begin` of [0010](0010-client-driven-remote-transactions.md))

## Context

Injecting faults on the network between the HTTP client and the REST API showed two ways a call could be carried out other than once:

- **A write made twice.** An HTTP client may send a call again on its own when the connection it reused drops before the response: OkHttp did, by default, and a browser does too. The server may have carried the first copy out; an insert was then made twice — in a transaction that committed — and the client was told it succeeded.
- **A transaction nobody can finish.** The server named a remote transaction in the answer to `POST /api/tx/begin`. When that answer was lost, the transaction stayed open with an id the client never learned: it held a pooled connection until the reaper (60 s idle), and every write of that client outside a transaction got the atomicity guard's 409 meanwhile.

## Decision

**The client names what it asks for, so that a copy, or a loss, is recognized by the name.**

- **Transactions:** `POST /api/tx/begin` carries `{"txId": "<uuid>"}`, an id the client made (`HttpTransport.newId()`; in teavm.web from `crypto.getRandomValues`). The same begin again is the transaction already open; an id another owner holds, or one already finished, is refused (409); an id that is no UUID-like token, 400. When a begin gets no answer, `RestTransactionService` rolls it back by that id, and the block fails. A rollback of an id the server never saw is recorded as rolled back, so a begin arriving after it is refused instead of opening a transaction nobody will finish.
- **Writes:** every call carries `X-Request-Id`, a new id per call. The REST write handlers (`RepositoryApiRoutes.transactional`) carry a write out once per requester (the remote transactions' owner key), id, method and address (the path as the client sent it, with the query string): the answer of a write that succeeded is kept for two minutes (`IdempotentWrites`), and the same call again gets it without being carried out; a copy arriving while the first runs waits for it. The same id on another method or address is another call, and is carried out: a client that breaks the rule of one id per call sees both writes made, not one silently skipped. A write that failed left nothing behind (its transaction rolled back, or the remote transaction it joined is doomed) and is not kept: the same call again is carried out.
- **The JVM transport sends each call once** (`retryOnConnectionFailure(false)`), keeping a pooled connection idle for less than the server does; a call with no answer rises as `NoResponseException`.

## Consequences

- An HTTP client's own retry, the browser's included, cannot make a write twice; the guarantee is the server's, whatever the client.
- The answers live in the instance's memory, which suffices because an API client stays on one instance (routed by `X-Client-Id`, [running several instances](../running-several-instances.md)) and a copy comes right after the first. A requester with no owner key (security off and no `X-Client-Id`) gets no such guarantee.
- A begin whose answer was lost no longer holds a connection until the reaper, unless the rollback is lost too.
- The begin's body changed: a client that sends `{}` is refused (400). Every client of this project goes through `RestTransactionService`.
