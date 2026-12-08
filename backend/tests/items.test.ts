import { sql } from "drizzle-orm";
import { describe, expect, it } from "vitest";
import { getDb } from "../src/db/client";
import { call, registerUser, scanEvent } from "./api";

describe("items and delta sync (SPEC §5.4)", () => {
  it("adds by hand, merges same names, guesses the category from history", async () => {
    const u = await registerUser();
    const a = await call("POST", `/v1/lists/${u.defaultListId}/items`, { token: u.token, body: { name: "Bananen", category: "obst_gemuese" } });
    expect(a.status).toBe(201);
    expect(a.body).toMatchObject({ name: "Bananen", quantity: 1, category: "obst_gemuese", ean: null, version: 1 });
    const b = await call("POST", `/v1/lists/${u.defaultListId}/items`, { token: u.token, body: { name: "  bananen ", quantity: 2 } });
    expect(b.body).toMatchObject({ id: a.body.id, quantity: 3, version: 2 });
    await call("PATCH", `/v1/items/${a.body.id}`, { token: u.token, body: { version: 2, status: "checked" } });
    const c = await call("POST", `/v1/lists/${u.defaultListId}/items`, { token: u.token, body: { name: "Bananen" } });
    expect(c.body.id).not.toBe(a.body.id);
    expect(c.body.category).toBe("obst_gemuese");
  });

  it("PATCH with a stale version returns 409 with the current item", async () => {
    const u = await registerUser();
    const item = (await call("POST", `/v1/lists/${u.defaultListId}/items`, { token: u.token, body: { name: "Brot" } })).body;
    const ok = await call("PATCH", `/v1/items/${item.id}`, { token: u.token, body: { version: 1, quantity: 4 } });
    expect(ok.body).toMatchObject({ quantity: 4, version: 2 });
    const stale = await call("PATCH", `/v1/items/${item.id}`, { token: u.token, body: { version: 1, status: "checked" } });
    expect(stale.status).toBe(409);
    expect(stale.body.error.code).toBe("version_conflict");
    expect(stale.body.item).toMatchObject({ id: item.id, version: 2, quantity: 4, status: "open" });
  });

  it("checking sets checked_at, unchecking clears it; re-opening merges with an open duplicate", async () => {
    const u = await registerUser();
    const first = (await call("POST", "/v1/scans", { token: u.token, body: { events: [scanEvent("4012345678901")] } })).body.results[0].item;
    const checked = await call("PATCH", `/v1/items/${first.id}`, { token: u.token, body: { version: first.version, status: "checked" } });
    expect(checked.body.checked_at).not.toBeNull();
    const second = (await call("POST", "/v1/scans", { token: u.token, body: { events: [scanEvent("4012345678901", { quantity: 2 })] } })).body.results[0].item;
    const reopened = await call("PATCH", `/v1/items/${first.id}`, { token: u.token, body: { version: checked.body.version, status: "open" } });
    expect(reopened.body).toMatchObject({ id: second.id, quantity: 3, status: "open" });
    const list = await call("GET", `/v1/lists/${u.defaultListId}/items`, { token: u.token });
    expect(list.body.items).toHaveLength(1);

    const solo = (await call("POST", `/v1/lists/${u.defaultListId}/items`, { token: u.token, body: { name: "Käse" } })).body;
    const c = await call("PATCH", `/v1/items/${solo.id}`, { token: u.token, body: { version: 1, status: "checked" } });
    const o = await call("PATCH", `/v1/items/${solo.id}`, { token: u.token, body: { version: c.body.version, status: "open" } });
    expect(o.body).toMatchObject({ status: "open", checked_at: null, version: 3 });
  });

  it("delta sync returns changes and deleted ids since the cursor", async () => {
    const u = await registerUser();
    const base = `/v1/lists/${u.defaultListId}/items`;
    const keep = (await call("POST", base, { token: u.token, body: { name: "Butter" } })).body;
    const drop = (await call("POST", base, { token: u.token, body: { name: "Eier" } })).body;
    const full = await call("GET", base, { token: u.token });
    expect(full.body).toMatchObject({ deleted: [], reset: false });
    expect(full.body.items).toHaveLength(2);

    const empty = await call("GET", `${base}?since=${full.body.cursor}`, { token: u.token });
    expect(empty.body.items).toEqual([]);
    expect(empty.body.deleted).toEqual([]);

    await call("PATCH", `/v1/items/${keep.id}`, { token: u.token, body: { version: 1, status: "checked" } });
    await call("DELETE", `/v1/items/${drop.id}`, { token: u.token });
    const added = (await call("POST", base, { token: u.token, body: { name: "Mehl" } })).body;

    const delta = await call("GET", `${base}?since=${empty.body.cursor}`, { token: u.token });
    expect(delta.body.items.map((i: any) => i.id).sort()).toEqual([keep.id, added.id].sort());
    expect(delta.body.deleted).toEqual([drop.id]);
    expect(delta.body.reset).toBe(false);
  });

  it("delta sync does not miss a transaction that commits after a later one", async () => {
    const u = await registerUser();
    const base = `/v1/lists/${u.defaultListId}/items`;
    // Open a slow writer transaction (gets an xid first), then commit a fast one.
    const { getSql } = await import("../src/db/client");
    const slow = getSql().reserve();
    const conn = await slow;
    await conn`begin`;
    await conn`select pg_current_xact_id()`;
    await call("POST", base, { token: u.token, body: { name: "Schnell" } });
    const afterFast = await call("GET", base, { token: u.token });
    expect(afterFast.body.items.map((i: any) => i.name)).toEqual(["Schnell"]);
    await conn`insert into list_items (id, list_id, name) values (gen_random_uuid(), ${u.defaultListId!}, 'Langsam')`;
    await conn`commit`;
    conn.release();
    const delta = await call("GET", `${base}?since=${afterFast.body.cursor}`, { token: u.token });
    expect(delta.body.items.map((i: any) => i.name)).toContain("Langsam");
  });

  it("an expired or malformed cursor", async () => {
    const u = await registerUser();
    const base = `/v1/lists/${u.defaultListId}/items`;
    await call("POST", base, { token: u.token, body: { name: "Salz" } });
    const old = `v1.1.${Date.now() - 40 * 86_400_000}`;
    const res = await call("GET", `${base}?since=${old}`, { token: u.token });
    expect(res.body.reset).toBe(true);
    expect(res.body.items).toHaveLength(1);
    expect((await call("GET", `${base}?since=garbage`, { token: u.token })).status).toBe(400);
  });

  it("clear-checked deletes only checked items; suggestions autocomplete", async () => {
    const u = await registerUser();
    const base = `/v1/lists/${u.defaultListId}/items`;
    const a = (await call("POST", base, { token: u.token, body: { name: "Milchreis", category: "vorrat" } })).body;
    await call("POST", base, { token: u.token, body: { name: "Mineralwasser" } });
    await call("POST", base, { token: u.token, body: { name: "100% Saft" } });
    await call("PATCH", `/v1/items/${a.id}`, { token: u.token, body: { version: 1, status: "checked" } });
    const s = await call("GET", "/v1/items/suggestions?q=mi", { token: u.token });
    expect(s.body.suggestions.map((x: any) => x.name).sort()).toEqual(["Milchreis", "Mineralwasser"]);
    const pct = await call("GET", "/v1/items/suggestions?q=%25", { token: u.token });
    expect(pct.body.suggestions).toEqual([]);
    expect((await call("GET", "/v1/items/suggestions?q=", { token: u.token })).status).toBe(400);

    const cleared = await call("POST", `/v1/lists/${u.defaultListId}/clear-checked`, { token: u.token });
    expect(cleared.body.deleted).toEqual([a.id]);
    expect((await call("GET", base, { token: u.token })).body.items).toHaveLength(2);
  });

  it("version increases on every change, also via triggers", async () => {
    const u = await registerUser();
    const item = (await call("POST", `/v1/lists/${u.defaultListId}/items`, { token: u.token, body: { name: "Zucker" } })).body;
    await getDb().execute(sql`update list_items set quantity = 5 where id = ${item.id}`);
    const [row] = await getDb().execute<{ version: number }>(sql`select version from list_items where id = ${item.id}`);
    expect(row!.version).toBe(2);
  });
});

