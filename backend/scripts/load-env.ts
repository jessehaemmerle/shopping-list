import { existsSync, readFileSync } from "node:fs";

/** Minimal .env loader (no dependency): .env.local, then .env; real env wins. */
export function loadEnvFiles(dir = new URL("..", import.meta.url).pathname): void {
  for (const file of [".env.local", ".env"]) {
    const path = `${dir}/${file}`;
    if (!existsSync(path)) continue;
    for (const line of readFileSync(path, "utf8").split("\n")) {
      const m = /^\s*([A-Za-z_][A-Za-z0-9_]*)\s*=\s*(.*)\s*$/.exec(line);
      if (!m || line.trimStart().startsWith("#")) continue;
      const value = m[2]!.replace(/^(['"])(.*)\1$/, "$2");
      if (process.env[m[1]!] === undefined) process.env[m[1]!] = value;
    }
  }
}
