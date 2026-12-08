export async function register() {
  if (process.env.NEXT_RUNTIME === "nodejs") {
    const { startJobs } = await import("./src/services/jobs");
    const { env } = await import("./src/lib/env");
    if (env().NODE_ENV === "production" && !env().TRUST_PROXY) {
      console.warn("[security] TRUST_PROXY=false: client IPs are unknown, login rate limits fall back to a shared bucket. Set TRUST_PROXY=true behind the reverse proxy.");
    }
    startJobs();
  }
}
