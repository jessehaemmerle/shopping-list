import { eq, sql } from "drizzle-orm";
import { describe, expect, it } from "vitest";
import { getDb } from "../src/db/client";
import { pendingPushItems, pushDispatchState, pushTokens, scanEvents, sessions } from "../src/db/schema";
import { runMaintenance } from "../src/services/maintenance";
import type { PushMessage } from "../src/services/push/message";
import { dispatchPushes } from "../src/services/push/dispatcher";
import type { PushSender, SendResult } from "../src/services/push/sender";
import { call, openEvents, registerUser, scanEvent } from "./api";

class FakeSender implements PushSender {
  sent: { platform: string; token: string; message: PushMessage }[] = [];
  invalid = new Set<string>();
  async send(platform: "apns" | "fcm", token: string, message: PushMessage): Promise<SendResult> {
    if (this.invalid.has(token)) return "invalid_token";
    this.sent.push({ platform, token, message });
    return "ok";
  }
}

async function household() {
  const a = await registerUser({ name: "Anna" });
  const invite = await call("POST", "/v1/households/invites", { token: a.token });
  const b = await registerUser({ household: false, name: "Ben", platform: "android" });
  await call("POST", "/v1/households/join", { token: b.token, body: { code: invite.body.code } });
  return { a, b };
}

describe("SSE /v1/events (Phase 4: scan on A appears on B in < 2 s)", () => {
  it("delivers item.upserted, item.deleted and list.changed to other members", async () => {
    const { a, b } = await household();
    const stream = await openEvents(b.token);
    expect((await stream.next()).event).toBe("ready");

    const started = Date.now();
    await call("POST", "/v1/scans", { token: a.token, body: { events: [scanEvent("4012345678901")] } });
    const upserted = await stream.next(2000);
    expect(Date.now() - started).toBeLessThan(2000);
    expect(upserted.event).toBe("item.upserted");
    expect(upserted.data.item).toMatchObject({ ean: "4012345678901", quantity: 1 });

    await call("DELETE", `/v1/items/${upserted.data.item.id}`, { token: a.token });
    expect(await stream.next()).toEqual({ event: "item.deleted", data: { id: upserted.data.item.id, list_id: a.defaultListId } });

    const list = await call("POST", "/v1/lists", { token: a.token, body: { name: "Baumarkt" } });
    expect(await stream.next()).toEqual({ event: "list.changed", data: { list_id: list.body.id, deleted: false } });
    await stream.close();
  });

  it("does not leak events to other households", async () => {
    const { a } = await household();
    const stranger = await registerUser();
    const stream = await openEvents(stranger.token);
    await stream.next();
    await call("POST", "/v1/scans", { token: a.token, body: { events: [scanEvent("4012345678901")] } });
    await expect(stream.next(800)).rejects.toThrow(/Timed out/);
    await stream.close();
  });

  it("events are sent only after commit (a failed transaction sends nothing)", async () => {
    const { a, b } = await household();
    const stream = await openEvents(b.token);
    await stream.next();
    const res = await call("PATCH", `/v1/lists/${a.defaultListId}`, { token: a.token, body: { name: "" } });
    expect(res.status).toBe(400);
    await expect(stream.next(500)).rejects.toThrow(/Timed out/);
    await stream.close();
  });

  it("marks the session as connected while the stream is open", async () => {
    const { b } = await household();
    const stream = await openEvents(b.token);
    await stream.next();
    const [s] = await getDb().select().from(sessions).where(eq(sessions.userId, b.userId));
    expect(s!.sseActiveUntil!.getTime()).toBeGreaterThan(Date.now());
    await stream.close();
    await new Promise((r) => setTimeout(r, 100));
    const [after] = await getDb().select().from(sessions).where(eq(sessions.userId, b.userId));
    expect(after!.sseActiveUntil).toBeNull();
  });

  it("requires auth and a household", async () => {
    const loner = await registerUser({ household: false });
    await expect(openEvents(loner.token)).rejects.toThrow(/404/);
    await expect(openEvents("nope")).rejects.toThrow(/401/);
  });
});

