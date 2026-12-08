import { createPrivateKey, sign, type KeyObject } from "node:crypto";
import { readFileSync } from "node:fs";
import { env } from "../../lib/env";
import { PUSH_TITLE_LOC_KEY, type PushMessage } from "./message";
import type { SendResult } from "./sender";

/** FCM HTTP v1 API with a service account (OAuth 2.0 JWT bearer), SPEC §5.5. */

export type FcmConfig = { projectId: string; clientEmail: string; key: KeyObject; tokenUri: string };

export function fcmConfigFromEnv(): FcmConfig | null {
  const path = env().FCM_SERVICE_ACCOUNT_PATH;
  if (!path) return null;
  const json = JSON.parse(readFileSync(path, "utf8")) as { project_id: string; client_email: string; private_key: string; token_uri?: string };
  return {
    projectId: json.project_id,
    clientEmail: json.client_email,
    key: createPrivateKey(json.private_key),
    tokenUri: json.token_uri ?? "https://oauth2.googleapis.com/token",
  };
}

const b64url = (data: string | Buffer) => Buffer.from(data).toString("base64url");

export function fcmAssertion(config: Pick<FcmConfig, "clientEmail" | "key" | "tokenUri">, nowSeconds = Math.floor(Date.now() / 1000)): string {
  const header = b64url(JSON.stringify({ alg: "RS256", typ: "JWT" }));
  const claims = b64url(
    JSON.stringify({
      iss: config.clientEmail,
      scope: "https://www.googleapis.com/auth/firebase.messaging",
      aud: config.tokenUri,
      iat: nowSeconds,
      exp: nowSeconds + 3600,
    }),
  );
  const signature = sign("sha256", Buffer.from(`${header}.${claims}`), config.key);
  return `${header}.${claims}.${b64url(signature)}`;
}

export function fcmMessage(deviceToken: string, message: PushMessage) {
  return {
    message: {
      token: deviceToken,
      notification: { title: message.title, body: message.body },
      android: {
        priority: "HIGH",
        notification: {
          channel_id: "new_items",
          title_loc_key: PUSH_TITLE_LOC_KEY,
          body_loc_key: message.locKey,
          body_loc_args: message.locArgs,
          tag: "new-items",
        },
      },
      data: { type: "new_items" },
    },
  };
}

export function interpretFcmResponse(status: number, body: string): SendResult {
  if (status === 200) return "ok";
  try {
    const parsed = JSON.parse(body) as { error?: { status?: string; details?: { errorCode?: string }[] } };
    if (parsed.error?.details?.some((d) => d.errorCode === "UNREGISTERED")) return "invalid_token";
  } catch {
    // fall through
  }
  return "error";
}

export class FcmClient {
  private access: { token: string; expiresAt: number } | null = null;

  constructor(private readonly config: FcmConfig) {}

  private async accessToken(): Promise<string> {
    if (this.access && this.access.expiresAt - 60_000 > Date.now()) return this.access.token;
    const res = await fetch(this.config.tokenUri, {
      method: "POST",
      headers: { "content-type": "application/x-www-form-urlencoded" },
      body: new URLSearchParams({ grant_type: "urn:ietf:params:oauth:grant-type:jwt-bearer", assertion: fcmAssertion(this.config) }),
      signal: AbortSignal.timeout(10_000),
    });
    if (!res.ok) throw new Error(`FCM token request failed: ${res.status}`);
    const json = (await res.json()) as { access_token: string; expires_in: number };
    this.access = { token: json.access_token, expiresAt: Date.now() + json.expires_in * 1000 };
    return json.access_token;
  }

  async send(deviceToken: string, message: PushMessage): Promise<SendResult> {
    try {
      const res = await fetch(`https://fcm.googleapis.com/v1/projects/${encodeURIComponent(this.config.projectId)}/messages:send`, {
        method: "POST",
        headers: { authorization: `Bearer ${await this.accessToken()}`, "content-type": "application/json" },
        body: JSON.stringify(fcmMessage(deviceToken, message)),
        signal: AbortSignal.timeout(10_000),
      });
      return interpretFcmResponse(res.status, await res.text());
    } catch {
      return "error";
    }
  }
}
