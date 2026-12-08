import { authed, noContent, parseBody } from "@/src/lib/http";
import { deletePushTokenBody, pushTokenBody } from "@/src/lib/validation";
import { deletePushToken, registerPushToken } from "@/src/services/accounts";

export const PUT = authed(async (req, ctx) => {
  await registerPushToken(ctx, await parseBody(req, pushTokenBody));
  return noContent();
});

export const DELETE = authed(async (req, ctx) => {
  const { token } = await parseBody(req, deletePushTokenBody);
  await deletePushToken(ctx, token);
  return noContent();
});