describe("lists", () => {
  it("create, rename, reorder, switch default, delete", async () => {
    const u = await registerUser();
    const created = await call("POST", "/v1/lists", { token: u.token, body: { name: "Baumarkt" } });
    expect(created.body).toMatchObject({ name: "Baumarkt", is_default: false, position: 1, open_count: 0 });
    const renamed = await call("PATCH", `/v1/lists/${created.body.id}`, { token: u.token, body: { name: "Drogerie", position: 0 } });
    expect(renamed.body).toMatchObject({ name: "Drogerie", position: 0 });
    const def = await call("PATCH", `/v1/lists/${created.body.id}`, { token: u.token, body: { is_default: true } });
    expect(def.body.is_default).toBe(true);
    const lists = await call("GET", "/v1/lists", { token: u.token });
    expect(lists.body.lists.filter((l: any) => l.is_default)).toHaveLength(1);
    const delDefault = await call("DELETE", `/v1/lists/${created.body.id}`, { token: u.token });
    expect(delDefault.status).toBe(409);
    expect((await call("DELETE", `/v1/lists/${u.defaultListId}`, { token: u.token })).status).toBe(204);
    expect((await call("GET", "/v1/lists", { token: u.token })).body.lists).toHaveLength(1);
    expect((await call("PATCH", `/v1/lists/${created.body.id}`, { token: u.token, body: { is_default: false } })).status).toBe(400);
  });
});
