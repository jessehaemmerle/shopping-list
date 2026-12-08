import { requireHousehold } from "@/src/auth/session";
import { authed, noContent } from "@/src/lib/http";
import { leaveHousehold } from "@/src/services/households";

export const POST = authed(async (_req, ctx) => {
  await leaveHousehold(requireHousehold(ctx));
  return noContent();
});
