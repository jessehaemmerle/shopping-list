import { authed, json, noContent, omitNull } from "@/src/lib/http";
import { deleteAccount, getMe } from "@/src/services/accounts";

export const GET = authed(async (_req, ctx) => json(omitNull(await getMe(ctx), "household")));

export const DELETE = authed(async (_req, ctx) => {
  await deleteAccount(ctx);
  return noContent();
});
