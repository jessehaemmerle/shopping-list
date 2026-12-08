import { authed, json, parseBody } from "@/src/lib/http";
import { joinLimiter } from "@/src/lib/rate-limit";
import { joinHouseholdBody } from "@/src/lib/validation";
import { joinHousehold } from "@/src/services/households";

export const POST = authed(async (req, ctx) => {
  joinLimiter.consume(`user:${ctx.userId}`);
  const { code } = await parseBody(req, joinHouseholdBody);
  return json(await joinHousehold(ctx, code));
});
