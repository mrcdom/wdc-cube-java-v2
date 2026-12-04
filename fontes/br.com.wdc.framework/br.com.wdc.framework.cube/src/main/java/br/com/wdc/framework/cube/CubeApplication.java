package br.com.wdc.framework.cube;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.Map;

import br.com.wdc.framework.commons.log.Log;
import br.com.wdc.framework.commons.storage.ClientStorage;

public abstract class CubeApplication {
    
    private static final Log LOG = Log.getLogger(CubeApplication.class.getSimpleName());

	protected Map<Integer, CubePresenter> presenterMap;

	protected Map<String, Object> attributeMap;

	protected CubePlace lastPlace;

	protected String fragment;

	/**
	 * The turn of the actions of this application ({@link #runExclusively}). A monitor and its {@code wait}, not a
	 * {@code java.util.concurrent} lock, because the same presenters run in the browser under TeaVM, whose threads
	 * support monitors and nothing else.
	 */
	private final Object actionMonitor = new Object();

	/** The thread of the action in progress, and how deep it is in actions that run others; {@code null} when none runs. */
	private Thread actionThread;
	private int actionDepth;

	/** The turns, given in the order actions arrive: the next one to give, and the one that may run now. */
	private long nextTurn;
	private long turnNow;

	protected CubeApplication() {
		this.presenterMap = this.createPresenterMap();
		this.attributeMap = this.createAttributeMap();
	}

	public void release() {
		var presenterIds = new ArrayList<Integer>();
		presenterIds.addAll(presenterMap.keySet());

		presenterIds.sort(Comparator.reverseOrder());

		for (var presenterId : presenterIds) {
			var presenter = presenterMap.remove(presenterId);
			if (presenter != null) {
				try {
					presenter.release();
				} catch (Exception caught) {
				    LOG.error("releasing " + presenter.getClass() + ": " + caught.getMessage());
				}
			}
		}

		this.presenterMap.clear();
	}

	/**
	 * Runs the body of an action, one at a time per application: an action that starts while another one runs (two
	 * clicks on "Buy" while the first waits on the network) waits for it. No action sees another one's state halfway,
	 * and a double click makes two purchases one after the other, never interleaved. The actions that wait run in the
	 * order they arrived: a click and then Back run in that order. An action that runs another one, on the same thread,
	 * runs it at once.
	 */
	public final void runExclusively(Runnable body) {
		synchronized (this.actionMonitor) {
			var current = Thread.currentThread();
			if (this.actionThread == current) {
				this.actionDepth++;
			} else {
				this.waitTurn(current, 1);
			}
		}
		try {
			body.run();
		} finally {
			synchronized (this.actionMonitor) {
				if (--this.actionDepth == 0) {
					this.giveTurn();
				}
			}
		}
	}

	/**
	 * Waits, inside an action, for an answer another action gives — the click on an "Are you sure?" dialog — and returns
	 * it. Meanwhile the action lets the others run: the click that answers, Back, a push. Once the answer is given, the
	 * action waits for its turn again, behind the ones that arrived before, and goes on. What it read before waiting may
	 * have changed by then: the page it asked from may be gone (its presenter released, which should give the answer
	 * that cancels).
	 *
	 * <p>
	 * Not inside a navigation: a navigation is one step, and the actions that ran while it waited would change what it is
	 * composing.
	 * </p>
	 *
	 * @throws IllegalStateException outside an action of this application, or inside a navigation
	 */
	public final <T> T await(Answer<T> answer) {
		synchronized (this.actionMonitor) {
			var current = Thread.currentThread();
			if (this.actionThread != current) {
				throw new IllegalStateException("await is for the thread of an action of this application");
			}
			if (this.navigation != null) {
				throw new IllegalStateException("An action cannot wait for an answer inside a navigation");
			}
			answer.whenDone(() -> {
				synchronized (this.actionMonitor) {
					this.actionMonitor.notifyAll();
				}
			});
			var depth = this.actionDepth;
			this.giveTurn();
			var interrupted = false;
			while (!answer.isDone()) {
				try {
					this.actionMonitor.wait();
				} catch (InterruptedException e) {
					interrupted = true;
				}
			}
			this.waitTurn(current, depth);
			if (interrupted) {
				current.interrupt();
			}
		}
		return answer.value();
	}

	/** Takes a turn and waits for it; holding the monitor. */
	private void waitTurn(Thread current, int depth) {
		var turn = this.nextTurn++;
		var interrupted = false;
		while (this.actionThread != null || turn != this.turnNow) {
			try {
				this.actionMonitor.wait();
			} catch (InterruptedException e) {
				interrupted = true;
			}
		}
		this.actionThread = current;
		this.actionDepth = depth;
		if (interrupted) {
			current.interrupt();
		}
	}

	/** The action in progress lets go: the next turn may run; holding the monitor. */
	private void giveTurn() {
		this.actionThread = null;
		this.actionDepth = 0;
		this.turnNow++;
		this.actionMonitor.notifyAll();
	}

