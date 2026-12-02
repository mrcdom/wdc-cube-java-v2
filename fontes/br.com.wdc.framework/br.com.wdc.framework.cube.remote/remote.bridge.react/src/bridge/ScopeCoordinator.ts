import React from "react"
import * as LangUtils from "../utils/LangUtils"
import CookieConstructor from "universal-cookie"

import { SecretValue, type BrowserScope, type FormMapType, type IViewFactory } from "./types"
import { CAUTHED, BROWSER_VSID, ON_ALERT_OK, OUTDATED_MESSAGE, REPLACED_MESSAGE } from "./constants"
import type { ChannelCrypto } from "./ChannelCrypto"
import { ViewScope } from "./ViewScope"
import { DataSecurity } from "./DataSecurity"
import { FlushRequestContext } from "./FlushRequestContext"
import { ReconnectController } from "./ReconnectController"
import { ViewGarbageCollector } from "./ViewGarbageCollector"
import { ClientStorage, LocalStorageClientStorage, SessionStorageClientStorage } from "./ClientStorage"
import { EncryptedLocalStorage } from "./EncryptedLocalStorage"

const Cookie = new CookieConstructor()

export type BridgeOptions = {
  /** The alert shown when the host refuses this bridge's protocol version; its OK reloads the page. */
  outdatedMessage?: string
  /**
   * The alert shown when the session was opened in another tab or window, which took its connection over (close
   * 4004); its OK reloads the page.
   */
  replacedMessage?: string
  /** The channel cryptography; by default Web Crypto when the context has it, otherwise a pure JS one. */
  channelCrypto?: ChannelCrypto
}

export class ScopeCoordinator {
  readonly id: string

  /** Session-scoped storage: in-memory, lives while the tab is open. */
  readonly sessionStorage: ClientStorage
  /** Persistent-scoped storage: backed by localStorage, survives page reload. */
  readonly persistentStorage: ClientStorage

  readonly viewFactory = new Map<string, IViewFactory>()
  readonly viewMap = new Map<string, ViewScope>()

  formMap: FormMapType = {}

  isConnected = false
  path = ""
  baseWebSocketUtl = ""
  private popStateHandler: ((event: PopStateEvent) => void) | null = null
  navigatingFromPopState = false
  firstUriResponse = true

  readonly dataSecurity: DataSecurity
  readonly contextExchanger: FlushRequestContext
  readonly reconnectController: ReconnectController
  readonly viewGarbageCollector: ViewGarbageCollector
  private readonly outdatedMessage: string
  private readonly replacedMessage: string
  private readonly storagesReady: Promise<void>

  constructor(syncNamespace: string, options: BridgeOptions = {}) {
    this.dataSecurity = new DataSecurity(options.channelCrypto)
    this.outdatedMessage = options.outdatedMessage ?? OUTDATED_MESSAGE
    this.replacedMessage = options.replacedMessage ?? REPLACED_MESSAGE

    this.viewMap.set(BROWSER_VSID, new ViewScope(BROWSER_VSID))

    // syncNamespace (e.g. '~rr:') qualifies keys for WebSocket sync and isolates
    // the shell's data from other shells on the same origin.
    // .secure uses AES-GCM encryption via IndexedDB (shared across shells).
    const encryptedStorage = new EncryptedLocalStorage(syncNamespace)
    const encryptedSession = new EncryptedLocalStorage(syncNamespace, sessionStorage)
    this.sessionStorage = new SessionStorageClientStorage(syncNamespace, () => encryptedSession)
    this.persistentStorage = new LocalStorageClientStorage(syncNamespace, () => encryptedStorage)

    const appIdFromCookie = Cookie.get("app_id")
    if (appIdFromCookie) {
      Cookie.remove("app_id", { path: "/" })
    }

    let appId = sessionStorage.getItem("app_id")
    if (!appId) {
      appId = appIdFromCookie
      if (appId) {
        sessionStorage.setItem("app_id", appId)
      } else {
        appId = LangUtils.makeUniqueId() + ".fake"
      }
    }

    this.id = appId

    this.storagesReady = Promise.all([encryptedStorage.initialize(), encryptedSession.initialize()]).then(
      () => undefined,
      CAUTHED,
    )

    const contextPath = location.pathname.split("/")[1]

    this.baseWebSocketUtl =
      (document.location.protocol === "http:" ? "ws://" : "wss://") +
      document.location.host +
      "/" +
      (contextPath ?? "unknown")

    const slashPos = this.baseWebSocketUtl.indexOf("/", 10)
    if (slashPos != -1) {
      this.baseWebSocketUtl = this.baseWebSocketUtl.substring(0, slashPos)
    }

    this.contextExchanger = new FlushRequestContext(this)
    this.reconnectController = new ReconnectController(this)
    this.viewGarbageCollector = new ViewGarbageCollector(this)
  }

