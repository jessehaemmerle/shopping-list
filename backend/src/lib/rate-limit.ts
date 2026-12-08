import { tooManyRequests } from "./errors";

/** Above this many keys, expired entries are pruned (at most once per second). */
const PRUNE_THRESHOLD = 10_000;
/** Hard cap: when pruning is not enough, the oldest keys are dropped. */
const MAX_KEYS = 50_000;

/**
 * Sliding-window rate limiter kept in memory (one backend instance in V1).
 * `cost` lets one request consume several units (e.g. a batch of scans).
 */
export class RateLimiter {
  private readonly hits = new Map<string, number[]>();
  private lastPrune = 0;

  constructor(
    readonly limit: number,
    readonly windowMs: number,
  ) {}

  /** Throws 429 when the key would exceed the limit. */
  consume(key: string, cost = 1, now = Date.now()): void {
    const retryAfter = this.take(key, cost, now);
    if (retryAfter !== null) throw tooManyRequests(retryAfter);
  }

  /** Like `consume`, but returns false instead of throwing. */
  tryConsume(key: string, cost = 1, now = Date.now()): boolean {
    return this.take(key, cost, now) === null;
  }

  /** Throws 429 when the key is already at the limit, without counting a hit. */
  check(key: string, now = Date.now()): void {
    const list = this.recent(key, now);
    if (list.length >= this.limit) throw tooManyRequests(this.retryAfter(list, now));
  }

  reset(): void {
    this.hits.clear();
  }

  get size(): number {
    return this.hits.size;
  }

  /** Records the hits and returns null, or returns the retry delay in seconds. */
  private take(key: string, cost: number, now: number): number | null {
    const list = this.recent(key, now);
    if (list.length + cost > this.limit) {
      if (list.length) this.hits.set(key, list);
      else this.hits.delete(key);
      return this.retryAfter(list, now);
    }
    for (let i = 0; i < cost; i++) list.push(now);
    // Re-insert so Map order reflects recency (used by the hard cap).
    this.hits.delete(key);
    this.hits.set(key, list);
    if (this.hits.size > PRUNE_THRESHOLD) this.prune(now);
    return null;
  }

  private recent(key: string, now: number): number[] {
    const from = now - this.windowMs;
    return (this.hits.get(key) ?? []).filter((t) => t > from);
  }

  private retryAfter(list: number[], now: number): number {
    const oldest = list[0] ?? now;
    return Math.max(1, (oldest + this.windowMs - now) / 1000);
  }

  private prune(now: number): void {
    if (now - this.lastPrune >= 1000) {
      this.lastPrune = now;
      const from = now - this.windowMs;
      for (const [key, list] of this.hits) {
        if (!list.some((t) => t > from)) this.hits.delete(key);
      }
    }
    // Map iteration order is insertion order: the first keys are the least recently used.
    for (const key of this.hits.keys()) {
      if (this.hits.size <= MAX_KEYS) break;
      this.hits.delete(key);
    }
  }
}

/** SPEC §6: scans 60/min per user. */
export const scanLimiter = new RateLimiter(60, 60_000);
/** SPEC §6: login 10/min per IP. Also used for sign-up. */
export const loginLimiter = new RateLimiter(10, 60_000);
/**
 * Requests whose IP is unknown (no trusted proxy header) share this bucket.
 * Generous on purpose: one shared bucket of 10/min would let anyone lock out
 * every login; brute force is still capped per e-mail address.
 */
export const anonymousLoginLimiter = new RateLimiter(300, 60_000);
/** Not in the spec: failed sign-ins per e-mail address (credential stuffing). */
export const loginFailureLimiter = new RateLimiter(5, 15 * 60_000);
/** Not in the spec: limits guessing of invite codes. */
export const joinLimiter = new RateLimiter(10, 60_000);
/** Not in the spec: product lookups per user (each may call Open Food Facts). */
export const productLimiter = new RateLimiter(120, 60_000);
/** Outbound Open Food Facts requests for the whole instance (OFF allows 100/min). */
export const offLimiter = new RateLimiter(80, 60_000);

/** Applies the login/sign-up limit for a client IP (`null` = unknown). */
export function consumeLoginAttempt(ip: string | null): void {
  if (ip) loginLimiter.consume(`ip:${ip}`);
  else anonymousLoginLimiter.consume("anonymous");
}

export function resetAllLimiters(): void {
  for (const l of [scanLimiter, loginLimiter, anonymousLoginLimiter, loginFailureLimiter, joinLimiter, productLimiter, offLimiter]) l.reset();
}