describe("push bundling (SPEC §5.5)", () => {
  it("notifies the other members, bundles within 5 minutes, skips the author", async () => {
    const { a, b } = await household();
    await call("PUT", "/v1/push-tokens", { token: a.token, body: { platform: "apns", token: "apns-anna-0001" } });
    await call("PUT", "/v1/push-tokens", { token: b.token, body: { platform: "fcm", token: "fcm-ben-0001" } });
    const sender = new FakeSender();

    await call("POST", "/v1/scans", { token: a.token, body: { events: [scanEvent("4012345678901")] } });
    // Incrementing an existing item is not a new item.
    await call("POST", "/v1/scans", { token: a.token, body: { events: [scanEvent("4012345678901")] } });
    const t0 = new Date();
    await dispatchPushes(sender, t0);
    expect(sender.sent).toHaveLength(1);
    expect(sender.sent[0]).toMatchObject({ platform: "fcm", token: "fcm-ben-0001" });
    expect(sender.sent[0]!.message.body).toBe("Neu auf der Liste: Berglandmilch Vollmilch 3,5 %");

    await call("POST", "/v1/scans", { token: a.token, body: { events: [scanEvent("5000159407236"), scanEvent("96385074")] } });
    await call("POST", `/v1/lists/${a.defaultListId}/items`, { token: a.token, body: { name: "Brot" } });
    await dispatchPushes(sender, new Date(t0.getTime() + 60_000));
    expect(sender.sent).toHaveLength(1); // still inside the 5-minute window
    await dispatchPushes(sender, new Date(t0.getTime() + 5 * 60_000 + 1000));
    expect(sender.sent).toHaveLength(2);
    expect(sender.sent[1]!.message.body).toBe("3 neue Artikel: Mars, Wiener Wasser, Brot");
    expect(await getDb().select().from(pendingPushItems)).toHaveLength(0);
  });

  it("skips devices with an open SSE stream and deletes invalid tokens", async () => {
    const { a, b } = await household();
    await call("PUT", "/v1/push-tokens", { token: b.token, body: { platform: "fcm", token: "fcm-ben-live" } });
    const phone2 = await call("POST", "/v1/auth/sign-in", { body: { email: b.email, password: "correct horse battery", platform: "android" } });
    await call("PUT", "/v1/push-tokens", { token: phone2.body.token, body: { platform: "fcm", token: "fcm-ben-dead" } });

    const stream = await openEvents(b.token);
    await stream.next();
    const sender = new FakeSender();
    sender.invalid.add("fcm-ben-dead");
    await call("POST", "/v1/scans", { token: a.token, body: { events: [scanEvent("4012345678901")] } });
    await dispatchPushes(sender);
    expect(sender.sent).toEqual([]);
    const tokens = await getDb().select().from(pushTokens);
    expect(tokens.map((t) => t.token)).toEqual(["fcm-ben-live"]);
    await stream.close();
  });

  it("nothing to send keeps the window closed", async () => {
    const { a, b } = await household();
    const sender = new FakeSender();
    await call("POST", "/v1/scans", { token: a.token, body: { events: [scanEvent("4012345678901")] } });
    await dispatchPushes(sender);
    expect(await getDb().select().from(pushDispatchState).where(eq(pushDispatchState.userId, b.userId))).toHaveLength(0);
  });
});

describe("maintenance", () => {
  it("deletes scan history after 90 days", async () => {
    const u = await registerUser();
    await call("POST", "/v1/scans", { token: u.token, body: { events: [scanEvent("4012345678901"), scanEvent("5000159407236")] } });
    await getDb().execute(sql`update scan_events set created_at = now() - interval '91 days' where ean = '4012345678901'`);
    const result = await runMaintenance();
    expect(result.scans).toBe(1);
    expect((await getDb().select().from(scanEvents)).map((s) => s.ean)).toEqual(["5000159407236"]);
  });
});

describe("health", () => {
  it("reports ok", async () => {
    const res = await call("GET", "/v1/health");
    expect(res.body).toEqual({ status: "ok" });
  });
});
