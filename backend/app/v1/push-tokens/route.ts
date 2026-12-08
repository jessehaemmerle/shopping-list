import { authed, noContent, parseBody, parseQuery } from "@/src/lib/http";
import { deletePushTokenQuery, pushTokenBody } from "@/src/lib/validation";
import { deletePushToken, registerPushToken } from "@/src/services/accounts";

export const PUT = authed(async (req, ctx) => {
  await registerPushToken(ctx, await parseBody(req, pushTokenBody));
  return noContent();
});

export const DELETE = authed(async (req, ctx) => {
  const { token } = parseQuery(req, deletePushTokenQuery);
  await deletePushToken(ctx, token);
  return noContent();
});