  getBaseWebSocketUrl() {
    return this.baseWebSocketUtl
  }

  registerView(viewId: string, factory: IViewFactory) {
    this.viewFactory.set(viewId, factory)
  }

  createView(vsid: string, props?: Record<string, unknown>) {
    const parts = vsid.split(/:/g)
    const viewCreator = this.viewFactory.get(parts[0])
    if (!viewCreator) {
      throw new Error(`No view registered for viewId: "${parts[0]}"`)
    }

    let viewScope = this.viewMap.get(vsid)
    if (!viewScope) {
      viewScope = new ViewScope(vsid)
      this.viewMap.set(vsid, viewScope)
    }

    return viewCreator(vsid, props ?? {})
  }

  connect() {
    this.reconnectController.checkNow()
  }

  bindView<T>(vsid: string) {
    let viewScope = this.viewMap.get(vsid)
    if (!viewScope) {
      viewScope = new ViewScope(vsid)
      this.viewMap.set(vsid, viewScope)
    }

    const [, setUpdateCount] = React.useState(0) // NOSONAR: bindView is called from function components only
    viewScope.forceUpdate = () => setUpdateCount((count) => count + 1)

    React.useEffect(() => {
      // NOSONAR: bindView is called from function components only
      this.viewGarbageCollector.mount(vsid)
      return () => {
        if (vsid !== BROWSER_VSID) {
          this.viewGarbageCollector.unmount(vsid)
        }
      }
    }, [])

    return { scope: viewScope.getValues() as T, viewScope }
  }

  onStart() {
    const action = async () => {
      // The secure storages are read before the bootstrap ciphers them
      await this.storagesReady

      this.assureContextExchangerIsConnected()

      // Listen for browser back/forward using raw popstate
      // (pushState/replaceState do NOT fire popstate — no loop)
      if (this.popStateHandler) {
        globalThis.removeEventListener("popstate", this.popStateHandler)
      }
      this.popStateHandler = () => {
        const hash = globalThis.location.hash
        const newPath = hash && hash.length > 1 ? hash.substring(1) : "/"
        if (this.path !== newPath) {
          this.navigatingFromPopState = true
          this.onHistoryChange(newPath)
        }
      }
      globalThis.addEventListener("popstate", this.popStateHandler)

      const hash = globalThis.location.hash
      this.path = hash && hash.length > 1 ? hash.substring(1) : "/"

      this.setFormField(BROWSER_VSID, "p.path", this.path)
      this.submit(BROWSER_VSID, -1)
    }

    action().catch(CAUTHED)
  }

  onStop() {
    if (this.popStateHandler) {
      globalThis.removeEventListener("popstate", this.popStateHandler)
      this.popStateHandler = null
    }
  }

  onHistoryChange(path: string) {
    this.setFormField(BROWSER_VSID, "p.path", path)
    this.submit(BROWSER_VSID, -2)
  }

