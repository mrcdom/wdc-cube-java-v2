import React from "react"

export type BrowserScope = {
  contentViewId?: string
  submitting?: boolean

  /** The host refused this bridge's protocol version: the alert's OK reloads the page. */
  outdated?: boolean

  /** Server alert: 0 = none, -1 = unexpected error */
  alertId?: number
  alertArgs?: string[]

  error?: {
    delay: number
    cause: unknown
    numAttempt: number
  }
}

export type IViewFactory = (vid: string, props: Record<string, unknown>) => React.ReactNode

export type ViewProps = {
  vsid: string
  className?: string
  style?: React.CSSProperties
}

export type ViewComponent = React.ComponentType<ViewProps> & { VIEW_ID: string }

export type FormMapType = {
  requestId?: number
  event?: string[]
} & Record<string, unknown>

/**
 * A form value that goes out ciphered with the connection key (a password): kept as typed until its request is sent,
 * and ciphered then, with the key of the connection it goes on. Ciphered when typed, a value queued while the
 * connection was down would carry the old connection's key, which the next handshake replaces: unreadable.
 */
export class SecretValue {
  constructor(readonly text: string) {}

  /** Never written as it is: a secret that reaches JSON.stringify without being ciphered is a bug. */
  toJSON(): never {
    throw new Error("A secret form value must be ciphered before it goes out")
  }

  toString() {
    return "SecretValue(***)"
  }
}
