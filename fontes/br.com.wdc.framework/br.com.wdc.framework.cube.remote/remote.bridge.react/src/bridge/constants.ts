export const NOOP_VOID = () => void 0 as void
export const NOOP_PROMISE_VOID = async () => void 0 as void

export const CAUTHED = (reason: unknown) => {
  console.error("Unexpected", reason)
}

export const BROWSER_VID = "7b32e816a191"
export const BROWSER_VSID = `${BROWSER_VID}:0`

// Keepalive interval to prevent "Idle Timeout" errors
// Reduced to 15 seconds to ensure WebSocket stays active while page is open
export const KEEP_ALIVE_INTERVAL = 15 * 1000

/** Event code of the browser view's alert OK. */
export const ON_ALERT_OK = 1

/** The default alert when the host refuses this bridge's protocol version. */
export const OUTDATED_MESSAGE = "This page is out of date. Reload it to continue."

/** The default alert when the session was opened in another tab or window, which took its connection over. */
export const REPLACED_MESSAGE = "This page was opened in another tab or window. Reload it to continue here."
