package br.com.wdc.store.view.remote.host;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.exception.ExceptionUtils;

import br.com.wdc.framework.commons.log.Log;
import br.com.wdc.framework.commons.storage.ClientStorage;
import br.com.wdc.framework.commons.util.Defer;
import br.com.wdc.framework.cube.CubeApplication;
import br.com.wdc.framework.cube.CubeIntent;
import br.com.wdc.framework.cube.CubePresenter;
import br.com.wdc.framework.cube.remote.RemoteAppSecurity;
import br.com.wdc.framework.cube.remote.RemoteApplication;
import br.com.wdc.framework.cube.remote.RemoteApplicationRegistry;
import br.com.wdc.framework.cube.remote.RemoteApplicationSupport;
import br.com.wdc.framework.cube.remote.RemoteDataSecurity;
import br.com.wdc.store.presentation.StoreApplication;

/**
 * Store-specific remote application implementation.
 * <p>
 * Extends {@link StoreApplication} (keeping presenter compatibility) and implements {@link RemoteApplication} by delegating to
 * {@link RemoteApplicationSupport}.
 */
public class StoreApplicationImpl extends StoreApplication implements RemoteApplication {

	private static final Log LOG = Log.getLogger(StoreApplicationImpl.class);

	private static RemoteAppSecurity appSecurity;
	private static RemoteApplicationRegistry<StoreApplicationImpl> registry;

	/**
	 * Initializes module-level references. Called once during bootstrap.
	 */
	public static void initialize(RemoteAppSecurity sec, RemoteApplicationRegistry<StoreApplicationImpl> reg) {
		appSecurity = sec;
		registry = reg;
	}

	public static RemoteApplicationRegistry<StoreApplicationImpl> getRegistry() {
		return registry;
	}

	// :: Instance fields

	private final RemoteApplicationSupport support;
	private final Defer cleanUp = new Defer();

	// :: Constructor

	public StoreApplicationImpl(String id) {
		this.support = new RemoteApplicationSupport(id, new HostCallbacks(), appSecurity);
		this.support.postConstruct(this);
	}

	@Override
	protected Map<Integer, CubePresenter> createPresenterMap() {
		return new ConcurrentHashMap<>();
	}

	@Override
	protected Map<String, Object> createAttributeMap() {
		return new ConcurrentHashMap<>();
	}

	// :: StoreApplication overrides

	@Override
	public boolean isAuthenticated() {
		return this.getSubject() != null;
	}

	@Override
	public String b64Cipher(String text) {
		return this.support.getDataSecurity().b64Cipher(text);
	}

	@Override
	public String b64Decipher(String b64Text) {
		return this.support.getDataSecurity().b64Decipher(b64Text);
	}

	@Override
	public String getClientIp() {
		return this.support.getClientIp();
	}

	@Override
	public ClientStorage clientSessionStore() {
		return this.support.getClientStorage().session();
	}

	@Override
	public ClientStorage clientPersistentStore() {
		return this.support.getClientStorage().persistent();
	}

	@Override
	public void updateHistory() {
		this.support.updateHistory();
	}

	// :: Lifecycle

	@Override
	public void release() {
		if (!this.support.release()) {
			return; // released already: a close, the expiry and a client gone elsewhere may each come to it
		}
		try {
			this.cleanUp.run();
			super.release();
		} catch (Exception caught) {
			LOG.error("Running removeInstanceAction", caught);
		} finally {
			registry.remove(this.getId(), this);
			LOG.info("Application removed: {}", RemoteAppSecurity.logName(this.getId()));
		}
	}

	// :: The user changed

	/**
	 * The sessions of {@code userId} were ended: if that is the user here, and they are no longer what they signed in
	 * as, the user is forgotten and the page goes to the login, saying their account changed. As an action of this
	 * application, after the one in progress — a sign-in that started before the change is checked once it ends. The
	 * notice names a user, not a moment, and may arrive late: a page signed in after the change stays signed in.
	 */
	public void signOutUser(long userId) {
		this.support.runAsAction(() -> {
			var subject = this.getSubject();
			if (subject != null && subject.getId() != null && subject.getId() == userId) {
				this.getRootPresenter().signOutIfChanged();
			}
		});
	}

	/** Notices may have been missed: the user here is checked against what they signed in as. */
	public void signOutUserIfChanged() {
		this.support.runAsAction(() -> {
			if (this.getSubject() != null) {
				this.getRootPresenter().signOutIfChanged();
			}
		});
	}

	// :: RemoteApplication interface

	@Override
	public RemoteApplicationSupport getSupport() {
		return this.support;
	}

	// :: Factory (used by RemoteApplicationRegistry)

	@SuppressWarnings("unchecked")
	public static StoreApplicationImpl createApp(String appId, Map<String, Object> request) {
		var app = new StoreApplicationImpl(appId);
		try {
			app.cleanUp.push(() -> registry.remove(appId, app));
			app.support.setTimeSpan(registry.getSessionTimeSpan());

			// The connection's key, before the bootstrap storage, which comes ciphered with it
			app.support.getDataSecurity().useKey((byte[]) request.get(RemoteDataSecurity.CHANNEL_KEY));

			// Populate client storage from bootstrap payload (both scopes)
			app.support.getClientStorage().loadFromBootstrap(request.get("storage"));

			var path = app.getFragment();
			var browserViewId = app.getSupport().getBrowserPresenter().getView().instanceId();

			Map<String, Object> browserFormData = (Map<String, Object>) request.get(browserViewId);
			if (browserFormData != null) {
				var requestPath = (String) browserFormData.get("p.path");
				if (StringUtils.isNotBlank(requestPath)) {
					path = requestPath;
				}
			}

			app.safeGo(path);
		} catch (Exception caught) {
			app.release();
			return ExceptionUtils.rethrow(caught);
		}
		return app;
	}

	// :: Host callbacks

	private class HostCallbacks implements RemoteApplicationSupport.Host {

		@Override
		public CubeApplication getCubeApp() {
			return StoreApplicationImpl.this;
		}

		@Override
		public RemoteApplicationRegistry<?> getRegistry() {
			return registry;
		}

		@Override
		public RemoteAppSecurity getAppSecurity() {
			return appSecurity;
		}

		@Override
		public void performGo(CubeIntent intent) {
			StoreApplicationImpl.this.go(intent);
		}

		@Override
		public boolean isAuthenticated() {
			return StoreApplicationImpl.this.isAuthenticated();
		}
	}
}
