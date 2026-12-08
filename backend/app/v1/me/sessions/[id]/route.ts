import { authed, noContent, parseParams } from "@/src/lib/http";
import { idParams } from "@/src/lib/validation";
import { deleteSession } from "@/src/services/accounts";

export const DELETE = authed(async (_req, ctx, params) => {
  const { id } = parseParams(params, idParams);
  await deleteSession(ctx, id);
  return noContent();
});
