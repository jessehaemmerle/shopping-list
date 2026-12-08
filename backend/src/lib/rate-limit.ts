import { tooManyRequests } from "./errors";

/**
 * Sliding-window rate limiter kept in memory (one backend instance in V1).
 * `cost` lets one request consume several units (e.g. a batch of scans).
 */
export class RateLimiter {
  private readonly hits = new Map<string, number[]>();

  constructor(
    private readonly limit: number,
    private readonly windowMs: number,
  ) {}

  /** Throws 429 when the key would exceed the limit. */
  consume(key: string, cost = 1, now = Date.now()): void {
    const from = now - this.windowMs;
    const list = (this.hits.get(key) ?? []).filter((t) => t > from);
    if (list.length + cost > this.limit) {
      this.hits.set(key, list);
      const oldest = list[0] ?? now;
      throw tooManyRequests((oldest + this.windowMs - now) / 1000);
    }
    for (let i = 0; i < cost; i++) list.push(now);
    this.hits.set(key, list);
    if (this.hits.size > 10_000) this.prune(now);
  }

  reset(): void {
    this.hits.clear();
  }

  private prune(now: number): void {
    const from = now - this.windowMs;
    for (const [key, list] of this.hits) {
      if (!list.some((t) => t > from)) this.hits.delete(key);
    }
  }
}

/** SPEC §6: scans 60/min per user, login 10/min per IP. */
export const scanLimiter = new RateLimiter(60, 60_000);
export const loginLimiter = new RateLimiter(10, 60_000);
/** Not in the spec: limits guessing of invite codes. */
export const joinLimiter = new RateLimiter(10, 60_000);
