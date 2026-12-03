import GlobalSel from "@root/global-sel"

/** How long a toast stays, in milliseconds. */
const TIMEOUT_MS = 8000

let container: HTMLElement | null = null

/** The toasts' place: fixed at the top center of the page, over whatever is drawn. */
function toastContainer(): HTMLElement {
  if (!container || !container.isConnected) {
    container = document.createElement("div")
    Object.assign(container.style, {
      position: "fixed",
      top: "16px",
      left: "50%",
      transform: "translateX(-50%)",
      zIndex: "1000",
      display: "flex",
      flexDirection: "column",
      gap: "8px",
      maxWidth: "min(90vw, 560px)",
    })
    document.body.appendChild(container)
  }
  return container
}

/**
 * Shows `message` as a passing error notice over the page. It lives outside React's tree: it closes by itself, and is
 * not drawn again when the view that asked for it is.
 */
export function showErrorToast(message: string) {
  if (!message) return
  const toast = document.createElement("div")
  toast.className = GlobalSel.alertError
  toast.setAttribute("role", "alert")
  const icon = document.createElement("span")
  icon.className = GlobalSel.alertErrorIcon
  icon.innerHTML = '<i class="bi bi-exclamation-circle"></i>'
  const text = document.createElement("span")
  text.className = GlobalSel.alertErrorText
  text.textContent = message
  toast.append(icon, text)
  toastContainer().appendChild(toast)
  setTimeout(() => toast.remove(), TIMEOUT_MS)
}
