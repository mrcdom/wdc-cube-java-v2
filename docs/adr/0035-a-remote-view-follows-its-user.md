# 0035. A remote view follows its user

- **Date:** 2026-12-02
- **Status:** Accepted

## Context

Ending a user's sessions makes the API stop answering that user's tokens on every instance. That happens when the user's roles, login or password change, or the user is deleted (`AuthenticationService.endSessionsOf`).

A remote view has no such token. Its presenters run on the server, with the user (`Subject`) kept in the remote application's memory and the server's own repositories, so there is nothing for the server to refuse. Three gaps followed from that:

- **Remote views outlived the change.** A page signed in before the change stayed signed in as long as it was kept open, or reconnected within the session's life. It could see the user's purchases and receipts, and buy.
- **The persistent token outlived the change too.** It is a 30-day token, kept in the browser for "remember me". It signed the user in again after the password, roles or login changed; only the user's deletion stopped it, and a copied token could not be revoked short of changing the JWT secret.
- **Remote sign-ins left API sessions behind.** Each one opened a session of the API that nothing used, and so did each auto-login.

## Decision

**A remote view is signed out when its user is no longer what they signed in as.**

- **The user's stamp.** The stamp is one digest of the login, the roles and the password's verifier (`UserRepositoryImpl.sessionStampOf`). It changes when any of them does, and a password written again gets a new salt, so even the same password changes it.
  - The sign-in hands over the stamp of the very row the proof was checked against (`AuthResult.userStamp`). `CredentialsCheck` keeps it with the user (`Subject.stamp`).
  - It never leaves the server: the API's answer does not carry it, and a remote view's presenters run on the server.
- **A notice per user, after the commit.** `AuthenticationServiceImpl.endSessionsOf` gives `userSessionsEnded(userId)` once the change commits, or at once with no transaction around it.
  - It reaches this instance's listeners (`onUserSessionsEnded`) and the other instances over the mesh (`user-sessions-ended`).
  - A change rolled back signs no one out.
- **The remote host signs out only who changed.** Each live remote application is asked, as an action of its own after the one in progress (`StoreApplicationImpl.signOutUser`), to compare its user's stamp with the stamp now (`RootPresenter.signOutIfChanged`).
  - If they differ, the user is forgotten, with the cart and the persistent token, and the login is shown with "your account was changed".
  - A notice is only a cue. It names a user, not a moment, and may arrive late or twice, so a page signed in after the change stays signed in. A user that cannot be read (deleted) is signed out.
- **After missed notices, a check.** Whenever another instance connects over the mesh, every signed-in remote application checks its user's stamp against the database (`onNoticesMissed`).
- **The persistent token carries the stamp** of the user it was made for (claim `stp`). An auto-login whose user's stamp is not that one is refused: a new password, roles or login ends every persistent token made before.
- **A remote sign-in keeps no session of the API.** `AuthenticationService.holdsSession` is `false` on the server. `CredentialsCheck` and the auto-login end the session as soon as the password or the token is proven. A client's sign-in keeps its own, as before.

## Consequences

- A change of a user's password, roles or login through the API, or the user's deletion, reaches the user's remote views on every instance of the mesh, and their persistent tokens.
- The check after missed notices costs one read per signed-in remote view each time a connection between instances comes back.
- Roles or a login changed and changed back between the sign-in and a check pass unnoticed. A password written always shows, because of its new salt.
- A change made straight in the database reaches a remote view only at such a check, or at its next sign-in. It ends its persistent tokens at once.
- Vaadin and SWT run their presenters in their own processes, each with its own database and no API that changes users. Nothing of this applies to them.
- Without security there are no sessions and no stamps, and nothing of this applies.
