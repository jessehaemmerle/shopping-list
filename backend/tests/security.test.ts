import { eq } from "drizzle-orm";
import { afterEach, describe, expect, it } from "vitest";
import { getDb } from "../src/db/client";
import { householdMembers, sessions } from "../src/db/schema";
import { resetEnvCache } from "../src/lib/env";
import { clientIp, parseBody } from "../src/lib/http";
import { offLimiter, RateLimiter } from "../src/lib/rate-limit";
import { pushTokenBody } from "../src/lib/validation";
import { MAX_STREAMS_PER_SESSION, streamStillAuthorized } from "../src/services/sse";
import { lookupProduct } from "../src/services/products";
import { ApiError } from "../src/lib/errors";
import { offRequests } from "./off-mock";
import { call, openEvents, registerUser } from "./api";

describe("client IP for rate limits", () => {
  afterEach(() => {
    delete process.env.TRUST_PROXY;
    resetEnvCache();
  });

  it("ignores proxy headers without TRUST_PROXY", () => {
    expect(clientIp(new Headers({ "x-forwarded-for": "1.2.3.4" }))).toBeNull();
  });

  it("uses the rightmost X-Forwarded-For entry behind a trusted proxy", () => {
    process.env.TRUST_PROXY = "true";
    resetEnvCache();
    // The client sent "6.6.6.6"; our proxy appended the real address.
    expect(clientIp(new Headers({ "x-forwarded-for": "6.6.6.6, 203.0.113.7" }))).toBe("203.0.113.7");
    expect(clientIp(new Headers({ "x-real-ip": "198.51.100.1" }))).toBe("198.51.100.1");
    expect(clientIp(new Headers())).toBeNull();
  });

  it("rotating forged X-Forwarded-For values does not bypass the per-IP login limit", async () => {
    process.env.TRUST_PROXY = "true";
    resetEnvCache();
    const statuses: number[] = [];
    for (let i = 0; i < 11; i++) {
      const res = await call("POST", "/v1/auth/sign-in", {
        body: { email: `nobody${i}@example.at`, password: "wrong-password", platform: "ios" },
        headers: { "x-forwarded-for": `10.0.0.${i}, 203.0.113.9` },
      });
      statuses.push(res.status);
    }
    expect(statuses.slice(0, 10).every((s) => s === 401)).toBe(true);
    expect(statuses[10]).toBe(429);
  });
});

describe("sign-in brute force per e-mail", () => {
  it("blocks an address after 5 failures, independent of the IP, and keeps other addresses open", async () => {
    const u = await registerUser();
    for (let i = 0; i < 5; i++) {
      const res = await call("POST", "/v1/auth/sign-in", { body: { email: u.email, password: `wrong-${i}-password`, platform: "ios" } });
      expect(res.status).toBe(401);
    }
    // Even the right password is refused while the address is locked.
    const locked = await call("POST", "/v1/auth/sign-in", { body: { email: u.email.toUpperCase(), password: "correct horse battery", platform: "ios" } });
    expect(locked.status).toBe(429);
    expect(Number(locked.headers.get("retry-after"))).toBeGreaterThan(0);

    const other = await registerUser();
    const ok = await call("POST", "/v1/auth/sign-in", { body: { email: other.email, password: "correct horse battery", platform: "ios" } });
    expect(ok.status).toBe(200);
  });

  it("successful sign-ins do not count as failures", async () => {
    const u = await registerUser();
    for (let i = 0; i < 6; i++) {
      const res = await call("POST", "/v1/auth/sign-in", { body: { email: u.email, password: "correct horse battery", platform: "ios" } });
      expect(res.status).toBe(200);
    }
  });
});

describe("rate limiter memory", () => {
  it("drops expired keys and caps the number of keys", () => {
    const limiter = new RateLimiter(1, 1000);
    const t = 5_000_000;
    for (let i = 0; i < 10_001; i++) limiter.consume(`k${i}`, 1, t);
    expect(limiter.size).toBeLessThanOrEqual(50_000);
    // All earlier keys expired: the next insert above the threshold prunes them.
    limiter.consume("late", 1, t + 5000);
    expect(limiter.size).toBe(1);
  });

  it("tryConsume and check do not throw / do not count", () => {
    const limiter = new RateLimiter(2, 60_000);
    expect(limiter.tryConsume("a", 1, 1)).toBe(true);
    limiter.check("a", 2);
    expect(limiter.tryConsume("a", 1, 3)).toBe(true);
    expect(limiter.tryConsume("a", 1, 4)).toBe(false);
    expect(() => limiter.check("a", 5)).toThrow(ApiError);
  });
});

