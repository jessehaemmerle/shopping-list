import type { Category } from "../db/schema";

/** Fixed categories in shop order (SPEC §4). */
export const CATEGORIES = [
  "obst_gemuese",
  "brot_backwaren",
  "milchprodukte",
  "fleisch_fisch",
  "tiefkuehl",
  "vorrat",
  "getraenke",
  "suesses_snacks",
  "drogerie",
  "sonstiges",
] as const satisfies readonly Category[];

/**
 * Mapping from Open Food Facts category tags to our categories. Rules are
 * checked in order; the first rule with a matching tag wins. Order matters:
 * frozen food goes to the freezer aisle whatever it is, milk drinks are dairy,
 * fruit juices are drinks, canned vegetables are pantry food.
 */
const RULES: ReadonlyArray<{ category: Category; tags: readonly string[] }> = [
  { category: "tiefkuehl", tags: ["en:frozen-foods", "en:frozen-desserts", "en:ice-creams", "en:frozen-vegetables", "en:frozen-pizzas", "en:frozen-fishes"] },
  {
    category: "milchprodukte",
    tags: ["en:dairies", "en:milks", "en:cheeses", "en:yogurts", "en:butters", "en:creams", "en:eggs", "en:fermented-milk-products", "en:dairy-substitutes", "en:plant-based-milk-alternatives", "en:quarks"],
  },
  {
    category: "fleisch_fisch",
    tags: ["en:meats", "en:poultries", "en:fishes", "en:seafood", "en:sausages", "en:hams", "en:prepared-meats", "en:meat-alternatives", "en:fish-and-seafood"],
  },
  {
    category: "getraenke",
    tags: ["en:beverages", "en:waters", "en:fruit-juices", "en:sodas", "en:alcoholic-beverages", "en:coffees", "en:teas", "en:beers", "en:wines"],
  },
  {
    category: "suesses_snacks",
    tags: ["en:sweet-snacks", "en:chocolates", "en:biscuits", "en:confectioneries", "en:candies", "en:salty-snacks", "en:chips-and-fries", "en:crisps", "en:snacks", "en:cakes", "en:desserts"],
  },
  { category: "brot_backwaren", tags: ["en:breads", "en:pastries", "en:viennoiseries", "en:bakery-products", "en:crispbreads", "en:toasts"] },
  {
    category: "vorrat",
    tags: ["en:canned-foods", "en:pastas", "en:rices", "en:cereals-and-potatoes", "en:breakfast-cereals", "en:flours", "en:sugars", "en:condiments", "en:sauces", "en:spreads", "en:jams", "en:honeys", "en:vegetable-oils", "en:spices", "en:legumes", "en:soups", "en:groceries", "en:nuts", "en:dried-products"],
  },
  { category: "obst_gemuese", tags: ["en:fresh-fruits", "en:fresh-vegetables", "en:fruits", "en:vegetables", "en:fresh-herbs", "en:salads", "en:potatoes"] },
  {
    category: "drogerie",
    tags: ["en:cosmetics", "en:hygiene", "en:toiletries", "en:cleaning-products", "en:household-products", "en:baby-care", "en:pet-food", "en:non-food-products"],
  },
];

export function categoryFromOff(tags: readonly string[] | null | undefined): Category {
  if (!tags?.length) return "sonstiges";
  const set = new Set(tags.map((t) => t.trim().toLowerCase()));
  for (const rule of RULES) {
    if (rule.tags.some((t) => set.has(t))) return rule.category;
  }
  return "sonstiges";
}

export function categoryRank(category: Category): number {
  return CATEGORIES.indexOf(category);
}
