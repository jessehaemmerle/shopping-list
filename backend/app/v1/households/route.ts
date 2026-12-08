import { authed, json, parseBody } from "@/src/lib/http";
import { createHouseholdBody } from "@/src/lib/validation";
import { createHousehold } from "@/src/services/households";

export const POST = authed(async (req, ctx) => json(await createHousehold(ctx, await parseBody(req, createHouseholdBody)), 201));
