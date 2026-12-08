import { eq, sql } from "drizzle-orm";
import { describe, expect, it } from "vitest";
import { getDb } from "../src/db/client";
import { householdInvites, households, listItems, scanEvents, users } from "../src/db/schema";
import { call, registerUser, scanEvent } from "./api";

async function join(token: string, code: string) {
  return call("POST", "/v1/households/join", { token, body: { code } });
}

describe("households and invites", () => {
  it("invite code: format, reusable, joins the household", async () => {
    const owner = await registerUser({ name: "Owner" });
    const invite = await call("POST", "/v1/households/invites", { token: owner.token });
    expect(invite.status).toBe(201);
    expect(invite.body.code).toMatch(/^[A-HJ-NP-Z2-9]{8}$/);
    expect(invite.body.url).toBe(`https://einkauf.example.at/join/${invite.body.code}`);
    const days = (new Date(invite.body.expires_at).getTime() - Date.now()) / 86_400_000;
    expect(days).toBeGreaterThan(6.99);
    expect(days).toBeLessThan(7.01);

    const a = await registerUser({ household: false, name: "A" });
    const b = await registerUser({ household: false, name: "B" });
    const joinedA = await join(a.token, invite.body.code.toLowerCase());
    expect(joinedA.status).toBe(200);
    expect(joinedA.body.role).toBe("member");
    expect((await join(b.token, invite.body.code)).status).toBe(200);
    // Joining again is a no-op.
    expect((await join(b.token, invite.body.code)).status).toBe(200);

    const hh = await call("GET", "/v1/households/current", { token: owner.token });
    expect(hh.body.members.map((m: any) => m.name)).toEqual(["Owner", "A", "B"]);
    const me = await call("GET", "/v1/me", { token: a.token });
    expect(me.body.household.id).toBe(owner.householdId);

    // Members see and change the same list.
    await call("POST", "/v1/scans", { token: a.token, body: { events: [scanEvent("4012345678901")] } });
    const items = await call("GET", `/v1/lists/${owner.defaultListId}/items`, { token: owner.token });
    expect(items.body.items).toHaveLength(1);
  });

  it("rejects expired, unknown and malformed codes; users stay in one household", async () => {
    const owner = await registerUser();
    const invite = await call("POST", "/v1/households/invites", { token: owner.token });
    const other = await registerUser();
    const conflict = await join(other.token, invite.body.code);
    expect(conflict.status).toBe(409);
    expect(conflict.body.error.code).toBe("already_in_household");
    expect((await call("POST", "/v1/households", { token: owner.token, body: { name: "Zweiter" } })).status).toBe(409);

    const loner = await registerUser({ household: false });
    expect((await join(loner.token, "ABCDEFGH")).status).toBe(404);
    expect((await join(loner.token, "ABCDEFG1")).status).toBe(400);
    await getDb().update(householdInvites).set({ expiresAt: new Date(Date.now() - 1000) });
    expect((await join(loner.token, invite.body.code)).status).toBe(404);
  });

  it("leaving: owner role moves on, the last member deletes the household", async () => {
    const owner = await registerUser();
    const invite = await call("POST", "/v1/households/invites", { token: owner.token });
    const member = await registerUser({ household: false });
    await join(member.token, invite.body.code);

    expect((await call("POST", "/v1/households/leave", { token: owner.token })).status).toBe(204);
    const hh = await call("GET", "/v1/households/current", { token: member.token });
    expect(hh.body.role).toBe("owner");
    expect((await call("GET", "/v1/me", { token: owner.token })).body.household).toBeUndefined();

    expect((await call("POST", "/v1/households/leave", { token: member.token })).status).toBe(204);
    expect(await getDb().select().from(households)).toHaveLength(0);
    expect((await call("POST", "/v1/households/leave", { token: member.token })).status).toBe(404);
  });

  it("joining is rate limited", async () => {
    const u = await registerUser({ household: false });
    for (let i = 0; i < 10; i++) await join(u.token, "ABCDEFGH");
    expect((await join(u.token, "ABCDEFGH")).status).toBe(429);
  });
});

