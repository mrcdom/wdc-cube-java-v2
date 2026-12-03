import React from "react"
import bridge, { type ViewProps } from "@root/bridge"
import { BaseViewClass } from "@root/utils/ViewUtils"
import GlobalSel from "@root/global-sel"
import { type Message, t, tm } from "@root/utils/I18n"
import { showErrorToast } from "@root/utils/Toast"

export type RootScope = {
  contentViewId?: string
  /** What the last unexpected error says. */
  errorMessage?: Message
  /** Counts the unexpected errors: a new count is a new toast; the scope sent again for another reason is not. */
  errorSeq?: number
}

class RootViewClass extends BaseViewClass<ViewProps, RootScope> {
  /** The count of the last unexpected error shown. */
  private shownErrorSeq = 0

  // :: Renderes

  override render({ className }: ViewProps) {
    const { scope } = this

    // An unexpected error: a toast over the content, once per error. The action that failed changed nothing, so the
    // content stays on the screen
    const errorSeq = scope.errorSeq ?? 0
    if (errorSeq !== this.shownErrorSeq) {
      this.shownErrorSeq = errorSeq
      if (scope.errorMessage) {
        showErrorToast(tm(scope.errorMessage))
      }
    }

    if (scope.contentViewId) {
      return bridge.createView(scope.contentViewId)
    }

    return (
      <div className={GlobalSel.alertError} style={{ margin: "16px" }}>
        <span className={GlobalSel.alertErrorIcon}>
          <i className="bi bi-exclamation-circle"></i>
        </span>
        <span className={GlobalSel.alertErrorText}>{t("home.missingContent")}</span>
      </div>
    )
  }
}

export default BaseViewClass.FC(RootViewClass, "f2d345c4a610")
