import { requireHousehold } from "@/src/auth/session";
import { authed, json, parseBody, parseParams } from "@/src/lib/http";
import { eanParams, productOverrideBody } from "@/src/lib/validation";
import { putOverride } from "@/src/services/products";

export const PUT = authed(async (req, ctx, params) => {
  const hh = requireHousehold(ctx);
  const { ean } = parseParams(params, eanParams);
  return json(await putOverride(hh, ean, await parseBody(req, productOverrideBody)));
});
