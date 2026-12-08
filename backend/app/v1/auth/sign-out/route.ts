import { authed, noContent } from "@/src/lib/http";
import { signOut } from "@/src/services/accounts";

export const POST = authed(async (_req, ctx) => {
  await signOut(ctx);
  return noContent();
});
