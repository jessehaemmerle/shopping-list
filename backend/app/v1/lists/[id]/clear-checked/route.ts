import { requireHousehold } from "@/src/auth/session";
import { authed, json, parseParams } from "@/src/lib/http";
import { idParams } from "@/src/lib/validation";
import { clearChecked } from "@/src/services/items";

export const POST = authed(async (_req, ctx, params) => {
  const hh = requireHousehold(ctx);
  const { id } = parseParams(params, idParams);
  return json(await clearChecked(hh, id));
});
