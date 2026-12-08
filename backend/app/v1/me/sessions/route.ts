import { authed, json } from "@/src/lib/http";
import { listSessions } from "@/src/services/accounts";

export const GET = authed(async (_req, ctx) => json(await listSessions(ctx)));