describe("tenant isolation (SPEC §8: foreign IDs → 404)", () => {
  it("cannot read or change another household's data", async () => {
    const a = await registerUser();
    const b = await registerUser();
    const item = (await call("POST", `/v1/lists/${a.defaultListId}/items`, { token: a.token, body: { name: "Geheim" } })).body;
    const scanId = scanEvent("4012345678901");
    await call("POST", "/v1/scans", { token: a.token, body: { events: [scanId] } });
    const list = (await call("POST", "/v1/lists", { token: a.token, body: { name: "Privat" } })).body;

    const attempts = await Promise.all([
      call("GET", `/v1/lists/${a.defaultListId}/items`, { token: b.token }),
      call("POST", `/v1/lists/${a.defaultListId}/items`, { token: b.token, body: { name: "x" } }),
      call("POST", `/v1/lists/${a.defaultListId}/clear-checked`, { token: b.token }),
      call("PATCH", `/v1/lists/${list.id}`, { token: b.token, body: { name: "x" } }),
      call("DELETE", `/v1/lists/${list.id}`, { token: b.token }),
      call("PATCH", `/v1/items/${item.id}`, { token: b.token, body: { version: 1, status: "checked" } }),
      call("DELETE", `/v1/items/${item.id}`, { token: b.token }),
      call("POST", `/v1/scans/${scanId.client_event_id}/undo`, { token: b.token }),
    ]);
    for (const r of attempts) {
      expect(r.status).toBe(404);
      expect(JSON.stringify(r.body)).not.toContain("Geheim");
    }
    const lists = await call("GET", "/v1/lists", { token: b.token });
    expect(lists.body.lists.map((l: any) => l.id)).not.toContain(list.id);
    const suggestions = await call("GET", "/v1/items/suggestions?q=Geh", { token: b.token });
    expect(suggestions.body.suggestions).toEqual([]);
    const history = await call("GET", "/v1/scans", { token: b.token });
    expect(history.body.scans).toEqual([]);
    // Still unchanged for A.
    const own = await call("GET", `/v1/lists/${a.defaultListId}/items`, { token: a.token });
    expect(own.body.items.find((i: any) => i.id === item.id)).toMatchObject({ status: "open", version: 1 });
  });

  it("malformed ids are 404, not 500", async () => {
    const a = await registerUser();
    expect((await call("GET", "/v1/lists/not-a-uuid/items", { token: a.token })).status).toBe(404);
    expect((await call("PATCH", "/v1/items/123", { token: a.token, body: { version: 1 } })).status).toBe(404);
  });
});

