import { delay, http, HttpResponse } from "msw";
import { setupServer } from "msw/node";

/** Open Food Facts fixtures (SPEC §9: OFF is mocked with msw). */
export const OFF_PRODUCTS: Record<string, unknown> = {
  "4012345678901": {
    product_name: "Vollmilch 3,5 %",
    product_name_de: "Vollmilch 3,5 %",
    brands: "Berglandmilch",
    quantity: "1 l",
    image_front_small_url: "https://images.openfoodfacts.org/images/products/401/234/567/8901/front_de.3.200.jpg",
    categories_tags: ["en:dairies", "en:milks", "en:whole-milks"],
  },
  "5000159407236": {
    product_name: "Mars",
    brands: "Mars",
    quantity: "51 g",
    categories_tags: ["en:snacks", "en:sweet-snacks", "en:chocolates"],
  },
  "4006381333931": {
    product_name: "Textmarker",
    product_name_de: "Textmarker gelb",
    brands: "Stabilo",
    categories_tags: [],
  },
  "96385074": {
    product_name: "Wiener Wasser",
    categories_tags: ["en:beverages", "en:waters"],
  },
};

export const offRequests: { ean: string; userAgent: string | null; fields: string | null }[] = [];

const productUrl = "https://world.openfoodfacts.org/api/v2/product/:file";

export const offHandlers = [
  http.get(productUrl, ({ params, request }) => {
    const ean = String(params.file).replace(/\.json$/, "");
    offRequests.push({ ean, userAgent: request.headers.get("user-agent"), fields: new URL(request.url).searchParams.get("fields") });
    const product = OFF_PRODUCTS[ean];
    if (!product) return HttpResponse.json({ status: 0, status_verbose: "product not found", code: ean }, { status: 404 });
    return HttpResponse.json({ status: 1, code: ean, product });
  }),
];

export const offServer = setupServer(...offHandlers);

/** Makes Open Food Facts slower than the 3 s timeout. */
export function offTimesOut(): void {
  offServer.use(
    http.get(productUrl, async () => {
      await delay(10_000);
      return HttpResponse.json({ status: 0 });
    }),
  );
}

export function offFails(status = 503): void {
  offServer.use(http.get(productUrl, () => new HttpResponse("unavailable", { status })));
}