	/**
	 * Runs {@code effect} once the navigation in progress is accepted, after its composition took the place of the old
	 * one; at once when no navigation runs. A navigation that fails never runs it, so what the journal brings back finds
	 * everything outside the props as it was. For what a navigation starts or stops outside the props: a timer, a
	 * subscription, a load whose answer comes later.
	 *
	 * <p>
	 * The effects run in the order they were asked for, with no navigation in progress: what they change in the props is
	 * not journaled, and a navigation they ask for is a navigation of its own. A failure of one does not stop the others;
	 * the first reaches the caller of the navigation, as a failure of the history does, with the composition kept.
	 * </p>
	 */
	public final void afterCommit(Runnable effect) {
		var running = this.navigation;
		if (running == null || !running.addEffect(effect)) {
			effect.run();
		}
	}

	public CubePlace getLastPlace() {
		return this.lastPlace;
	}

	public String getFragment() {
		return this.fragment;
	}

	public void setFragment(String fragment) {
		this.fragment = fragment;
	}

	public void publishParameters(CubeIntent intent) {
		for (var presenter : this.presenterMap.values()) {
			presenter.publishParameters(intent);
		}
	}

	public void commitComputedState() {
		for (var presenter : this.presenterMap.values()) {
			try {
				presenter.commitComputedState();
			} catch (Exception caught) {
			    LOG.error("Processing " + presenter.getClass().getSimpleName() + ": " + caught.getMessage());
			}
		}
	}

	public CubeIntent newIntent() {
		var place = new CubeIntent();
		place.setPlace(this.lastPlace);
		this.publishParameters(place);
		return place;
	}

	CubeNavigation<?> navigation;

	/** Checks, in tests, that each navigation could be undone ({@link UndoProbe}); {@code null} otherwise. */
	NavigationProbe probe;

	/** What a navigation calls before it starts, when a probe is installed. */
	interface NavigationProbe {

		void beforeNavigation(CubeApplication app, CubePlace target, CubeIntent intent);
	}

	/**
	 * Goes to the place, walking its path from the root. {@code false} when some presenter interrupted the walk. When it
	 * fails, the composition from before comes back as it was before the failure is thrown (see {@link CubeNavigation}).
	 */
	public boolean navigate(CubePlace target, CubeIntent intent) {
		var probe = this.probe;
		if (probe != null && this.navigation == null) {
			probe.beforeNavigation(this, target, intent);
		}
		return this.newNavigation().execute(target, intent);
	}

	/** Goes to the place named in the address ({@code name?param=value}). */
	public boolean go(String address) {
		return this.go(CubeIntent.parse(address));
	}

	/** Goes to the intent's place, resolving it by name in the place tree; an unknown name goes to the root. */
	public boolean go(CubeIntent intent) {
		var place = this.resolvePlace(intent.getPlace());
		intent.setPlace(place);
		return this.navigate(place, intent);
	}

	/** The place of the tree with the same name; the root when there is none. */
	public CubePlace resolvePlace(CubePlace place) {
		var root = this.getRootPlace();
		if (place == null) {
			return root;
		}
		if (!place.isUnresolved()) {
			return place;
		}
		var found = root.find(place.getName());
		return found != null ? found : root;
	}

	CubeNavigation<?> newNavigation() {
        if (this.navigation != null) {
            // checked before interrupting: the navigation in progress then rolls back and gives its slot back
            if (this.navigation.reflowCount > 10) {
                throw new IllegalStateException("Navigation recursion detected");
            }

            this.navigation.interrupt();

            var newContext = new CubeNavigation<>(this);
            newContext.reflowCount = this.navigation.reflowCount + 1;

            // Migrate created presenters from interrupted navigation
            newContext.newPresenterMap.putAll(this.navigation.newPresenterMap);
            // and its journal: a failure goes back to the composition from before the first navigation
            newContext.journal = this.navigation.journal;
            // and what waits for the commit
            newContext.effects = this.navigation.effects;
            // and, for a probe, that it must not commit
            newContext.trial = this.navigation.trial;

            this.navigation = newContext;
            return newContext;
        } else {
            var newContext = new CubeNavigation<>(this);
            this.navigation = newContext;
            return newContext;
        }
	}

	// Abstract

	public abstract CubePlace getRootPlace();

	public abstract void updateHistory();

	/** Session storage — in-memory, lives while the app instance is active. */
	public abstract ClientStorage clientSessionStore();

	/** Persistent storage — survives restarts; call {@code .secure()} for secure backing. */
	public abstract ClientStorage clientPersistentStore();
	
	protected abstract Map<Integer, CubePresenter> createPresenterMap();

	/**
	 * Factory for the attribute map. Override to return a thread-safe map
	 * in multi-threaded environments (e.g. ConcurrentHashMap).
	 */
	protected Map<String, Object> createAttributeMap() {
		return new java.util.HashMap<>();
	}

	/** A failure nobody handled, such as one caught by a guarded action. Logs it; the application may also show it. */
	public void alertUnexpectedError(String message, Throwable error) {
		LOG.error(message, error);
	}
}
