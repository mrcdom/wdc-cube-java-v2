import type { ScopeCoordinator } from "./ScopeCoordinator"
import { SecretValue, type BrowserScope, type FormMapType } from "./types"
import { BROWSER_VSID, CAUTHED, KEEP_ALIVE_INTERVAL } from "./constants"
import { PROTOCOL } from "./ChannelCrypto"

/** Set while the page reloads because the host refused its session (4001), until a handshake is answered. */
const RELOADED_FOR_4001 = "reloaded_for_4001"

export class FlushRequestContext {
  private readonly app: ScopeCoordinator
  private readonly onVisibilityChange = () => {
    if (!document.hidden && this.isReady()) {
      this.keepAliveNow()
    }
  }

  socket: WebSocket | null
  requestMap = new Map<number, FormMapType>()
  lastSentRequestId = -1
  requestCount = 0
  lastProcessedId = -1
  keepAliveHandler = 0
  pendingKeepAlive = 0
  private submittingTimer = 0
  private submittingTimeout = 0
  private readonly userRequestIds = new Set<number>()
  /** The connection is open and waits for the host's answer to its handshake: nothing else may go out. */
  private handshaking = false
  /** The first message after the handshake answer (the bootstrap) has not gone out yet. */
  private bootstrapPending = false
  /** The host refused this bridge's protocol version: no message goes out, no reconnection is tried. */
  outdated = false
  pendingStorage: Record<string, unknown> | null = null
  /** Incoming messages, handled one at a time, in order (the handshake answer is asynchronous). */
  private inbox: Promise<void> = Promise.resolve()
  /** Outgoing requests, one flush at a time, in order (ciphering a secret is asynchronous). */
  private outbox: Promise<void> = Promise.resolve()

  constructor(app: ScopeCoordinator) {
    this.app = app
    this.socket = null

    // Restore request counter from sessionStorage (survives F5)
    const savedSeq = sessionStorage.getItem("req_seq")
    if (savedSeq) {
      const parsed = Number.parseInt(savedSeq, 10)
      if (!Number.isNaN(parsed) && parsed > 0) {
        this.requestCount = parsed
      }
    }

    document.addEventListener("visibilitychange", this.onVisibilityChange)
  }

  submit(formMap: FormMapType, vsid: string, eventId: number, silent = false) {
    this.cancelPendingKeepAlive()

    formMap.requestId = this.requestCount++
    if (formMap.event) {
      formMap.event.push(vsid + ":" + eventId)
    } else {
      formMap.event = [vsid + ":" + eventId]
    }
    this.requestMap.set(formMap.requestId, formMap)

    if (!silent) {
      this.userRequestIds.add(formMap.requestId)
    }

    this.persistState()
    this.resetKeepAliveTimer()
    this.flush()
  }

  /** Sends what waits, after any flush still going out: the requests go in order. */
  flush() {
    this.outbox = this.outbox.then(() => this.flushNow()).catch(CAUTHED)
  }

  private async flushNow() {
    // NOSONAR: complexity is inherent to the WebSocket protocol handling
    const { socket, lastSentRequestId, requestCount, requestMap } = this

    if (!socket || !this.isReady()) {
      return
    }

    const requestObj: Record<string, unknown> = { event: [] }
    let hasData = false

    for (let i = lastSentRequestId + 1; i < requestCount; i++) {
      const requestItemObj = requestMap.get(i)
      if (!requestItemObj) {
        continue
      }

      for (const key of Object.keys(requestItemObj)) {
        const value = requestItemObj[key]
        if (value) {
          if (key === "event") {
            for (const item of value as string[]) {
              ;(requestObj.event as string[]).push(item)
            }
          } else {
            let formData = requestObj[key] as object
            if (!formData) {
              formData = {}
              requestObj[key] = formData
            }
            Object.assign(formData, value)
          }
        }
      }
      requestObj.requestId = i
      hasData = true
    }

    if (hasData || this.bootstrapPending) {
      // secrets ciphered now, with the key of the connection they go on
      await this.cipherSecrets(requestObj)
      if (this.socket !== socket || !this.isReady()) {
        return // the connection changed meanwhile: the next one's handshake flushes these again
      }
      if (hasData) {
        this.lastSentRequestId = requestObj.requestId as number
      }
      if (this.bootstrapPending) {
        this.addCurrentPath(requestObj)
      }
      this.bootstrapPending = false
      if (this.pendingStorage) {
        requestObj.storage = this.pendingStorage
        this.pendingStorage = null
      }
      socket.send(JSON.stringify(requestObj))
      if (this.userRequestIds.size > 0) {
        this.startSubmitting()
      }
    }
  }

