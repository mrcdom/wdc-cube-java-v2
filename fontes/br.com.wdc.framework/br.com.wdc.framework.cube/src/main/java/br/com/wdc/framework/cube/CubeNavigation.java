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

    private CubeIntent sourceIntent;

    private boolean notInterruped;

    /** Putting back the presenters that were there, after a failure. */
    private boolean restoring;

    /** The last navigation a presenter asked for while being put back: it runs once this one has ended. */
    private CubePlace askedPlace;
    private CubeIntent askedIntent;

    /** Runs after a failed navigation: it gets no follow-up of its own. */
    private boolean followUp;

    @SuppressWarnings("unchecked")
    public CubeNavigation(CubeApplication app) {
        this.reflowCount = 1;
        this.notInterruped = true;
        this.app = (T) app;
        this.curPresenterMap = app.presenterMap;
        this.newPresenterMap = new HashMap<>();

        this.sourceIntent = app.newIntent();
    }

    /**
     * Walks the path from the root down to the target place, applying the intent to each presenter.
     *
     * <p>
     * When it fails, with any {@link Throwable}, and was not interrupted, it puts back the presenters that were there,
     * releases the ones it created and gives its slot back before throwing the failure again. A presenter being put
     * back may ask for a navigation (a guard does); that one runs then, once, and a failure of it goes with the
     * original one, suppressed.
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
                commit(nextPresenters);
            }
            return result;
        } catch (Throwable caught) {
            if (notInterruped) {
                rollback(caught);
                runFollowUp(caught);
            }
            throw Rethrow.asRuntimeException(caught);
        }
    }

    public void interrupt() {
        this.notInterruped = false;
    }

    boolean isRestoring() {
        return this.restoring;
    }

    void askedWhileRestoring(CubePlace place, CubeIntent intent) {
        if (this.followUp) {
            LOG.debug("Navigation to " + place + " asked while a follow-up was failing: dropped");
            return;
        }
        this.askedPlace = place;
        this.askedIntent = intent;
    }

    private void runFollowUp(Throwable caught) {
        var place = this.askedPlace;
        var intent = this.askedIntent;
        this.askedPlace = null;
        this.askedIntent = null;
        if (place == null) {
            return;
        }
        try {
            var next = this.app.newNavigation();
            next.followUp = true;
            next.execute(place, intent);
        } catch (Throwable followUpFailed) {
            if (followUpFailed != caught) {
                caught.addSuppressed(followUpFailed);
            }
        }
    }

    private void rollback(Throwable caught) {
        this.restoring = true;
        try {
            var presenterIds = new ArrayList<Integer>();
            presenterIds.addAll(this.curPresenterMap.keySet());
            presenterIds.sort(Comparator.naturalOrder());

            for (int i = 0, iLast = presenterIds.size() - 1; i <= iLast; i++) {
                var presenterId = presenterIds.get(i);
                try {
                    this.newPresenterMap.remove(presenterId);

                    var presenter = this.curPresenterMap.get(presenterId);
                    if (presenter != null) {
                        presenter.applyParameters(this.sourceIntent, false, i == iLast);
                    } else {
                        LOG.debug("Missing presenter for ID=" + presenterId);
                    }
                } catch (Exception otherCaught) {
                    LOG.debug("Restoring the source state of presenter " + presenterId + " failed", otherCaught);
                    caught.addSuppressed(otherCaught);
                }
            }

            if (this.newPresenterMap.size() > 0) {
                releasePresenters(this.newPresenterMap);
                this.newPresenterMap.clear();
            }
        } finally {
            this.restoring = false;
            this.app.updateHistory();
            this.app.navigation = null;
        }
    }

    private void commit(List<PresenterHolder> nextPresenters) {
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
            this.app.navigation = null;
            this.app.updateHistory();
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

    private static class PresenterHolder {
        Integer id;
        CubePlace place;
        CubePresenter presenter;
        boolean initialize;
        boolean deepst;
    }
}