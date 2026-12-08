import { authed, json, noContent } from "@/src/lib/http";
import { deleteAccount, getMe } from "@/src/services/accounts";

export const GET = authed(async (_req, ctx) => json(await getMe(ctx)));

export const DELETE = authed(async (_req, ctx) => {
  await deleteAccount(ctx);
  return noContent();
});
