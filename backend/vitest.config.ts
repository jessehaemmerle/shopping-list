import { fileURLToPath } from "node:url";
import { defineConfig } from "vitest/config";

export default defineConfig({
  resolve: {
    alias: { "@": fileURLToPath(new URL(".", import.meta.url)) },
  },
  test: {
    environment: "node",
    globalSetup: ["./tests/global-setup.ts"],
    setupFiles: ["./tests/setup.ts"],
    // Integration tests share one test database.
    fileParallelism: false,
    testTimeout: 20_000,
    hookTimeout: 30_000,
    include: ["tests/**/*.test.ts"],
  },
});
