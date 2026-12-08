import { requireHousehold } from "@/src/auth/session";
import { authed, json, parseBody, parseParams, parseQuery } from "@/src/lib/http";
import { createItemBody, idParams, itemsQuery } from "@/src/lib/validation";
import { createItem, getItems } from "@/src/services/items";

export const GET = authed(async (req, ctx, params) => {
  const hh = requireHousehold(ctx);
  const { id } = parseParams(params, idParams);
  const { since } = parseQuery(req, itemsQuery);
  return json(await getItems(hh, id, since));
});

export const POST = authed(async (req, ctx, params) => {
  const hh = requireHousehold(ctx);
  const { id } = parseParams(params, idParams);
  return json(await createItem(hh, id, await parseBody(req, createItemBody)), 201);
});
