import { requireHousehold } from "@/src/auth/session";
import { authed, json, parseParams, omitNull } from "@/src/lib/http";
import { idParams } from "@/src/lib/validation";
import { undoScan } from "@/src/services/scans";

export const POST = authed(async (_req, ctx, params) => {
  const hh = requireHousehold(ctx);
  const { id } = parseParams(params, idParams);
  return json(omitNull(await undoScan(hh, id), "item"));
});
