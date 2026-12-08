import { sql } from "drizzle-orm";
import { getDb } from "../src/db/client";

const TABLES = [
  "pending_push_items",
  "push_dispatch_state",
  "push_tokens",
  "scan_events",
  "deleted_list_items",
  "list_items",
  "product_overrides",
  "product_refresh_jobs",
  "products",
  "shopping_lists",
  "household_invites",
  "household_members",
  "households",
  "verifications",
  "accounts",
  "sessions",
  "users",
];

export async function resetDatabase(): Promise<void> {
  await getDb().execute(sql.raw(`TRUNCATE ${TABLES.join(", ")} CASCADE`));
}
