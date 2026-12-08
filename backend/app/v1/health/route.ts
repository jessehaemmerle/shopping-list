import { sql } from "drizzle-orm";
import { getDb } from "@/src/db/client";
import { json, route } from "@/src/lib/http";
import { ApiError } from "@/src/lib/errors";

export const dynamic = "force-dynamic";

export const GET = route(async () => {
  try {
    await getDb().execute(sql`select 1`);
  } catch {
    throw new ApiError(503, "database_unavailable", "Database is not reachable");
  }
  return json({ status: "ok" });
});
