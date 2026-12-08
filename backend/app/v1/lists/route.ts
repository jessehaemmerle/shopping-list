import { requireHousehold } from "@/src/auth/session";
import { authed, json, parseBody } from "@/src/lib/http";
import { createListBody } from "@/src/lib/validation";
import { createList, getLists } from "@/src/services/lists";

export const GET = authed(async (_req, ctx) => json(await getLists(requireHousehold(ctx))));

export const POST = authed(async (req, ctx) => {
  const hh = requireHousehold(ctx);
  return json(await createList(hh, await parseBody(req, createListBody)), 201);
});
