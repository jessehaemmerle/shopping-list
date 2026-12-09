import { sql } from "drizzle-orm";
import { describe, expect, it } from "vitest";
import { getDb } from "../src/db/client";
import { call, registerUser, scanEvent } from "./api";
import { offRequests } from "./off-mock";

describe("Phase 1 acceptance (SPEC §10)", () => {
  it("Registrieren → Haushalt → Scan 4012345678901 zweimal → Liste zeigt Menge 2", async () => {
    const signUp = await call("POST", "/v1/auth/sign-up", {
      body: { email: "Anna@Example.AT", password: "sehr-geheim-123", name: "Anna", platform: "ios", device_name: "Annas iPhone" },
    });
    expect(signUp.status).toBe(201);
    expect(signUp.body.user.email).toBe("anna@example.at");
    expect(signUp.body.household).toBeUndefined();
    const token = signUp.body.token as string;

    const household = await call("POST", "/v1/households", { token, body: { name: "WG Lindengasse" } });
    expect(household.status).toBe(201);
    expect(household.body.role).toBe("owner");

    const first = await call("POST", "/v1/scans", { token, body: { events: [scanEvent("4012345678901")] } });
    expect(first.status).toBe(200);
    expect(first.body.results[0].status).toBe("added");
    expect(first.body.results[0].product).toMatchObject({ name: "Berglandmilch Vollmilch 3,5 %", brand: "Berglandmilch", category: "milchprodukte", source: "off" });

    const second = await call("POST", "/v1/scans", { token, body: { events: [scanEvent("4012345678901")] } });
    expect(second.body.results[0].status).toBe("incremented");

    const lists = await call("GET", "/v1/lists", { token });
    expect(lists.body.lists).toHaveLength(1);
    expect(lists.body.lists[0]).toMatchObject({ name: "Einkaufsliste", is_default: true, open_count: 1 });

    const items = await call("GET", `/v1/lists/${lists.body.lists[0].id}/items`, { token });
    expect(items.status).toBe(200);
    expect(items.body.items).toHaveLength(1);
    expect(items.body.items[0]).toMatchObject({ ean: "4012345678901", name: "Berglandmilch Vollmilch 3,5 %", quantity: 2, status: "open", category: "milchprodukte" });

    // Cached: Open Food Facts was asked exactly once, with our User-Agent and field list.
    expect(offRequests).toHaveLength(1);
    expect(offRequests[0]).toMatchObject({
      ean: "4012345678901",
      userAgent: "Piepliste/1.0 (test@example.at)",
      fields: "product_name,product_name_de,brands,quantity,image_front_small_url,categories_tags",
    });
  });

  it("stores session tokens only as hash", async () => {
    const { token } = await registerUser();
    const rows = await getDb().execute<{ token_hash: string }>(sql`select token_hash from sessions`);
    expect(rows.length).toBe(1);
    expect(rows[0]!.token_hash).not.toBe(token);
    const all = JSON.stringify(await getDb().execute(sql`select * from sessions`));
    expect(all).not.toContain(token);
  });
});