  applyScopes(scopes: { "#": string }[]) {
    for (const scope of scopes) {
      if (!scope?.["#"]) {
        continue
      }
      const vsid = scope["#"]

      let viewScope = this.viewMap.get(vsid)
      if (!viewScope) {
        viewScope = new ViewScope(vsid)
        this.viewMap.set(vsid, viewScope)
      }

      viewScope.setValues(scope)
    }
  }

  submit(vsid: string, eventId: number) {
    if (this.contextExchanger.outdated) {
      if (vsid === BROWSER_VSID && eventId === ON_ALERT_OK) {
        globalThis.location.reload()
      }
      return
    }
    const oldFormMap = this.formMap
    this.formMap = {}
    const silent = vsid === BROWSER_VSID
    this.contextExchanger.submit(oldFormMap, vsid, eventId, silent)
  }

  submitSilent(vsid: string, eventId: number) {
    if (this.contextExchanger.outdated) {
      return
    }
    const oldFormMap = this.formMap
    this.formMap = {}
    this.contextExchanger.submit(oldFormMap, vsid, eventId, true)
  }

  /** A value that goes out ciphered with the key of the connection it goes on (a password). */
  setSecretFormField(vsid: string, fieldName: string, fieldValue: string) {
    this.setFormField(vsid, fieldName, new SecretValue(fieldValue))
  }

  setFormField(vsid: string, fieldName: string, fieldValue: unknown) {
    let formData = this.formMap[vsid] as Record<string, unknown>
    if (!formData) {
      formData = {}
      this.formMap[vsid] = formData
    }
    formData[fieldName] = fieldValue
  }

  readonly assureContextExchangerIsConnected = () => {
    this.contextExchanger.open(this.reconnectController.url)
  }

  /**
   * The bridge stopped: the host refused its protocol version, or another tab took its session over. The browser view
   * alerts that the page must be reloaded, saying why.
   */
  showOutdated(replaced = false) {
    const view = this.viewMap.get(BROWSER_VSID)
    if (!view) {
      return
    }
    const scope = view.getValues() as BrowserScope
    scope.outdated = true
    scope.error = undefined
    scope.submitting = false
    scope.alertId = -1
    scope.alertArgs = [replaced ? this.replacedMessage : this.outdatedMessage]
    view.forceUpdate()
  }

  /**
   * Builds the bootstrap `storage` map, the first message after the handshake answer.
   * All values are ciphered with the connection key.
   */
  async buildBootstrapStorage(): Promise<Record<string, unknown> | null> {
    const result: Record<string, unknown> = {}

    const addScope = async (scopeName: string, storage: ClientStorage) => {
      const entries = storage.all()
      const keys = Object.keys(entries)
      if (keys.length === 0) return
      const scoped: Record<string, string> = {}
      for (const key of keys) {
        scoped[key] = await this.dataSecurity.b64Cipher(entries[key])
      }
      result[scopeName] = scoped
    }

    await addScope("session", this.sessionStorage)
    await addScope("persistent", this.persistentStorage)
    await addScope("persistent-secure", this.persistentStorage.secure)

    return Object.keys(result).length > 0 ? result : null
  }

  /**
   * Applies a storage delta received from the server.
   * Values are deciphered; a `null`/empty value means removal. A value that does not
   * authenticate is refused (the key keeps what it had).
   */
  async applyStorageDelta(delta: Record<string, unknown>): Promise<void> {
    const applyScope = async (scope: Record<string, string> | undefined, storage: ClientStorage) => {
      if (!scope) return
      for (const [key, ciphered] of Object.entries(scope)) {
        if (!ciphered) {
          storage.remove(key)
          continue
        }
        try {
          storage.set(key, await this.dataSecurity.b64Decipher(ciphered))
        } catch (error) {
          CAUTHED(error)
        }
      }
    }

    await applyScope(delta["session"] as Record<string, string>, this.sessionStorage)
    await applyScope(delta["persistent"] as Record<string, string>, this.persistentStorage)
    await applyScope(delta["persistent-secure"] as Record<string, string>, this.persistentStorage.secure)
  }
}
