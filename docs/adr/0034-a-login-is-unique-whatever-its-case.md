# 0034. A login is unique whatever its case

- **Date:** 2026-12-02
- **Status:** Accepted

## Context

`EN_USER.USERNAME` had an index, not a unique constraint, and a sign-in looked the user up by the login exactly as typed. Three things followed:

- **Two users could share a login.** "Admin" and "admin" were different users, and which one a lookup found was arbitrary.
- **The two shared one count of failed sign-ins and one set of challenges.** Those were already kept by the login trimmed and in lower case.
- **The made-up salt of an unknown user told whether a login existed.** That salt was worked out from the login in lower case, while the lookup took it as typed. So `challenge("admin")` and `challenge("ADMIN")` differed for a user that existed and matched for one that did not.

## Decision

**A login is unique whatever its case and the spaces around it.**

- **The key column.** `EN_USER.USERNAME_KEY` holds the login trimmed and in lower case (`UserRepositoryImpl.loginKey`), under a unique constraint (`UK_USER_LOGIN`). The repository writes it with every login it writes; a second user with the same login is refused as a value already taken (400).
- **Sign-in and limits.** A sign-in finds the user by the key. The made-up salt of an unknown user is worked out from the key, as are the count of failed sign-ins and the challenges, so every spelling of a login is answered alike.
- **Computed by the application.** The key is worked out by the application, not by the database: H2 and PostgreSQL differ in `LOWER` and `TRIM`, and a generated column would hold different keys on each.
- **Older databases.** `DBCreate` fills the column from the logins. If two of them are the same login, it changes nothing and stops the start, naming them; which user keeps the login is for whoever runs the database to decide.
- **The login as written stays.** `USERNAME` keeps the login as it was written, and that is what is shown.

## Consequences

- A user signs in with any case of the login.
- A database with clashing logins does not start until they are renamed.
- `EN_USER_SESSION.USERNAME` is as wide as the user's login (255); it held 100, and a longer login failed when its session was stored.