  /**
   * The bootstrap carries the address the client is at (the browser view's `p.path`): a host that no longer has
   * the session — released, expired, or on another instance — makes it again at that address, not at the root.
   */
  private addCurrentPath(requestObj: Record<string, unknown>) {
    const path = this.app.path
    if (!path) {
      return
    }
    const form = (requestObj[BROWSER_VSID] as Record<string, unknown> | undefined) ?? {}
    if (form["p.path"] === undefined) {
      form["p.path"] = path
    }
    requestObj[BROWSER_VSID] = form
  }

  /** Ciphers, in place, each secret value of the request's form data with the current connection key. */
  private async cipherSecrets(requestObj: Record<string, unknown>) {
    for (const value of Object.values(requestObj)) {
      if (value && typeof value === "object" && !Array.isArray(value)) {
        const form = value as Record<string, unknown>
        for (const [name, field] of Object.entries(form)) {
          if (field instanceof SecretValue) {
            form[name] = await this.app.dataSecurity.b64Cipher(field.text)
          }
        }
      }
    }
  }

  /** The connection is open and its handshake is done. */
  private isReady() {
    return this.socket?.readyState === WebSocket.OPEN && !this.handshaking && !this.outdated
  }

  open(url: string) {
    if (this.outdated) {
      return
    }
    if (this.socket && (this.socket.readyState === WebSocket.OPEN || this.socket.readyState === WebSocket.CONNECTING)) {
      return
    }

    const app = this.app

    const socket = (this.socket = new WebSocket(url, ["wdc"]))
    ;(socket as unknown as Record<string, unknown>).withCredentials = true

    const handleDisconnect = (cause: unknown) => {
      if (this.socket !== socket) {
        return
      }
      this.socket = null
      this.handshaking = false
      app.isConnected = false
      this.stopKeepAliveChecks()
      this.userRequestIds.clear()
      this.stopSubmitting()
      if (!this.outdated) {
        app.reconnectController.reconnect(cause)
      }
    }

    socket.onopen = () => {
      app.isConnected = true
      this.handshaking = true
      this.bootstrapPending = false
      this.pendingStorage = null
      app.dataSecurity
        .beginHandshake()
        .then((hello) => {
          if (this.socket === socket && socket.readyState === WebSocket.OPEN) {
            socket.send(JSON.stringify(hello))
          }
        })
        .catch((error) => {
          CAUTHED(error)
          socket.close()
        })
    }

    socket.onerror = (error) => {
      handleDisconnect(error)
    }

    socket.onclose = (event: CloseEvent) => {
      if (this.socket !== socket) {
        return // a connection this bridge let go of already: what the host says on it is about no page
      }
      if (event.code === 4004) {
        // another tab or window took the session over: stop, and do not reconnect, which would take it back
        this.markOutdated(true)
        handleDisconnect(event)
        return
      }
      if (event.code === 4001) {
        // Session rejected by the server (reload_required): discard the stored app_id before reloading — otherwise
        // the reload reconnects with the same invalid id. If the new page's session is refused too, before any
        // handshake was answered, reloading again would loop: the page is out of date instead.
        if (sessionStorage.getItem(RELOADED_FOR_4001) !== null) {
          sessionStorage.removeItem(RELOADED_FOR_4001)
          this.markOutdated()
          handleDisconnect(event)
          return
        }
        sessionStorage.removeItem("app_id")
        sessionStorage.setItem(RELOADED_FOR_4001, "1")
        globalThis.location.reload()
        return
      }
      if (event.code === 4002) {
        this.markOutdated()
      }
      handleDisconnect(event)
    }

    socket.onmessage = (e) => {
      const data = e.data as string
      this.inbox = this.inbox
        .then(() => (this.socket === socket ? this.handleMessage(socket, data) : undefined))
        .catch(CAUTHED)
    }
  }

  /** The answer to the handshake: the connection's key, then the bootstrap; or the refusal of the version. */
  private async handleHandshakeAnswer(socket: WebSocket, answer: Record<string, unknown>) {
    if (answer.error === "unsupported-protocol") {
      this.markOutdated()
      return
    }
    if (answer.protocol !== PROTOCOL || typeof answer.serverKey !== "string") {
      throw new Error("Unexpected handshake answer: " + JSON.stringify(answer))
    }

    const app = this.app
    if (!(await app.dataSecurity.completeHandshake(answer.serverKey, app.id))) {
      return // a newer connection began its handshake meanwhile: this answer is for no connection
    }
    sessionStorage.removeItem(RELOADED_FOR_4001) // the session was taken: a later 4001 may reload again

    let storage: Record<string, unknown> | null = null
    try {
      storage = await app.buildBootstrapStorage()
    } catch (error) {
      CAUTHED(error) // the bootstrap goes out without the storage
    }
    if (this.socket !== socket) {
      return
    }
    this.handshaking = false
    this.bootstrapPending = true
    this.pendingStorage = storage
    this.initKeepAliveChecks()
    this.flush()
  }

