# 0039. What a failed navigation cannot undo waits for its commit

- **Date:** 2026-12-04
- **Status:** Accepted; amends [0037](0037-a-failed-navigation-is-undone-not-walked-back.md), and replaces the plain monitor of [0021](0021-actions-run-one-at-a-time.md)

## Context

[0037](0037-a-failed-navigation-is-undone-not-walked-back.md) undoes a failed navigation with a journal of the props, under a contract: whatever a navigation changes outside the props is not undone.

To find where that breaks, a TodoMVC with several lists was built on the framework, as an application would be written from the documentation. It lives in the tests of `framework.cube`, package `todomvc`. Its requirements push toward the risky patterns:
- a list shows at once with a skeleton, and its load does not hold the navigation;
- a sprint clock ticks every second;
- the rows have countdowns;
- the new todo field is mirrored without a redraw;
- deleting waits for an "Are you sure?" dialog;
- pushes from other users arrive at any time;
- the session expires;
- any presenter may emit a notice.

Sixteen scenarios inject a failure, and a delay where it matters, then check four things: the screen, the address, the presenter's own state, and the next navigation. On the framework as it was, seven failed:
- **Clock and countdowns.** A timer stopped by the navigation stayed stopped once its props came back. The sprint clock and the countdowns froze on screen.
- **Load answers.** The token of a load, a prop counted up, came back with the rollback and was handed out again. The late answer of the undone load passed for the next one, and showed one list's todos under another.
- **The new todo field.** What the user typed during the navigation was replaced by the value from before it.
- **The delete dialog.** The action held the turn while it waited for the answer, and the click that answers needed that turn: a deadlock. Back and the paint waited behind it too.
- **Notices.** A notice emitted during the navigation, explaining a partial problem, was undone along with it.
- **A list changed in place.** It stayed changed after the rollback, silently.

Events waiting for a slow action ran in order only because HotSpot's monitor happens to queue in order. Nothing promised it, and a monitor's `wait`, needed for the dialog, promises nothing at all.

## Decision

**What a failed navigation cannot undo does not happen before its commit, and the journal takes back only what the navigation wrote.**

- **Effects wait for the commit.** `CubeApplication.afterCommit(effect)` runs the effect once the navigation in progress is accepted. With no navigation running, it runs at once.
  - A navigation that fails never runs it.
  - A redirect inherits it, as it inherits the journal.
  - A release on the way back runs its effects at once.
  - Effects run with no navigation in progress: what they set is not journaled. Starting or stopping a timer, a subscription, or a load goes through it.
- **The journal takes back only what the navigation still holds.** A prop written since then by `setSilently` keeps that value. `setSilently` is how a view writes back what the user types: no redraw, outside the journal.
- **Kept props.** `Scope.keptProp(...)` makes a prop a failed navigation leaves as it set it. It holds what is said to the user (a notice, a count of notices), which is not part of the composition.
- **A prop keeps a collection as an unmodifiable copy.** A list, a set or a map changed in place is refused through `get()`, and through the reference it was set from it never reaches the prop. In both cases it shows up on the normal path, not only when a navigation fails.
- **A prop changed on another thread while a navigation runs is refused** with an `IllegalStateException`. Such a change would be undone with a navigation it is not part of. The way in is an action.
- **The actions take turns in the order they arrive.** `runExclusively` hands out turns on a monitor, still TeaVM's only primitive.
  - `CubeApplication.await(answer)` waits, inside an action, for an `Answer` that another action gives. Meanwhile it lets the other actions run: the click that answers, Back, a push. It then waits for its turn again.
  - It is refused inside a navigation, which is one step.
- **An undo probe, for tests, brings the journal's rules to the normal path.** `UndoProbe.install(app)` tries each navigation before it runs. The trial fails at its last moment and is undone. The probe pictures the state the live presenters hold before and after: their fields, the scopes and their props, collections, and the application's own objects, field by field. Whatever did not come back is reported, so any test that navigates exercises the way back, with no failure injected.

## Consequences

- All sixteen scenarios pass, and the framework's own tests cover each mechanism (`FailedNavigationTest`, `OneActionAtATimeTest`, `PropTest`).
- What remains a rule, and how a developer finds it broken:
  - **A private field changed by a reused presenter in `applyParameters`** is not undone (0037). The undo probe reports it in any test that navigates.
  - **A value changed in place inside a prop** (a field of a struct, not a collection) is not undone. Replace it. The undo probe reports it.
  - **A timer or subscription a navigation stops or replaces outside `afterCommit`** shows in the presenter's fields, and the undo probe reports it. A timer whose handle no presenter keeps escapes it.
  - **The token of a load is in a prop, and its values come from a counter that is never brought back.** A token counted up from the prop is handed out twice after a rollback. A test with a late answer catches it.
  - **An awaiting action rereads what it depends on when it resumes.** The page it asked from may be gone. A presenter released while an answer is pending gives the answer that cancels.
  - **The first navigation that fails composes nothing**, since there was nothing before it. The host goes elsewhere: the root, or an error page.
  - **An `Error` in a navigation inside an action is undone**, like any failure. The guard of the action does not catch it, so it reaches the host without the toast of an unexpected error.
- A slow action still delays the events behind it, in their order. It shows its own progress in its props: the remote host's immediate flush and a browser's paint show it meanwhile.

## Alternatives considered

- **Rollback by reconstruction** (reapplying the source address, with the navigation a guard asks for deferred until the way back ends): the first version of 0037. It was run against the same scenarios (branch `experiment/rollback-by-reconstruction`). It passes most of them, but:
  - it gives up the exact way back;
  - when the network falls during the navigation, it cannot rebuild the source and leaves the application on the target, while the caller is told the navigation failed;
  - it runs `applyParameters` with an intent the normal path never produces, and a failure there is suppressed while the presenters below compose into the wrong slot.
- **Compensations registered by the presenter** (`onRollback(restartTimer)`). These run code on the way back, which is what 0037 removed. A compensation that fails leaves half of the way back done.
- **Filtering the answers of loads by whether the scope is still reachable.** That covers loads only, not timers or subscriptions, and the scope of a reused presenter is always reachable.
- **Making the dialog a place.** That rewrites the requirement: an action that waits for the user is a common shape, and without `await` it holds the turn of every other event.
