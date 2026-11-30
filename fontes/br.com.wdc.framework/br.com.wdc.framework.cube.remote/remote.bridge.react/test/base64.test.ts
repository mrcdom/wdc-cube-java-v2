/** The bridge's Base64: every byte round-trips, the RFC 4648 vectors, and what is not Base64 is refused. */
import { expect, test } from "vitest"

import Base64 from "@/utils/Base64"

test("every byte value round-trips", () => {
  const all = Uint8Array.from({ length: 768 }, (_, i) => i % 256)
  expect(Array.from(Base64.decode(Base64.encode(all)))).toEqual(Array.from(all))
})

test("the RFC 4648 vectors", () => {
  const vectors: [string, string][] = [
    ["", ""],
    ["f", "Zg=="],
    ["fo", "Zm8="],
    ["foo", "Zm9v"],
    ["foob", "Zm9vYg=="],
    ["fooba", "Zm9vYmE="],
    ["foobar", "Zm9vYmFy"],
  ]
  for (const [text, b64] of vectors) {
    const bytes = new TextEncoder().encode(text)
    expect(Base64.encode(bytes)).toBe(b64)
    expect(new TextDecoder().decode(Base64.decode(b64))).toBe(text)
  }
})

test("what is not Base64 is refused", () => {
  for (const garbled of ["Zm9v*", "@@@@", "Zm9vYg=a", "Zm9v\u00e9"]) {
    expect(() => Base64.decode(garbled), garbled).toThrow()
  }
})
