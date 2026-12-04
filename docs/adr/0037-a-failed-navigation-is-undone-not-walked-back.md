# 0037. A failed navigation is undone, not walked back

- **Date:** 2026-12-03
- **Status:** Accepted; amended by [0039](0039-what-a-failed-navigation-cannot-undo-waits-for-its-commit.md)

## Context

A failure while a navigation builds its composition is thrown to the point that asked for it (the `flip`), and the composition from before must come back first: a failed change of composition must not leave the application inconsistent.

`CubeNavigation` used to bring it back by walking back. It applied the source address to each presenter of the previous composition (`applyParameters(sourceIntent, false, …)`), from the root down. The way back went through the same rules as the way forward, and those rules may depend on data that changed in between.

When the Home failed right after a sign-in:
1. The sign-in had already set the user.
2. The rollback re-applied the open area, whose guard saw the user and redirected to the Home, in a navigation nested inside the rollback.
3. That navigation found the Home among the presenters the failed one had created, skipped its initialization and committed.
4. The rollback then released the Home that was now live. The user was left on a Home with no initialization and no cart.

Two more ways to a stuck application:
- the limit of chained redirects interrupted the navigation in progress, then threw an `AssertionError`;
- the rollback caught only `Exception`, so an `Error` left the navigation slot taken.

## Decision

**A failed navigation is undone: the composition from before comes back as it was, and no `applyParameters` runs on the way back.**

- **The composition lives in props.** A child hands its scope to its parent's slot, which puts it in one of the parent's props. What the views show is in props too. The slot knows how to compose, and the result of what it composed is in the parent's props.
- **A journal of the props, kept by the navigation.** Each navigation has a journal (`PropJournal`), and a redirect that interrupts it takes it over, so a failure goes back to the state before the first one. While the application has a navigation running, each prop of a scope of that application keeps there the value it had first. A prop reaches the application through its scope: the presenter that binds the scope hands it the application, and a segment or a row reaches it through the scope that holds it. Since the actions of an application run one at a time, there is no other navigation to tell apart, and nothing is tied to the thread.
- **On failure**, the presenters the navigation created are released, leaves first. Then every prop in the journal gets its first value back, last changed first. A restored prop tells its scope, like `set`, when the value restored differs from the current one, so what draws it is drawn again; an equal value is already drawn right. Then the slot is given back and the failure is thrown to the caller. Undoing the props puts back what the slots had composed before; the slots are not asked again.
- **On success**, the journal is dropped.
- **Any `Throwable`** of a navigation that was not interrupted takes this path. An interrupted navigation leaves it to the one that took its place.
- **The limit of redirects** is checked before the navigation in progress is interrupted, and throws an `IllegalStateException`. The navigation then fails like any other.

## Consequences

- The caller of a failed `flip` gets its failure with the composition from before, exactly. No guard or other data-dependent rule can lead elsewhere on the way back.
- **A contract for presenters and slots.** What a navigation changes in a presenter that is reused, and what a slot does when it composes, must live in props: the journal undoes only props. What lives elsewhere is not undone:
  - a private field set in `applyParameters`;
  - a listener or timer started when a child arrives;
  - a change to the application's attributes or to storage, or a call to the server.

  A presenter the failed navigation created is released, so its own `release()` undoes what it did. In the Store, the slots only set props, and the reused presenters keep in props what the address changes in them.
- A scope no presenter reaches is not recorded: one no presenter bound and that is not yet in a prop of one that is (a segment kept in a field of the presenter, set into the scope later). Set a segment into its prop before changing it, as the Store does.
- A prop of another application is not recorded, even on the same thread.
- A list in a prop changed in place, instead of replaced, is not recorded. The Store replaces its lists.
- [0039](0039-what-a-failed-navigation-cannot-undo-waits-for-its-commit.md) closes most of what this contract left to discipline: effects outside the props wait for the commit (`afterCommit`), a collection in a prop is an unmodifiable copy, what the view wrote meanwhile and the kept props are left, and a change on another thread is refused.
- Code that caught `AssertionError` for the redirect limit must catch `IllegalStateException`.
