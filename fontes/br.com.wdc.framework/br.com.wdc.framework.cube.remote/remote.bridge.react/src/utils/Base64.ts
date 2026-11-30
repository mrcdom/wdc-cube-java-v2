/**
 * Base64 (RFC 4648, the standard alphabet, with padding) over the platform's `btoa`/`atob`, which refuse input that is
 * not Base64: a garbled server key or ciphered value fails here, saying why, instead of turning into wrong bytes that
 * fail later in the key import or the AES-GCM tag.
 */
const CHUNK = 0x8000

const Base64 = new (class {
  encode(binData: Uint8Array): string {
    let binary = ""
    for (let i = 0; i < binData.length; i += CHUNK) {
      binary += String.fromCharCode(...binData.subarray(i, i + CHUNK))
    }
    return btoa(binary)
  }

  /** @throws Error when the text is not Base64 */
  decode(base64String: string): Uint8Array {
    let binary: string
    try {
      binary = atob(base64String)
    } catch (cause) {
      throw new Error("Not Base64", { cause })
    }
    const bytes = new Uint8Array(binary.length)
    for (let i = 0; i < binary.length; i++) {
      bytes[i] = binary.charCodeAt(i)
    }
    return bytes
  }
})()

export default Base64
