import { requireHousehold } from "@/src/auth/session";
import { authed, json } from "@/src/lib/http";
import { getHousehold } from "@/src/services/households";

export const GET = authed(async (_req, ctx) => json(await getHousehold(requireHousehold(ctx))));