describe("auth and sessions", () => {
  it("sign-in, devices list, revoke a device, sign-out", async () => {
    const u = await registerUser();
    expect((await call("POST", "/v1/auth/sign-in", { body: { email: u.email, password: "wrong-password", platform: "android" } })).status).toBe(401);
    const signIn = await call("POST", "/v1/auth/sign-in", { body: { email: u.email.toUpperCase(), password: "correct horse battery", platform: "android", device_name: "Pixel 9" } });
    expect(signIn.status).toBe(200);
    expect(signIn.body.household.id).toBe(u.householdId);
    const second = signIn.body.token as string;

    const sessions = await call("GET", "/v1/me/sessions", { token: u.token });
    expect(sessions.body.sessions).toHaveLength(2);
    const pixel = sessions.body.sessions.find((s: any) => s.device_name === "Pixel 9");
    expect(pixel).toMatchObject({ platform: "android", current: false });
    expect(sessions.body.sessions.find((s: any) => s.current).platform).toBe("ios");

    expect((await call("DELETE", `/v1/me/sessions/${pixel.id}`, { token: u.token })).status).toBe(204);
    expect((await call("GET", "/v1/me", { token: second })).status).toBe(401);

    expect((await call("POST", "/v1/auth/sign-out", { token: u.token })).status).toBe(204);
    expect((await call("GET", "/v1/me", { token: u.token })).status).toBe(401);
  });

  it("rejects duplicate e-mails, weak input and bad tokens", async () => {
    const u = await registerUser();
    const dup = await call("POST", "/v1/auth/sign-up", { body: { email: u.email, password: "another-password", name: "X", platform: "web" } });
    expect(dup.status).toBe(409);
    expect(dup.body.error.code).toBe("email_taken");
    expect((await call("POST", "/v1/auth/sign-up", { body: { email: "a@b.at", password: "short", name: "X", platform: "web" } })).status).toBe(400);
    expect((await call("POST", "/v1/auth/sign-up", { body: { email: "nope", password: "long-enough", name: "X", platform: "web" } })).status).toBe(400);
    expect((await call("GET", "/v1/me", { token: "garbage" })).status).toBe(401);
    expect((await call("GET", "/v1/me", { headers: { authorization: "Basic abc" } })).status).toBe(401);
  });

  it("rate limits sign-in to 10 per minute per IP", async () => {
    for (let i = 0; i < 10; i++) await call("POST", "/v1/auth/sign-in", { body: { email: "x@y.at", password: "whatever", platform: "web" } });
    const res = await call("POST", "/v1/auth/sign-in", { body: { email: "x@y.at", password: "whatever", platform: "web" } });
    expect(res.status).toBe(429);
  });

  it("push tokens are registered per session and removed on sign-out", async () => {
    const u = await registerUser();
    expect((await call("PUT", "/v1/push-tokens", { token: u.token, body: { platform: "apns", token: "a".repeat(64) } })).status).toBe(204);
    expect((await call("PUT", "/v1/push-tokens", { token: u.token, body: { platform: "apns", token: "a".repeat(64) } })).status).toBe(204);
    const [count] = await getDb().execute<{ n: number }>(sql`select count(*)::int as n from push_tokens`);
    expect(count!.n).toBe(1);
    await call("POST", "/v1/auth/sign-out", { token: u.token });
    const [after] = await getDb().execute<{ n: number }>(sql`select count(*)::int as n from push_tokens`);
    expect(after!.n).toBe(0);
  });
});

describe("account deletion (SPEC §8)", () => {
  it("removes all personal data immediately and keeps shared items without author", async () => {
    const owner = await registerUser();
    const invite = await call("POST", "/v1/households/invites", { token: owner.token });
    const member = await registerUser({ household: false });
    await join(member.token, invite.body.code);
    await call("POST", "/v1/scans", { token: member.token, body: { events: [scanEvent("4012345678901")] } });
    await call("PUT", "/v1/push-tokens", { token: member.token, body: { platform: "fcm", token: "f".repeat(100) } });

    expect((await call("DELETE", "/v1/me", { token: member.token })).status).toBe(204);
    expect(await getDb().select().from(users).where(eq(users.id, member.userId))).toHaveLength(0);
    expect(await getDb().select().from(scanEvents).where(eq(scanEvents.userId, member.userId))).toHaveLength(0);
    for (const table of ["sessions", "accounts", "push_tokens", "household_members"]) {
      const [row] = await getDb().execute<{ n: number }>(sql.raw(`select count(*)::int as n from ${table} where user_id = '${member.userId}'`));
      expect(row!.n, table).toBe(0);
    }
    const [item] = await getDb().select().from(listItems);
    expect(item!.addedByUserId).toBeNull();
    expect((await call("GET", "/v1/me", { token: member.token })).status).toBe(401);

    // Last member: household is gone.
    await call("DELETE", "/v1/me", { token: owner.token });
    expect(await getDb().select().from(households)).toHaveLength(0);
  });
});