describe("request body", () => {
  it("rejects bodies over 256 KB even without Content-Length (chunked)", async () => {
    const big = new TextEncoder().encode(`{"name":"${"x".repeat(300 * 1024)}"}`);
    const body = new ReadableStream<Uint8Array>({
      start(c) {
        for (let i = 0; i < big.length; i += 16 * 1024) c.enqueue(big.slice(i, i + 16 * 1024));
        c.close();
      },
    });
    const req = new Request("http://localhost/x", { method: "POST", body, duplex: "half" } as RequestInit);
    await expect(parseBody(req, pushTokenBody)).rejects.toMatchObject({ status: 413 });
  });
});

describe("push token format", () => {
  it("accepts APNs and FCM tokens and rejects other characters", async () => {
    const u = await registerUser();
    const fcm = "dQw4w9WgXcQ:APA91bH-abc_DEF123";
    expect((await call("PUT", "/v1/push-tokens", { token: u.token, body: { platform: "fcm", token: fcm } })).status).toBe(204);
    expect((await call("PUT", "/v1/push-tokens", { token: u.token, body: { platform: "apns", token: "ab".repeat(32) } })).status).toBe(204);
    const bad = await call("PUT", "/v1/push-tokens", { token: u.token, body: { platform: "fcm", token: "abc def/../<script>" } });
    expect(bad.status).toBe(400);
  });

  it("deletes a token given as query parameter (DELETE without body)", async () => {
    const u = await registerUser();
    const fcm = "fcm-token_to:delete";
    await call("PUT", "/v1/push-tokens", { token: u.token, body: { platform: "fcm", token: fcm } });
    const { pushTokens } = await import("../src/db/schema");
    expect(await getDb().select().from(pushTokens).where(eq(pushTokens.token, fcm))).toHaveLength(1);
    expect((await call("DELETE", `/v1/push-tokens?token=${encodeURIComponent(fcm)}`, { token: u.token })).status).toBe(204);
    expect(await getDb().select().from(pushTokens).where(eq(pushTokens.token, fcm))).toHaveLength(0);
    expect((await call("DELETE", "/v1/push-tokens", { token: u.token })).status).toBe(400);
  });
});

describe("SSE authorization", () => {
  it("is revoked when the session ends or the user leaves the household", async () => {
    const u = await registerUser();
    const [s] = await getDb().select().from(sessions).where(eq(sessions.userId, u.userId));
    const ctx = { sessionId: s!.id, userId: u.userId, householdId: u.householdId!, role: "owner" as const };
    expect(await streamStillAuthorized(ctx)).toBe(true);

    await getDb().delete(householdMembers).where(eq(householdMembers.userId, u.userId));
    expect(await streamStillAuthorized(ctx)).toBe(false);

    const v = await registerUser();
    const [sv] = await getDb().select().from(sessions).where(eq(sessions.userId, v.userId));
    const ctxV = { sessionId: sv!.id, userId: v.userId, householdId: v.householdId!, role: "owner" as const };
    await call("POST", "/v1/auth/sign-out", { token: v.token });
    expect(await streamStillAuthorized(ctxV)).toBe(false);
  });

  it(`allows at most ${MAX_STREAMS_PER_SESSION} streams per session`, async () => {
    const u = await registerUser();
    const open = [];
    for (let i = 0; i < MAX_STREAMS_PER_SESSION; i++) open.push(await openEvents(u.token));
    const extra = await call("GET", "/v1/events", { token: u.token, validate: false });
    expect(extra.status).toBe(429);
    await open.pop()!.close();
    await new Promise((r) => setTimeout(r, 20));
    const again = await openEvents(u.token);
    await again.close();
    for (const s of open) await s.close();
  });
});

describe("Open Food Facts budget", () => {
  it("does not call OFF when the instance budget is used up and queues a retry instead", async () => {
    for (let i = 0; i < offLimiter.limit; i++) offLimiter.consume("off");
    const before = offRequests.length;
    expect(await lookupProduct("4012345678901")).toBeNull();
    expect(offRequests.length).toBe(before);
    const { productRefreshJobs } = await import("../src/db/schema");
    const jobs = await getDb().select().from(productRefreshJobs).where(eq(productRefreshJobs.ean, "4012345678901"));
    expect(jobs).toHaveLength(1);
  });
});
