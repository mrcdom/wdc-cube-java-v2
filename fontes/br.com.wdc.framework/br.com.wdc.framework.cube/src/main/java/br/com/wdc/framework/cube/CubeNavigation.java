package br.com.wdc.framework.cube;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import br.com.wdc.framework.commons.log.Log;
import br.com.wdc.framework.commons.util.Rethrow;

public class CubeNavigation<T extends CubeApplication> {

    private static final Log LOG = Log.getLogger(CubeNavigation.class.getSimpleName());

    protected final T app;

    protected final Map<Integer, CubePresenter> curPresenterMap;

    protected final Map<Integer, CubePresenter> newPresenterMap;

    protected int reflowCount;

    private CubePlace targetPlace;

    private boolean notInterruped;

    /**
     * What the props held before this navigation, or before the first of the redirects it belongs to, changed them:
     * handed to the navigation that interrupts this one, so a failure puts back the composition from before the first.
     */
    PropJournal journal;

    /** The composition was accepted: a failure from here on (a release, the history) is not undone. */
    private boolean committed;

    /** Going back: an effect asked for from here on (by a release) runs at once. */
    private boolean rollingBack;

    /**
     * What runs once the composition is accepted ({@link CubeApplication#afterCommit}); handed to the navigation that
     * interrupts this one, like the journal.
     */
    List<Runnable> effects = new ArrayList<>();

    /** A probe's trial ({@link UndoProbe}): everything but the commit, then undone as a failure would be. */
    boolean trial;

    /** The thread the navigation runs on: a prop changed on another one while it runs is refused. */
    final Thread thread = Thread.currentThread();

    @SuppressWarnings("unchecked")
    public CubeNavigation(CubeApplication app) {
        this.reflowCount = 1;
        this.notInterruped = true;
        this.app = (T) app;
        this.curPresenterMap = app.presenterMap;
        this.newPresenterMap = new HashMap<>();
        this.journal = new PropJournal();
    }

    /**
     * Walks the path from the root down to the target place, applying the intent to each presenter.
     *
     * <p>
     * When it fails, with any {@link Throwable}, and was not interrupted, the composition from before it comes back as it
     * was, without walking the places again: the presenters it created are released (leaves first), every prop it
     * changed gets its value back and is drawn again, and the slot is given back; then the failure is thrown to the
     * caller. No {@code applyParameters} runs on the way back, so no rule that depends on data can lead elsewhere. What
     * the navigation asked to run once it is accepted ({@link CubeApplication#afterCommit}) never runs. A failure once the
     * composition was accepted (releasing what it left out, the history, an effect) reaches the caller with the new
     * composition kept: it is not undone.
     * </p>
     */
    public boolean execute(CubePlace target, CubeIntent targetIntent) {
        try {
            if (target.isUnresolved()) {
                throw new IllegalArgumentException("Cannot navigate to the unresolved place " + target);
            }

            this.targetPlace = target;
            var steps = target.getPath();

            var result = true;
            var nextPresenters = new ArrayList<PresenterHolder>();

            for (int i = 0, iLast = steps.size() - 1; i <= iLast; i++) {
                var place = steps.get(i);
                var deepest = i == iLast;

                targetIntent.setPlace(place);

                var holder = new PresenterHolder();
                holder.id = place.getId();
                holder.place = place;
                holder.deepst = deepest;

                var presenter = curPresenterMap.get(place.getId());
                if (presenter == null) {
                    presenter = newPresenterMap.get(place.getId());
                }
                if (presenter == null) {
                    var newPresenter = place.createPresenter(this.app);
                    // bound by an AbstractPresenter when it is made; bound here too for one that implements
                    // CubePresenter itself
                    newPresenter.scope()
                            .attach(this.app);
                    newPresenterMap.put(place.getId(), newPresenter);
                    holder.presenter = newPresenter;
                    holder.initialize = true;
                } else {
                    holder.presenter = presenter;
                    holder.initialize = false;
                }

                nextPresenters.add(holder);

                var goAhead = holder.presenter.applyParameters(targetIntent, holder.initialize, holder.deepst);
                if (!goAhead || !notInterruped) {
                    result = false;
                    break;
                }
            }

            if (notInterruped) {
                if (this.trial) {
                    throw new TrialEnd();
                }
                commit(nextPresenters);
            }
            return result;
        } catch (Throwable caught) {
            if (notInterruped && !committed) {
                rollback(caught);
            }
            throw Rethrow.asRuntimeException(caught);
        }
    }

