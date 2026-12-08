import { requireHousehold } from "@/src/auth/session";
import { authed, json, parseQuery } from "@/src/lib/http";
import { suggestionsQuery } from "@/src/lib/validation";
import { suggestions } from "@/src/services/items";

export const GET = authed(async (req, ctx) => {
  const hh = requireHousehold(ctx);
  const { q } = parseQuery(req, suggestionsQuery);
  return json(await suggestions(hh, q));
});
