import { generateKeyPairSync, verify } from "node:crypto";
import { readFileSync } from "node:fs";
import { describe, expect, it } from "vitest";
import { checkDigit, expandUpcE, normalizeBarcode } from "../src/services/barcode";
import { CATEGORIES, categoryFromOff } from "../src/services/categories";
import { generateInviteCode, INVITE_ALPHABET, normalizeInviteCode } from "../src/services/households";
import { decodeCursor, encodeCursor } from "../src/services/items";
import { buildName } from "../src/services/off-client";
import { apnsJwt, apnsPayload, interpretApnsResponse } from "../src/services/push/apns";
import { fcmAssertion, fcmMessage, interpretFcmResponse } from "../src/services/push/fcm";
import { buildPushMessage } from "../src/services/push/message";
import { RateLimiter } from "../src/lib/rate-limit";
import { ApiError } from "../src/lib/errors";
import { isUuid, uuidv7 } from "../src/lib/uuid";
import { hashToken } from "../src/lib/hash";

type Vector = { input: string; symbology: string | null; expected: string | null; instore: boolean; note: string };
const vectors = (JSON.parse(readFileSync(new URL("../../openapi/testdata/barcodes.json", import.meta.url), "utf8")) as { vectors: Vector[] }).vectors;

describe("barcode normalization (shared vectors, SPEC §5.1)", () => {
  it("has vectors", () => expect(vectors.length).toBeGreaterThan(30));
  for (const v of vectors) {
    it(`${JSON.stringify(v.input)} [${v.symbology ?? "?"}] → ${v.expected ?? "discard"} (${v.note || "basic"})`, () => {
      const result = normalizeBarcode(v.input, v.symbology);
      if (v.expected === null) expect(result).toBeNull();
      else expect(result).toEqual({ ean: v.expected, isInstore: v.instore });
    });
  }
  it("computes GS1 check digits", () => {
    expect(checkDigit("401234567890")).toBe(1);
    expect(checkDigit("9638507")).toBe(4);
  });
  it("expands UPC-E", () => {
    expect(expandUpcE("04252614")).toBe("042100005264");
    expect(expandUpcE("2425261")).toBeNull();
  });
});

describe("categories (SPEC §4)", () => {
  it("keeps the shop order", () => {
    expect(CATEGORIES[0]).toBe("obst_gemuese");
    expect(CATEGORIES.at(-1)).toBe("sonstiges");
    expect(CATEGORIES).toHaveLength(10);
  });
  it.each([
    [["en:dairies", "en:milks"], "milchprodukte"],
    [["en:beverages", "en:dairies", "en:milks"], "milchprodukte"],
    [["en:plant-based-foods", "en:fruits", "en:fresh-fruits", "en:bananas"], "obst_gemuese"],
    [["en:plant-based-foods", "en:fruits-and-vegetables-based-foods", "en:fruit-juices", "en:beverages"], "getraenke"],
    [["en:frozen-foods", "en:frozen-vegetables", "en:vegetables"], "tiefkuehl"],
    [["en:ice-creams", "en:dairies"], "tiefkuehl"],
    [["en:canned-foods", "en:vegetables"], "vorrat"],
    [["en:snacks", "en:sweet-snacks", "en:chocolates"], "suesses_snacks"],
    [["en:breads", "en:sliced-breads"], "brot_backwaren"],
    [["en:meats", "en:prepared-meats", "en:hams"], "fleisch_fisch"],
    [["en:pastas", "en:dry-pastas"], "vorrat"],
    [["en:cleaning-products"], "drogerie"],
    [["EN:DAIRIES "], "milchprodukte"],
    [["en:something-new"], "sonstiges"],
    [[], "sonstiges"],
  ])("%j → %s", (tags, expected) => {
    expect(categoryFromOff(tags as string[])).toBe(expected);
  });
  it("handles null", () => expect(categoryFromOff(null)).toBe("sonstiges"));
});

describe("Open Food Facts name (SPEC §5.6)", () => {
  it("prefers the German name", () => expect(buildName("Vollmilch", "Whole milk", null)).toBe("Vollmilch"));
  it("prepends the brand", () => expect(buildName("Vollmilch 3,5 %", undefined, "Berglandmilch")).toBe("Berglandmilch Vollmilch 3,5 %"));
  it("does not repeat a contained brand", () => expect(buildName(undefined, "Mars Riegel", "mars")).toBe("Mars Riegel"));
  it("falls back to product_name when the German name is blank", () => expect(buildName("  ", "Milk", null)).toBe("Milk"));
  it("returns null without a name", () => expect(buildName(undefined, undefined, "Brand")).toBeNull());
});

describe("uuid v7", () => {
  it("has version 7 and variant bits", () => {
    const id = uuidv7();
    expect(isUuid(id)).toBe(true);
    expect(id[14]).toBe("7");
    expect(["8", "9", "a", "b"]).toContain(id[19]);
  });
  it("is time-ordered and unique", () => {
    const ids = Array.from({ length: 2000 }, () => uuidv7());
    expect(new Set(ids).size).toBe(ids.length);
    expect([...ids].sort()).toEqual(ids);
  });
  it("encodes the timestamp", () => {
    const id = uuidv7(1_700_000_000_000);
    expect(parseInt(id.replace(/-/g, "").slice(0, 12), 16)).toBe(1_700_000_000_000);
  });
});

describe("invite codes", () => {
  it("uses only unambiguous characters", () => {
    for (let i = 0; i < 200; i++) {
      const code = generateInviteCode();
      expect(code).toMatch(/^[A-HJ-NP-Z2-9]{8}$/);
    }
    expect(INVITE_ALPHABET).not.toMatch(/[IO01]/);
  });
  it("normalizes user input", () => {
    expect(normalizeInviteCode("abcd-efgh")).toBe("ABCDEFGH");
    expect(normalizeInviteCode(" ab cd ef gh ")).toBe("ABCDEFGH");
    expect(normalizeInviteCode("ABCDEFG0")).toBeNull();
    expect(normalizeInviteCode("ABC")).toBeNull();
  });
});

