import { drizzle, type PostgresJsDatabase } from "drizzle-orm/postgres-js";
import postgres from "postgres";
import { env } from "../lib/env";
import * as schema from "./schema";

export type Database = PostgresJsDatabase<typeof schema>;
export type Tx = Parameters<Parameters<Database["transaction"]>[0]>[0];
export type DbOrTx = Database | Tx;

type Holder = { sql: postgres.Sql; db: Database };
const globalForDb = globalThis as unknown as { __einkaufDb?: Holder };

function create(): Holder {
  const sql = postgres(env().DATABASE_URL, {
    max: 10,
    idle_timeout: 30,
    connect_timeout: 10,
    onnotice: () => {},
  });
  return { sql, db: drizzle(sql, { schema }) };
}

/** Shared connection pool (one per process, survives Next.js hot reload). */
export function getDb(): Database {
  globalForDb.__einkaufDb ??= create();
  return globalForDb.__einkaufDb.db;
}

export function getSql(): postgres.Sql {
  globalForDb.__einkaufDb ??= create();
  return globalForDb.__einkaufDb.sql;
}

export async function closeDb(): Promise<void> {
  const holder = globalForDb.__einkaufDb;
  globalForDb.__einkaufDb = undefined;
  await holder?.sql.end({ timeout: 5 });
}
