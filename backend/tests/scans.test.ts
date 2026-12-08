import { eq, sql } from "drizzle-orm";
import { describe, expect, it } from "vitest";
import { getDb } from "../src/db/client";
import { productRefreshJobs, scanEvents } from "../src/db/schema";
import { processRefreshJobs } from "../src/services/products";
import { call, registerUser, scanEvent } from "./api";
import { offFails, offRequests, offTimesOut } from "./off-mock";

async function items(token: string, listId: string) {
  return (await call("GET", `/v1/lists/${listId}/items`, { token })).body.items as any[];
}

describe("POST /v1/scans (SPEC §5.2)", () => {
  it("is idempotent: a retried client_event_id returns the stored result unchanged", async () => {
    const u = await registerUser();
    const event = scanEvent("5000159407236", { quantity: 2 });
    const first = await call("POST", "/v1/scans", { token: u.token, body: { events: [event] } });
    const retry = await call("POST", "/v1/scans", { token: u.token, body: { events: [event] } });
    expect(retry.body.results[0]).toEqual(first.body.results[0]);
    expect((await items(u.token, u.defaultListId!))[0].quantity).toBe(2);
    // Same event twice in one batch is applied once.
    const twice = await call("POST", "/v1/scans", { token: u.token, body: { events: [scanEvent("96385074", { client_event_id: event.client_event_id.replace(/.$/, "f") }), event] } });
    expect(twice.body.results[1]).toEqual(first.body.results[0]);
  });

  it("answers concurrent retries consistently", async () => {
    const u = await registerUser();
    const event = scanEvent("4012345678901");
    const results = await Promise.all(Array.from({ length: 5 }, () => call("POST", "/v1/scans", { token: u.token, body: { events: [event] } })));
    for (const r of results) expect(r.body.results[0].status).toBe("added");
    expect((await items(u.token, u.defaultListId!))[0].quantity).toBe(1);
    const [count] = await getDb().execute<{ n: number }>(sql`select count(*)::int as n from scan_events`);
    expect(count!.n).toBe(1);
  });

  it("returns duplicate when another user already used the client_event_id", async () => {
    const a = await registerUser();
    const b = await registerUser();
    const event = scanEvent("4012345678901");
    await call("POST", "/v1/scans", { token: a.token, body: { events: [event] } });
    const res = await call("POST", "/v1/scans", { token: b.token, body: { events: [event] } });
    expect(res.body.results[0]).toEqual({ client_event_id: event.client_event_id, status: "duplicate" });
    expect(await items(b.token, b.defaultListId!)).toHaveLength(0);
  });

  it("marks invalid codes and does not store them", async () => {
    const u = await registerUser();
    const res = await call("POST", "/v1/scans", { token: u.token, body: { events: [scanEvent("4012345678902"), scanEvent("12345")] } });
    expect(res.body.results.map((r: any) => r.status)).toEqual(["invalid", "invalid"]);
    expect(await getDb().select().from(scanEvents)).toHaveLength(0);
  });

  it("normalizes UPC-A to EAN-13", async () => {
    const u = await registerUser();
    const res = await call("POST", "/v1/scans", { token: u.token, body: { events: [scanEvent("036000291452")] } });
    expect(res.body.results[0].item.ean).toBe("0036000291452");
  });

  it("remove mode: decrements, deletes at zero and reports not_on_list", async () => {
    const u = await registerUser();
    await call("POST", "/v1/scans", { token: u.token, body: { events: [scanEvent("4012345678901", { quantity: 3 })] } });
    const dec = await call("POST", "/v1/scans", { token: u.token, body: { events: [scanEvent("4012345678901", { mode: "remove" })] } });
    expect(dec.body.results[0]).toMatchObject({ status: "decremented", item: { quantity: 2 } });
    const rem = await call("POST", "/v1/scans", { token: u.token, body: { events: [scanEvent("4012345678901", { mode: "remove", quantity: 5 })] } });
    expect(rem.body.results[0]).toMatchObject({ status: "removed", item: { quantity: 2 } });
    expect(await items(u.token, u.defaultListId!)).toHaveLength(0);
    const none = await call("POST", "/v1/scans", { token: u.token, body: { events: [scanEvent("4012345678901", { mode: "remove" })] } });
    expect(none.body.results[0]).toMatchObject({ status: "not_on_list" });
    expect(none.body.results[0]).not.toHaveProperty("item");
  });

  it("a checked item does not absorb new scans", async () => {
    const u = await registerUser();
    const added = await call("POST", "/v1/scans", { token: u.token, body: { events: [scanEvent("4012345678901")] } });
    const item = added.body.results[0].item;
    await call("PATCH", `/v1/items/${item.id}`, { token: u.token, body: { version: item.version, status: "checked" } });
    const again = await call("POST", "/v1/scans", { token: u.token, body: { events: [scanEvent("4012345678901")] } });
    expect(again.body.results[0].status).toBe("added");
    expect(again.body.results[0].item.id).not.toBe(item.id);
  });

  it("uses the event's list, falls back to the default list for unknown lists", async () => {
    const u = await registerUser();
    const other = await registerUser();
    const list = await call("POST", "/v1/lists", { token: u.token, body: { name: "Drogerie" } });
    const res = await call("POST", "/v1/scans", {
      token: u.token,
      body: { events: [scanEvent("4012345678901", { list_id: list.body.id }), scanEvent("5000159407236", { list_id: other.defaultListId! })] },
    });
    expect(res.body.results[0].item.list_id).toBe(list.body.id);
    expect(res.body.results[1].item.list_id).toBe(u.defaultListId);
    expect(await items(other.token, other.defaultListId!)).toHaveLength(0);
  });

  it("in-store codes (prefix 20–29) are not looked up and need a name", async () => {
    const u = await registerUser();
    const res = await call("POST", "/v1/scans", { token: u.token, body: { events: [scanEvent("2012345000001")] } });
    expect(res.body.results[0].product).toMatchObject({ name: "Artikel aus der Frischetheke", is_instore: true, needs_name: true, source: "none" });
    expect(res.body.results[0].item.needs_name).toBe(true);
    expect(offRequests).toHaveLength(0);
  });

  it("unknown products get a placeholder; naming them renames open items", async () => {
    const u = await registerUser();
    const res = await call("POST", "/v1/scans", { token: u.token, body: { events: [scanEvent("3012345678902")] } });
    expect(res.body.results[0].product).toMatchObject({ name: "Unbekanntes Produkt", needs_name: true, source: "none" });
    const unknown = await call("GET", "/v1/products/unknown", { token: u.token });
    expect(unknown.body.products).toEqual([expect.objectContaining({ ean: "3012345678902", is_instore: false })]);

    const named = await call("PUT", "/v1/products/3012345678902/override", { token: u.token, body: { name: "Kürbiskernöl", category: "vorrat" } });
    expect(named.body).toMatchObject({ name: "Kürbiskernöl", category: "vorrat", source: "override", needs_name: false });
    expect((await items(u.token, u.defaultListId!))[0]).toMatchObject({ name: "Kürbiskernöl", category: "vorrat", needs_name: false, version: 2 });
    expect((await call("GET", "/v1/products/unknown", { token: u.token })).body.products).toEqual([]);

    // Next scan uses the override; the not-found answer is cached.
    const again = await call("POST", "/v1/scans", { token: u.token, body: { events: [scanEvent("3012345678902")] } });
    expect(again.body.results[0].product.name).toBe("Kürbiskernöl");
    expect(offRequests).toHaveLength(1);
  });

  it("overrides are per household", async () => {
    const a = await registerUser();
    const b = await registerUser();
    await call("PUT", "/v1/products/4012345678901/override", { token: a.token, body: { name: "Milch" } });
    const resA = await call("POST", "/v1/scans", { token: a.token, body: { events: [scanEvent("4012345678901")] } });
    const resB = await call("POST", "/v1/scans", { token: b.token, body: { events: [scanEvent("4012345678901")] } });
    expect(resA.body.results[0].product.name).toBe("Milch");
    expect(resB.body.results[0].product.name).toBe("Berglandmilch Vollmilch 3,5 %");
  });

  it("Open Food Facts timeout: placeholder within ~3 s, retry job renames the item later", async () => {
    const u = await registerUser();
    offTimesOut();
    const started = Date.now();
    const res = await call("POST", "/v1/scans", { token: u.token, body: { events: [scanEvent("4012345678901")] } });
    const elapsed = Date.now() - started;
    expect(elapsed).toBeGreaterThanOrEqual(2900);
    expect(elapsed).toBeLessThan(6000);
    expect(res.body.results[0].product).toMatchObject({ name: "Unbekanntes Produkt", needs_name: true });
    const [job] = await getDb().select().from(productRefreshJobs);
    expect(job).toMatchObject({ ean: "4012345678901", attempts: 0 });
    expect(job!.nextAttemptAt.getTime() - Date.now()).toBeGreaterThan(50_000);

    // While a retry is pending, further scans do not wait for OFF again.
    const quick = Date.now();
    await call("POST", "/v1/scans", { token: u.token, body: { events: [scanEvent("4012345678901")] } });
    expect(Date.now() - quick).toBeLessThan(1500);

    // OFF is back: the job resolves the product and renames the open item.
    const { offServer } = await import("./off-mock");
    offServer.resetHandlers();
    expect(await processRefreshJobs(new Date(Date.now() + 61_000))).toBe(1);
    expect(await getDb().select().from(productRefreshJobs)).toHaveLength(0);
    expect((await items(u.token, u.defaultListId!))[0]).toMatchObject({ name: "Berglandmilch Vollmilch 3,5 %", needs_name: false, quantity: 2, category: "milchprodukte" });
  }, 30_000);

  it("retry schedule: 1 min, 10 min, 1 h, then give up", async () => {
    const u = await registerUser();
    offFails();
    await call("POST", "/v1/scans", { token: u.token, body: { events: [scanEvent("4012345678901")] } });
    let now = Date.now();
    const delays: number[] = [];
    for (let i = 0; i < 3; i++) {
      const [job] = await getDb().select().from(productRefreshJobs).where(eq(productRefreshJobs.ean, "4012345678901"));
      delays.push(Math.round((job!.nextAttemptAt.getTime() - now) / 60_000));
      now = job!.nextAttemptAt.getTime() + 1000;
      await processRefreshJobs(new Date(now));
    }
    expect(delays).toEqual([1, 10, 60]);
    expect(await getDb().select().from(productRefreshJobs)).toHaveLength(0);
  });

  it("validates the request", async () => {
    const u = await registerUser();
    const tooMany = Array.from({ length: 101 }, () => scanEvent("4012345678901"));
    expect((await call("POST", "/v1/scans", { token: u.token, body: { events: tooMany } })).status).toBe(400);
    expect((await call("POST", "/v1/scans", { token: u.token, body: { events: [{ ...scanEvent("4012345678901"), quantity: 0 }] } })).status).toBe(400);
    expect((await call("POST", "/v1/scans", { token: u.token, body: { events: [{ ...scanEvent("4012345678901"), client_event_id: "x" }] } })).status).toBe(400);
    expect((await call("POST", "/v1/scans", { token: u.token, rawBody: "{not json" })).status).toBe(400);
    expect((await call("POST", "/v1/scans", { body: { events: [scanEvent("4012345678901")] } })).status).toBe(401);
    const noHousehold = await registerUser({ household: false });
    const res = await call("POST", "/v1/scans", { token: noHousehold.token, body: { events: [scanEvent("4012345678901")] } });
    expect(res.status).toBe(404);
    expect(res.body.error.code).toBe("no_household");
  });

  it("rate limits scans to 60 requests per minute per user", async () => {
    const u = await registerUser();
    const { scanLimiter } = await import("../src/lib/rate-limit");
    for (let i = 0; i < 60; i++) scanLimiter.consume(`user:${u.userId}`);
    const res = await call("POST", "/v1/scans", { token: u.token, body: { events: [scanEvent("4012345678901")] } });
    expect(res.status).toBe(429);
    expect(Number(res.headers.get("retry-after"))).toBeGreaterThan(0);
  });
});