    public void interrupt() {
        this.notInterruped = false;
    }

    /** Keeps {@code effect} for the commit; {@code false} when the navigation is going back, and it should run at once. */
    boolean addEffect(Runnable effect) {
        if (this.rollingBack) {
            return false;
        }
        this.effects.add(effect);
        return true;
    }

    /**
     * A prop is about to change while this navigation runs: on its thread it goes to the journal; on another thread it
     * is refused, since that change would be undone with a navigation it is not part of, or interleave with it.
     */
    PropJournal journalFor(Scope scope) {
        if (Thread.currentThread() != this.thread) {
            throw new IllegalStateException("A prop of " + scope.getClass()
                    .getSimpleName()
                    + " changed on another thread while a navigation runs: change it in an action (runExclusively)");
        }
        return this.journal;
    }

    private void rollback(Throwable caught) {
        this.rollingBack = true;
        this.effects.clear();
        try {
            // The presenters made for the failed composition go first: what their release changes is undone too
            for (var presenterId : this.curPresenterMap.keySet()) {
                this.newPresenterMap.remove(presenterId);
            }
            if (!this.newPresenterMap.isEmpty()) {
                releasePresenters(this.newPresenterMap);
                this.newPresenterMap.clear();
            }
        } finally {
            try {
                this.journal.undo();
            } catch (RuntimeException undoFailed) {
                caught.addSuppressed(undoFailed);
            } finally {
                // the slot first: a history that fails must not leave the application thinking a navigation runs
                this.app.navigation = null;
                this.app.updateHistory();
            }
        }
    }

    private void commit(List<PresenterHolder> nextPresenters) {
        this.committed = true;
        try {
            // Build the final presenter map from accepted presenters
            var finalMap = new HashMap<Integer, CubePresenter>();
            for (var holder : nextPresenters) {
                finalMap.put(holder.id, holder.presenter);
                newPresenterMap.remove(holder.id);
                curPresenterMap.remove(holder.id);
            }

            // Release the presenters left out (leaf-first): the current ones off the new path, and the ones made here —
            // or by a navigation this one interrupted — that it did not keep
            newPresenterMap.putAll(curPresenterMap);
            releasePresenters(newPresenterMap);

            // Update the existing map in-place
            this.app.presenterMap.clear();
            this.app.presenterMap.putAll(finalMap);
        } finally {
            // where the composition ended: the target, or the presenter that stopped it (goAhead = false)
            this.app.lastPlace = nextPresenters.isEmpty()
                    ? this.targetPlace
                    : nextPresenters.get(nextPresenters.size() - 1).place;
            this.journal.discard();
            this.app.navigation = null;
            Throwable failed = null;
            try {
                this.app.updateHistory();
            } catch (RuntimeException | Error historyFailed) {
                failed = historyFailed;
            }
            runEffects(failed);
        }
    }

    /** Runs what waited for the commit, all of it; then throws {@code first}, or the first failure of an effect. */
    private void runEffects(Throwable first) {
        var toRun = new ArrayList<>(this.effects);
        this.effects.clear();
        for (var effect : toRun) {
            try {
                effect.run();
            } catch (RuntimeException | Error failed) {
                if (first == null) {
                    first = failed;
                } else {
                    first.addSuppressed(failed);
                }
            }
        }
        if (first != null) {
            throw Rethrow.asRuntimeException(first);
        }
    }

    private static void releasePresenters(Map<Integer, CubePresenter> presenterInstanceMap) {
        var presenterIds = new ArrayList<Integer>();
        for (var presenterId : presenterInstanceMap.keySet()) {
            presenterIds.add(presenterId);
        }

        presenterIds.sort(Comparator.reverseOrder());

        for (var presenterId : presenterIds) {
            var presenter = presenterInstanceMap.remove(presenterId);
            if (presenter != null) {
                try {
                    presenter.release();
                } catch (Exception caught) {
                    LOG.error("Releasing presenter: " + caught.getMessage());
                }
            }
        }
    }

    /** How a probe's trial ends: as a failure at the last moment, so that it is undone. */
    static final class TrialEnd extends RuntimeException {

        private static final long serialVersionUID = 1L;

        TrialEnd() {
            super("the trial of an undo probe", null, false, false);
        }
    }

    private static class PresenterHolder {
        Integer id;
        CubePlace place;
        CubePresenter presenter;
        boolean initialize;
        boolean deepst;
    }
}