import { requireHousehold } from "@/src/auth/session";
import { authed, json } from "@/src/lib/http";
import { createInvite } from "@/src/services/households";

export const POST = authed(async (_req, ctx) => json(await createInvite(requireHousehold(ctx)), 201));