describe("POST /v1/scans/{id}/undo (SPEC §5.3)", () => {
  async function scan(token: string, ean: string, opts: Parameters<typeof scanEvent>[1] = {}) {
    const event = scanEvent(ean, opts);
    const res = await call("POST", "/v1/scans", { token, body: { events: [event] } });
    return { id: event.client_event_id, result: res.body.results[0] };
  }

  it("undoes an add (item deleted) and an increment (quantity restored)", async () => {
    const u = await registerUser();
    const a = await scan(u.token, "4012345678901");
    const b = await scan(u.token, "4012345678901", { quantity: 2 });
    const undoB = await call("POST", `/v1/scans/${b.id}/undo`, { token: u.token });
    expect(undoB.status).toBe(200);
    expect(undoB.body.item.quantity).toBe(1);
    const undoA = await call("POST", `/v1/scans/${a.id}/undo`, { token: u.token });
    expect(undoA.body).toEqual({ client_event_id: a.id, deleted_item_id: a.result.item.id });
    expect(await items(u.token, u.defaultListId!)).toHaveLength(0);
  });

  it("undoes a remove by restoring the item", async () => {
    const u = await registerUser();
    await scan(u.token, "4012345678901", { quantity: 2 });
    const r = await scan(u.token, "4012345678901", { mode: "remove", quantity: 5 });
    expect(r.result.status).toBe("removed");
    const undo = await call("POST", `/v1/scans/${r.id}/undo`, { token: u.token });
    expect(undo.body.item).toMatchObject({ ean: "4012345678901", quantity: 2, name: "Berglandmilch Vollmilch 3,5 %" });
  });

  it("only once, only by the scanner, only within 10 minutes", async () => {
    const owner = await registerUser();
    const invite = await call("POST", "/v1/households/invites", { token: owner.token });
    const member = await registerUser({ household: false });
    await call("POST", "/v1/households/join", { token: member.token, body: { code: invite.body.code } });

    const s = await scan(owner.token, "4012345678901");
    expect((await call("POST", `/v1/scans/${s.id}/undo`, { token: member.token })).status).toBe(404);
    expect((await call("POST", `/v1/scans/${s.id}/undo`, { token: owner.token })).status).toBe(200);
    const twice = await call("POST", `/v1/scans/${s.id}/undo`, { token: owner.token });
    expect(twice.status).toBe(409);
    expect(twice.body.error.code).toBe("already_undone");

    const old = await scan(owner.token, "5000159407236");
    await getDb().update(scanEvents).set({ createdAt: new Date(Date.now() - 11 * 60_000) }).where(eq(scanEvents.clientEventId, old.id));
    const late = await call("POST", `/v1/scans/${old.id}/undo`, { token: owner.token });
    expect(late.status).toBe(409);
    expect(late.body.error.code).toBe("undo_expired");

    const none = await scan(owner.token, "96385074", { mode: "remove" });
    expect((await call("POST", `/v1/scans/${none.id}/undo`, { token: owner.token })).body.error.code).toBe("nothing_to_undo");
  });

  it("history lists the household's scans with undo info", async () => {
    const u = await registerUser({ name: "Bernd" });
    const s = await scan(u.token, "4012345678901");
    await call("POST", `/v1/scans/${s.id}/undo`, { token: u.token });
    await scan(u.token, "5000159407236");
    const history = await call("GET", "/v1/scans", { token: u.token });
    expect(history.body.scans).toHaveLength(2);
    expect(history.body.scans[0]).toMatchObject({ ean: "5000159407236", status: "added", user_name: "Bernd", name: "Mars", undone_at: null });
    expect(history.body.scans[0].undoable_until).not.toBeNull();
    expect(history.body.scans[1].undone_at).not.toBeNull();
    expect(history.body.scans[1].undoable_until).toBeNull();
    expect((await call("GET", "/v1/scans?limit=1", { token: u.token })).body.scans).toHaveLength(1);
    expect((await call("GET", "/v1/scans?limit=51", { token: u.token })).status).toBe(400);
  });
});