describe("delta cursor", () => {
  it("round-trips", () => {
    const c = { xmin: "123456", at: 1_700_000_000_000 };
    expect(decodeCursor(encodeCursor(c))).toEqual(c);
  });
  it.each(["", "v1", "v1.x.1", "v2.1.1", "v1.1.1;drop", "v1.123456789012345678901.1"])("rejects %j", (s) => expect(decodeCursor(s)).toBeNull());
});

describe("rate limiter", () => {
  it("allows the limit and then blocks with Retry-After", () => {
    const limiter = new RateLimiter(3, 60_000);
    const t = 1_000_000;
    limiter.consume("k", 1, t);
    limiter.consume("k", 1, t + 1);
    limiter.consume("k", 1, t + 2);
    try {
      limiter.consume("k", 1, t + 3);
      expect.unreachable();
    } catch (err) {
      expect(err).toBeInstanceOf(ApiError);
      expect((err as ApiError).status).toBe(429);
      expect((err as ApiError).headers?.["Retry-After"]).toBe("60");
    }
    limiter.consume("other", 1, t + 3);
    limiter.consume("k", 1, t + 60_001);
  });
});

describe("push message (SPEC §5.5)", () => {
  it("one item", () => {
    const m = buildPushMessage(["Milch"]);
    expect(m.body).toBe("Neu auf der Liste: Milch");
    expect(m.locKey).toBe("push_new_item");
  });
  it("bundles several items", () => {
    const m = buildPushMessage(["Milch", "Brot", "Butter"]);
    expect(m.body).toBe("3 neue Artikel: Milch, Brot, Butter");
    expect(m.locArgs).toEqual(["3", "Milch, Brot, Butter"]);
  });
  it("truncates long lists", () => {
    expect(buildPushMessage(["Milch", "Brot", "Butter", "Eier", "Käse"]).body).toBe("5 neue Artikel: Milch, Brot, Butter, …");
  });
});

describe("APNs", () => {
  const { privateKey, publicKey } = generateKeyPairSync("ec", { namedCurve: "P-256" });
  it("signs an ES256 provider token", () => {
    const jwt = apnsJwt({ keyId: "ABC123DEFG", teamId: "TEAM123456", key: privateKey }, 1_700_000_000);
    const [h, c, s] = jwt.split(".");
    expect(JSON.parse(Buffer.from(h!, "base64url").toString())).toEqual({ alg: "ES256", kid: "ABC123DEFG" });
    expect(JSON.parse(Buffer.from(c!, "base64url").toString())).toEqual({ iss: "TEAM123456", iat: 1_700_000_000 });
    expect(verify("sha256", Buffer.from(`${h}.${c}`), { key: publicKey, dsaEncoding: "ieee-p1363" }, Buffer.from(s!, "base64url"))).toBe(true);
  });
  it("uses localization keys", () => {
    const payload = apnsPayload(buildPushMessage(["Milch", "Brot"]));
    expect(payload.aps.alert["loc-key"]).toBe("push_new_items");
    expect(payload.aps.alert["loc-args"]).toEqual(["2", "Milch, Brot"]);
  });
  it("treats 410 and BadDeviceToken as invalid tokens", () => {
    expect(interpretApnsResponse(200, "")).toBe("ok");
    expect(interpretApnsResponse(410, '{"reason":"Unregistered"}')).toBe("invalid_token");
    expect(interpretApnsResponse(400, '{"reason":"BadDeviceToken"}')).toBe("invalid_token");
    expect(interpretApnsResponse(429, '{"reason":"TooManyRequests"}')).toBe("error");
  });
});

describe("FCM", () => {
  const { privateKey, publicKey } = generateKeyPairSync("rsa", { modulusLength: 2048 });
  it("signs an RS256 service account assertion", () => {
    const jwt = fcmAssertion({ clientEmail: "push@proj.iam.gserviceaccount.com", key: privateKey, tokenUri: "https://oauth2.googleapis.com/token" }, 1000);
    const [h, c, s] = jwt.split(".");
    const claims = JSON.parse(Buffer.from(c!, "base64url").toString());
    expect(claims).toMatchObject({ iss: "push@proj.iam.gserviceaccount.com", scope: "https://www.googleapis.com/auth/firebase.messaging", iat: 1000, exp: 4600 });
    expect(verify("sha256", Buffer.from(`${h}.${c}`), publicKey, Buffer.from(s!, "base64url"))).toBe(true);
  });
  it("builds an HTTP v1 message with localization keys", () => {
    const m = fcmMessage("tok", buildPushMessage(["Milch"]));
    expect(m.message.token).toBe("tok");
    expect(m.message.android.notification.body_loc_key).toBe("push_new_item");
  });
  it("detects UNREGISTERED", () => {
    const body = JSON.stringify({ error: { status: "NOT_FOUND", details: [{ "@type": "type.googleapis.com/google.firebase.fcm.v1.FcmError", errorCode: "UNREGISTERED" }] } });
    expect(interpretFcmResponse(404, body)).toBe("invalid_token");
    expect(interpretFcmResponse(500, "oops")).toBe("error");
    expect(interpretFcmResponse(200, "{}")).toBe("ok");
  });
});

describe("token hashing", () => {
  it("is deterministic and not the token", () => {
    expect(hashToken("abc")).toBe(hashToken("abc"));
    expect(hashToken("abc")).not.toContain("abc");
    expect(hashToken("abc")).toHaveLength(43);
  });
});
