import { requireHousehold } from "@/src/auth/session";
import { authed } from "@/src/lib/http";
import { openEventStream } from "@/src/services/sse";

export const dynamic = "force-dynamic";
export const runtime = "nodejs";

export const GET = authed(async (req, ctx) => openEventStream(requireHousehold(ctx), req.signal));
