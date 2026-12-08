import { createPrivateKey, sign, type KeyObject } from "node:crypto";
import { readFileSync } from "node:fs";
import http2 from "node:http2";
import { env } from "../../lib/env";
import { PUSH_TITLE_LOC_KEY, type PushMessage } from "./message";
import type { SendResult } from "./sender";

/** APNs over HTTP/2 with token-based auth (.p8, ES256), SPEC §5.5. */

export type ApnsConfig = { keyId: string; teamId: string; bundleId: string; key: KeyObject; sandbox: boolean };

export function apnsConfigFromEnv(): ApnsConfig | null {
  const e = env();
  if (!e.APNS_KEY_ID || !e.APNS_TEAM_ID) return null;
  const pem = e.APNS_PRIVATE_KEY?.replace(/\\n/g, "\n") ?? (e.APNS_PRIVATE_KEY_PATH ? readFileSync(e.APNS_PRIVATE_KEY_PATH, "utf8") : null);
  if (!pem) return null;
  return { keyId: e.APNS_KEY_ID, teamId: e.APNS_TEAM_ID, bundleId: e.APNS_BUNDLE_ID, key: createPrivateKey(pem), sandbox: e.APNS_SANDBOX };
}

const b64url = (data: string | Buffer) => Buffer.from(data).toString("base64url");

/** Provider token (JWT, ES256). APNs accepts one token for up to 60 minutes. */
export function apnsJwt(config: Pick<ApnsConfig, "keyId" | "teamId" | "key">, nowSeconds = Math.floor(Date.now() / 1000)): string {
  const header = b64url(JSON.stringify({ alg: "ES256", kid: config.keyId }));
  const claims = b64url(JSON.stringify({ iss: config.teamId, iat: nowSeconds }));
  const signature = sign("sha256", Buffer.from(`${header}.${claims}`), { key: config.key, dsaEncoding: "ieee-p1363" });
  return `${header}.${claims}.${b64url(signature)}`;
}

export function apnsPayload(message: PushMessage) {
  return {
    aps: {
      alert: { "title-loc-key": PUSH_TITLE_LOC_KEY, "loc-key": message.locKey, "loc-args": message.locArgs, title: message.title, body: message.body },
      sound: "default",
      "thread-id": "new-items",
    },
    type: "new_items",
  };
}

export class ApnsClient {
  private session: http2.ClientHttp2Session | null = null;
  private jwt: { value: string; at: number } | null = null;

  constructor(private readonly config: ApnsConfig) {}

  private token(): string {
    const now = Date.now();
    if (!this.jwt || now - this.jwt.at > 50 * 60_000) this.jwt = { value: apnsJwt(this.config), at: now };
    return this.jwt.value;
  }

  private connect(): http2.ClientHttp2Session {
    if (this.session && !this.session.closed && !this.session.destroyed) return this.session;
    const host = this.config.sandbox ? "https://api.sandbox.push.apple.com" : "https://api.push.apple.com";
    const session = http2.connect(host);
    session.on("error", () => {
      this.session = null;
    });
    session.on("goaway", () => {
      this.session = null;
    });
    session.setTimeout(5 * 60_000, () => session.close());
    this.session = session;
    return session;
  }

  send(deviceToken: string, message: PushMessage): Promise<SendResult> {
    const body = JSON.stringify(apnsPayload(message));
    return new Promise((resolve) => {
      let req: http2.ClientHttp2Stream;
      try {
        req = this.connect().request({
          ":method": "POST",
          ":path": `/3/device/${encodeURIComponent(deviceToken)}`,
          authorization: `bearer ${this.token()}`,
          "apns-topic": this.config.bundleId,
          "apns-push-type": "alert",
          "apns-priority": "10",
          "content-type": "application/json",
        });
      } catch {
        resolve("error");
        return;
      }
      let status = 0;
      let data = "";
      req.setTimeout(10_000, () => req.close(http2.constants.NGHTTP2_CANCEL));
      req.on("response", (headers) => {
        status = Number(headers[":status"]);
      });
      req.setEncoding("utf8");
      req.on("data", (chunk: string) => (data += chunk));
      req.on("close", () => resolve(interpretApnsResponse(status, data)));
      req.on("error", () => resolve("error"));
      req.end(body);
    });
  }

  close(): void {
    this.session?.close();
    this.session = null;
  }
}

/** 410 = token no longer active; BadDeviceToken = token never valid for this topic. */
export function interpretApnsResponse(status: number, body: string): SendResult {
  if (status === 200) return "ok";
  if (status === 410) return "invalid_token";
  if (status === 400) {
    try {
      const reason = (JSON.parse(body) as { reason?: string }).reason;
      if (reason === "BadDeviceToken" || reason === "DeviceTokenNotForTopic") return "invalid_token";
    } catch {
      // fall through
    }
  }
  return "error";
}
