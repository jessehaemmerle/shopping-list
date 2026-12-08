import { env } from "../lib/env";

/** Product data from Open Food Facts (SPEC §5.6), already reduced to what we store. */
export type OffProduct = {
  name: string | null;
  brand: string | null;
  quantityLabel: string | null;
  imageUrl: string | null;
  categories: string[];
};

export type OffLookup = { kind: "found"; product: OffProduct } | { kind: "not_found" } | { kind: "error"; reason: string };

export const OFF_TIMEOUT_MS = 3000;
const FIELDS = "product_name,product_name_de,brands,quantity,image_front_small_url,categories_tags";

type OffResponse = {
  status?: number;
  product?: {
    product_name?: string;
    product_name_de?: string;
    brands?: string;
    quantity?: string;
    image_front_small_url?: string;
    categories_tags?: string[];
  };
};

/** Display name: German name first, brand prepended unless already contained. */
export function buildName(nameDe: string | undefined, name: string | undefined, brand: string | null): string | null {
  const base = clean(nameDe) ?? clean(name);
  if (!base) return null;
  if (brand && !base.toLowerCase().includes(brand.toLowerCase())) return `${brand} ${base}`;
  return base;
}

function clean(value: string | undefined | null, max = 200): string | null {
  const v = value?.replace(/\s+/g, " ").trim();
  return v ? v.slice(0, max) : null;
}

function safeImageUrl(value: string | undefined): string | null {
  if (!value) return null;
  try {
    const url = new URL(value);
    return url.protocol === "https:" ? url.toString() : null;
  } catch {
    return null;
  }
}

export async function fetchOffProduct(ean: string, timeoutMs = OFF_TIMEOUT_MS): Promise<OffLookup> {
  const url = `${env().OFF_BASE_URL}/api/v2/product/${encodeURIComponent(ean)}.json?fields=${FIELDS}`;
  let res: Response;
  try {
    res = await fetch(url, {
      headers: { "User-Agent": env().OFF_USER_AGENT, Accept: "application/json" },
      signal: AbortSignal.timeout(timeoutMs),
      cache: "no-store",
    });
  } catch (err) {
    return { kind: "error", reason: err instanceof Error ? err.name : "fetch_failed" };
  }
  if (res.status === 404) return { kind: "not_found" };
  if (!res.ok) return { kind: "error", reason: `http_${res.status}` };

  let body: OffResponse;
  try {
    body = (await res.json()) as OffResponse;
  } catch {
    return { kind: "error", reason: "invalid_json" };
  }
  if (body.status !== 1 || !body.product) return { kind: "not_found" };

  const p = body.product;
  const brand = clean(p.brands?.split(",")[0], 100);
  return {
    kind: "found",
    product: {
      name: buildName(p.product_name_de, p.product_name, brand),
      brand,
      quantityLabel: clean(p.quantity, 50),
      imageUrl: safeImageUrl(p.image_front_small_url),
      categories: Array.isArray(p.categories_tags) ? p.categories_tags.filter((t) => typeof t === "string").slice(0, 50) : [],
    },
  };
}
