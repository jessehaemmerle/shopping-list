import { requireHousehold } from "@/src/auth/session";
import { authed, json, parseBody, parseQuery, omitNull } from "@/src/lib/http";
import { scanLimiter } from "@/src/lib/rate-limit";
import { historyQuery, scanBatchBody } from "@/src/lib/validation";
import { processScans, scanHistory } from "@/src/services/scans";

export const POST = authed(async (req, ctx) => {
  scanLimiter.consume(`user:${ctx.userId}`);
  const hh = requireHousehold(ctx);
  const { events } = await parseBody(req, scanBatchBody);
  return json({ results: (await processScans(hh, events)).results.map((r) => omitNull(r, "item", "product")) });
});

export const GET = authed(async (req, ctx) => {
  const hh = requireHousehold(ctx);
  const { limit } = parseQuery(req, historyQuery);
  return json(await scanHistory(hh, limit));
});
