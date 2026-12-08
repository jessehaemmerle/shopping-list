import { drizzle } from "drizzle-orm/postgres-js";
import { migrate } from "drizzle-orm/postgres-js/migrator";
import postgres from "postgres";
import { loadEnvFiles } from "./load-env";

/** Applies the SQL migrations in ./drizzle. Usage: pnpm db:migrate [--test] */
loadEnvFiles();
const useTest = process.argv.includes("--test");
const url = useTest ? process.env.TEST_DATABASE_URL : process.env.DATABASE_URL;
if (!url) {
  console.error(`${useTest ? "TEST_DATABASE_URL" : "DATABASE_URL"} is not set`);
  process.exit(1);
}
const sql = postgres(url, { max: 1, onnotice: () => {} });
await migrate(drizzle(sql), { migrationsFolder: new URL("../drizzle", import.meta.url).pathname });
await sql.end();
console.log(`Migrations applied (${useTest ? "test" : "dev"} database)`);
