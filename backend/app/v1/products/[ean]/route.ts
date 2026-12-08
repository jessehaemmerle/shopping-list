import { requireHousehold } from "@/src/auth/session";
import { authed, json, parseParams } from "@/src/lib/http";
import { productLimiter } from "@/src/lib/rate-limit";
import { eanParams } from "@/src/lib/validation";
import { getProduct } from "@/src/services/products";

export const GET = authed(async (_req, ctx, params) => {
  const hh = requireHousehold(ctx);
  productLimiter.consume(`user:${ctx.userId}`);
  const { ean } = parseParams(params, eanParams);
  return json(await getProduct(hh, ean));
});
