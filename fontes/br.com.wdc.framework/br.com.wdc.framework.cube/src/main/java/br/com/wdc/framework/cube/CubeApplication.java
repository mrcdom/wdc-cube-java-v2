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

	/** The monitor that makes the actions of this application run one at a time ({@link #runExclusively}). */
	private final Object actionMonitor = new Object();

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
	 * and a double click makes two purchases one after the other, never interleaved. An action that runs another one,
	 * on the same thread, runs it at once.
	 *
	 * <p>
	 * It is a {@code synchronized} block, not a {@code java.util.concurrent} lock, because the same presenters run in
	 * the browser under TeaVM, whose threads support monitors and nothing else.
	 * </p>
	 */
	public final void runExclusively(Runnable body) {
		synchronized (this.actionMonitor) {
			body.run();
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

	/** What the props held before the navigation in progress, and the redirects it led to, changed them. */
	private PropJournal journal;

	/** The journal of the navigation that starts: the one already open, when it is a redirect, or a new one. */
	final PropJournal openJournal() {
		if (this.journal == null) {
			this.journal = new PropJournal();
		}
		return this.journal;
	}

	/** Closes the journal, if it is still this one: the navigation ended, gone through or undone. */
	final void closeJournal(PropJournal ended) {
		if (this.journal == ended) {
			this.journal = null;
		}
	}

	/** The open journal, while a navigation runs; {@code null} otherwise. */
	final PropJournal journal() {
		return this.journal;
	}

	/**
	 * Goes to the place, walking its path from the root. {@code false} when some presenter interrupted the walk. When it
	 * fails, the composition from before comes back as it was before the failure is thrown (see {@link CubeNavigation}).
	 */
	public boolean navigate(CubePlace target, CubeIntent intent) {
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

	private CubeNavigation<?> newNavigation() {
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
