import { requireHousehold } from "@/src/auth/session";
import { authed, json, noContent, parseBody, parseParams } from "@/src/lib/http";
import { idParams, updateListBody } from "@/src/lib/validation";
import { deleteList, updateList } from "@/src/services/lists";

export const PATCH = authed(async (req, ctx, params) => {
  const hh = requireHousehold(ctx);
  const { id } = parseParams(params, idParams);
  return json(await updateList(hh, id, await parseBody(req, updateListBody)));
});

export const DELETE = authed(async (_req, ctx, params) => {
  const hh = requireHousehold(ctx);
  const { id } = parseParams(params, idParams);
  await deleteList(hh, id);
  return noContent();
});
