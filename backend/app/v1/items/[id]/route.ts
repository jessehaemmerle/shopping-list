import { requireHousehold } from "@/src/auth/session";
import { authed, json, noContent, parseBody, parseParams } from "@/src/lib/http";
import { idParams, updateItemBody } from "@/src/lib/validation";
import { deleteItem, updateItem } from "@/src/services/items";

export const PATCH = authed(async (req, ctx, params) => {
  const hh = requireHousehold(ctx);
  const { id } = parseParams(params, idParams);
  return json(await updateItem(hh, id, await parseBody(req, updateItemBody)));
});

export const DELETE = authed(async (_req, ctx, params) => {
  const hh = requireHousehold(ctx);
  const { id } = parseParams(params, idParams);
  await deleteItem(hh, id);
  return noContent();
});