  private async handleMessage(socket: WebSocket, data: string) {
    const app = this.app
    const response = JSON.parse(data)

    if (this.handshaking) {
      try {
        await this.handleHandshakeAnswer(socket, response)
      } catch (error) {
        CAUTHED(error)
        socket.close()
      }
      return
    }

    if (app.reconnectController.count > 0) {
      app.reconnectController.reset()
    }

    if (response.releasedViews) {
      app.viewGarbageCollector.release(response.releasedViews)
    }
    if (response.activeViews) {
      app.viewGarbageCollector.sweep(response.activeViews)
    }

    if (response.requestId != null) {
      for (let i = this.lastProcessedId + 1; i <= response.requestId; i++) {
        this.requestMap.delete(i)
        this.userRequestIds.delete(i)
        this.lastProcessedId = i
      }
    }

    if (response.uri) {
      app.path = response.uri
      const hashValue = `#${response.uri}`
      if (app.firstUriResponse || app.navigatingFromPopState) {
        app.firstUriResponse = false
        app.navigatingFromPopState = false
        globalThis.history.replaceState(null, "", hashValue)
      } else {
        globalThis.history.pushState(null, "", hashValue)
      }
    }

    if (response.scopes) {
      app.applyScopes(response.scopes)
    }

    if (response.storage) {
      await app.applyStorageDelta(response.storage as Record<string, unknown>)
    }

    this.flush()
    if (this.userRequestIds.size > 0) {
      this.startSubmitting()
    } else {
      this.stopSubmitting()
    }
  }

  /**
   * Stop, never reconnect, and tell the user: the host refused this bridge's protocol version, or (`replaced`) another
   * tab or window took the session over.
   */
  private markOutdated(replaced = false) {
    if (this.outdated) {
      return
    }
    this.outdated = true
    this.handshaking = false
    this.stopKeepAliveChecks()
    this.cancelPendingKeepAlive()
    this.userRequestIds.clear()
    this.stopSubmitting()
    this.app.reconnectController.close()
    this.app.showOutdated(replaced)
  }

  close() {
    if (this.socket) {
      this.socket.close()
      this.socket = null
    }
  }

  private initKeepAliveChecks() {
    this.stopKeepAliveChecks()
    this.keepAliveHandler = globalThis.setTimeout(this.keepAlive, KEEP_ALIVE_INTERVAL)
  }

  private stopKeepAliveChecks() {
    globalThis.clearTimeout(this.keepAliveHandler)
    this.keepAliveHandler = 0
  }

  private keepAliveNow() {
    this.cancelPendingKeepAlive()
    if (this.isReady()) {
      this.pendingKeepAlive = globalThis.setTimeout(() => {
        this.pendingKeepAlive = 0
        this.persistState()
        if (this.isReady()) {
          this.socket?.send(JSON.stringify({ ping: true }))
        }
      }, 80)
    }
  }

  private cancelPendingKeepAlive() {
    if (this.pendingKeepAlive !== 0) {
      globalThis.clearTimeout(this.pendingKeepAlive)
      this.pendingKeepAlive = 0
    }
  }

  private resetKeepAliveTimer() {
    if (this.keepAliveHandler !== 0) {
      this.stopKeepAliveChecks()
      this.keepAliveHandler = globalThis.setTimeout(this.keepAlive, KEEP_ALIVE_INTERVAL)
    }
  }

  private startSubmitting() {
    if (this.submittingTimer === 0) {
      this.submittingTimer = globalThis.setTimeout(() => {
        this.submittingTimer = 0
        this.applySubmitting(true)
      }, 200)
    }
    if (this.submittingTimeout === 0) {
      this.submittingTimeout = globalThis.setTimeout(() => {
        this.submittingTimeout = 0
        this.stopSubmitting()
      }, 15_000)
    }
  }

  private stopSubmitting() {
    if (this.submittingTimer !== 0) {
      globalThis.clearTimeout(this.submittingTimer)
      this.submittingTimer = 0
    }
    if (this.submittingTimeout !== 0) {
      globalThis.clearTimeout(this.submittingTimeout)
      this.submittingTimeout = 0
    }
    this.applySubmitting(false)
  }

  private applySubmitting(value: boolean) {
    const view = this.app.viewMap.get(BROWSER_VSID)
    if (view) {
      const scope = view.getValues() as BrowserScope
      if (scope.submitting !== value) {
        scope.submitting = value
        view.forceUpdate()
      }
    }
  }

  private persistState() {
    sessionStorage.setItem("req_seq", String(this.requestCount))
  }

  private readonly keepAlive = () => {
    this.stopKeepAliveChecks()
    this.keepAliveNow()
    this.keepAliveHandler = globalThis.setTimeout(this.keepAlive, KEEP_ALIVE_INTERVAL)
  }
}
