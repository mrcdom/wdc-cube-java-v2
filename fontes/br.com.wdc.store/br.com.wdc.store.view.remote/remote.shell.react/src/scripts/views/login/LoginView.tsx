import React from "react"
import clsx from "clsx"
import bridge, { type ViewProps } from "@root/bridge"
import { BaseViewClass } from "@root/utils/ViewUtils"
import { Button, FieldLabel, Textfield } from "@root/swc"
import { type Message, t, tm } from "@root/utils/I18n"
import Sel from "./login-sel"

// :: Actions

const ON_LOGIN = 1

// :: View

export type LoginScope = {
  errorMessage?: Message
  loading?: boolean
}

class LoginViewClass extends BaseViewClass<ViewProps, LoginScope> {
  // :: Renderes

  override render({ className }: ViewProps) {
    const { scope } = this

    return (
      <div className={clsx(Sel.root, className)}>
        {/* Left decorative panel (hidden on mobile) */}
        <div className={clsx(Sel.leftPanel, Sel.mdShow)}>
          <div className={clsx(Sel.decoCircle, Sel.decoCircle1)} />
          <div className={clsx(Sel.decoCircle, Sel.decoCircle2)} />
          <div className={clsx(Sel.decoCircle, Sel.decoCircle3)} />
          <div className={Sel.contentCenter}>
            <div className={clsx(Sel.logoBoxLg, Sel.mb16)}>
              <i className={clsx("bi bi-bag-check", Sel.logoIconLg)}></i>
            </div>
            <h1 className={Sel.titleLg}>{t("app.name")}</h1>
            <p className={Sel.subtitleLg}>{t("app.tagline")}</p>
            <div className={Sel.featuresList}>
              <div className={Sel.featureRow}>
                <i className={clsx("bi bi-shield-check", Sel.featureIcon)}></i>
                <span className={Sel.featureText}>{t("login.featureSecureCheckout")}</span>
              </div>
              <div className={Sel.featureRow}>
                <i className={clsx("bi bi-truck", Sel.featureIcon)}></i>
                <span className={Sel.featureText}>{t("login.featureFastDelivery")}</span>
              </div>
              <div className={Sel.featureRow}>
                <i className={clsx("bi bi-arrow-repeat", Sel.featureIcon)}></i>
                <span className={Sel.featureText}>{t("login.featureReturns")}</span>
              </div>
            </div>
          </div>
        </div>

        {/* Right form panel */}
        <div className={Sel.formPanel}>
          <div className={Sel.formContent}>
            {/* Mobile header */}
            <div className={Sel.mobileLogo}>
              <div className={Sel.mobileCircle1} />
              <div className={Sel.mobileCircle2} />
              <div className={Sel.mobileContent}>
                <div className={Sel.logoBoxSm}>
                  <i className={clsx("bi bi-bag-check", Sel.iconSm)}></i>
                </div>
                <div className={Sel.mobileTitle}>{t("app.name")}</div>
                <div className={Sel.mobileSubtitle}>{t("app.tagline")}</div>
              </div>
            </div>

            {/* Welcome text */}
            <div className={Sel.welcomeWrap}>
              <h2 className={Sel.welcomeTitle}>{t("login.welcome")}</h2>
              <p className={Sel.welcomeSubtitle}>{t("login.subtitle")}</p>
            </div>

            {/* Error message */}
            {scope.errorMessage && (
              <div className={clsx(Sel.alertError, Sel.mb16)}>
                <span className={Sel.alertErrorIcon}>
                  <i className="bi bi-exclamation-circle"></i>
                </span>
                <span className={Sel.alertErrorText}>{tm(scope.errorMessage)}</span>
              </div>
            )}

            {/* User field */}
            <FieldLabel for="login-user" className={Sel.fieldLabel}>
              {t("login.username")}
            </FieldLabel>
            <Textfield
              id="login-user"
              autocomplete="username"
              placeholder={t("login.usernamePlaceholder")}
              className={Sel.field}
              disabled={scope.loading || undefined}
              ref={this.userFieldRef}
            ></Textfield>

            {/* Password field */}
            <FieldLabel for="login-password" className={Sel.fieldLabel}>
              {t("login.password")}
            </FieldLabel>
            <Textfield
              id="login-password"
              type="password"
              autocomplete="current-password"
              placeholder={t("login.passwordPlaceholder")}
              className={Sel.fieldPassword}
              disabled={scope.loading || undefined}
              ref={this.passFieldRef}
            ></Textfield>

            {/* Login button */}
            <Button
              variant="accent"
              size="l"
              className={Sel.enterBtn}
              disabled={scope.loading || undefined}
              pending={scope.loading || undefined}
              ref={this.btnRef}
            >
              {scope.loading ? t("login.signingIn") : t("login.signIn")}
            </Button>

            {/* Demo hint */}
            <div className={Sel.demoHint}>
              <span className={Sel.demoText}>{t("login.demoAccess")} </span>
              <span className={Sel.demoHighlight}>admin</span>
              <span className={Sel.demoText}> / </span>
              <span className={Sel.demoHighlight}>admin</span>
            </div>
          </div>
        </div>
      </div>
    )
  }

  // :: Refs and Event Handlers

  private userEl: HTMLElement | null = null
  private passEl: HTMLElement | null = null

  readonly userFieldRef = (el: HTMLElement | null) => {
    if (this.userEl) {
      this.userEl.removeEventListener("keydown", this.onKeyDown)
    }
    this.userEl = el
    if (el) {
      el.addEventListener("keydown", this.onKeyDown)
    }
  }

  readonly passFieldRef = (el: HTMLElement | null) => {
    if (this.passEl) {
      this.passEl.removeEventListener("keydown", this.onKeyDown)
    }
    this.passEl = el
    if (el) {
      el.addEventListener("keydown", this.onKeyDown)
    }
  }

  readonly btnRef = (el: HTMLElement | null) => {
    if (el) el.addEventListener("click", this.emitLogin)
  }

  private readonly onKeyDown = (e: Event) => {
    if ((e as KeyboardEvent).key === "Enter") {
      this.emitLogin()
    }
  }

  // :: Emissors

  readonly emitLogin = () => {
    const { vsid } = this
    const userEl = this.userEl! as HTMLInputElement
    const passEl = this.passEl! as HTMLInputElement

    const userName = userEl.value || ""
    const password = passEl.value || ""
    bridge.setFormField(vsid, "p.userName", userName)
    // ciphered with the connection key when its request goes out
    bridge.setSecretFormField(vsid, "p.password", password)
    bridge.submit(vsid, ON_LOGIN)
    passEl.value = ""
  }
}

export default BaseViewClass.FC(LoginViewClass, "c677cda52d14")
