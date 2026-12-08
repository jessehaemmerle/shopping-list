import { createHash } from "node:crypto";

/** SHA-256 of a high-entropy token, base64url. Used to store session tokens. */
export function hashToken(token: string): string {
  return createHash("sha256").update(token, "utf8").digest("base64url");
}
