import { afterAll, afterEach, beforeAll, beforeEach } from "vitest";
import { loadEnvFiles } from "../scripts/load-env";
import { offRequests, offServer } from "./off-mock";

loadEnvFiles();
process.env.DATABASE_URL = process.env.TEST_DATABASE_URL;
process.env.BETTER_AUTH_SECRET ??= "test-secret-test-secret-test-secret-1234";
process.env.OFF_USER_AGENT = "Einkauf/1.0 (test@example.at)";
process.env.APP_BASE_URL = "https://einkauf.example.at";
process.env.JOBS_ENABLED = "false";

const { resetDatabase } = await import("./db");
const { closeDb } = await import("../src/db/client");
const { stopListening } = await import("../src/services/events");
const { loginLimiter, scanLimiter, joinLimiter } = await import("../src/lib/rate-limit");

beforeAll(() => offServer.listen({ onUnhandledFrame: "error" }));
beforeEach(async () => {
  await resetDatabase();
  offRequests.length = 0;
  loginLimiter.reset();
  scanLimiter.reset();
  joinLimiter.reset();
});
afterEach(() => offServer.resetHandlers());
afterAll(async () => {
  offServer.close();
  await stopListening();
  await closeDb();
});
