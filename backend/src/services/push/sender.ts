import type { PushMessage } from "./message";

export type SendResult = "ok" | "invalid_token" | "error";

export interface PushSender {
  send(platform: "apns" | "fcm", token: string, message: PushMessage): Promise<SendResult>;
}

type Client = { send(token: string, message: PushMessage): Promise<SendResult> };

/** Routes to APNs or FCM; a platform without configuration is skipped. */
export class DirectPushSender implements PushSender {
  constructor(
    private readonly apns: Client | null,
    private readonly fcm: Client | null,
  ) {}

  async send(platform: "apns" | "fcm", token: string, message: PushMessage): Promise<SendResult> {
    const client = platform === "apns" ? this.apns : this.fcm;
    return client ? client.send(token, message) : "error";
  }
}
