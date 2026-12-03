# 0037. A failed navigation ends before what follows it

- **Date:** 2026-12-03
- **Status:** Accepted

## Context

When a navigation fails, `CubeNavigation` puts back the presenters that were there, applying the source address to each, and releases the ones it created. A presenter that is put back may itself ask for a navigation: the Store's guards do. The open area sends a signed-in user to the restricted one.

That is what happened when the Home failed to open right after a sign-in. The sign-in set the user and went to the Home, and the Home's initialization failed. The rollback put back the open area, which, with a user now, redirected to the Home in a navigation nested inside the rollback. The nested navigation found the Home among the presenters the failed one had created, skipped its initialization and committed. The rollback then went on and released the Home that was now live. The user was left on a Home with no initialization, no listeners and no cart, and the next action failed.

Two more ways for a navigation to leave the application stuck:

- the limit of chained redirects interrupted the navigation in progress and then threw an `AssertionError`;
- the rollback caught only `Exception`, so an `Error` left the navigation slot taken and the created presenters unreleased. Every later navigation then counted as a redirect of it and failed too.

## Decision

- **A navigation asked for by a presenter that is being put back does not start then.** `navigate` answers `false` and keeps the request. The request runs once the failed navigation has ended and given its slot back. If several are asked for, the last one runs.
- **That follow-up gets no follow-up of its own.** If it fails as well, the presenters it puts back may ask again; those requests are dropped. Its failure goes with the original one, suppressed. The caller of the failed navigation still gets the original failure.
- **Any `Throwable` from `applyParameters` rolls the navigation back** when the navigation was not interrupted: presenters restored, created ones released, slot given back, then the failure is thrown again. An interrupted navigation leaves this to the one that interrupted it.
- **The limit of redirects is checked before the navigation in progress is interrupted, and throws an `IllegalStateException`.** The navigation in progress then rolls back like any other failure.

## Consequences

- A Home that fails right after a sign-in leaves the open area live and the failure with the caller. The guard's redirect runs afterwards, and if it fails too, the failure is reported suppressed in the original. The application goes on answering.
- Code that caught `AssertionError` for the redirect limit must catch `IllegalStateException`.
