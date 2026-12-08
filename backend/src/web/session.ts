import { cookies } from "next/headers";
import { resolveToken, type AuthContext } from "../auth/session";
import { ApiError } from "../lib/errors";
import { SESSION_TTL_SECONDS } from "../auth/auth";

export const SESSION_COOKIE = "einkauf_session";

/** Web fallback: the bearer token lives in an httpOnly cookie. */
export async function webSession(): Promise<(AuthContext & { token: string }) | null> {
  const token = (await cookies()).get(SESSION_COOKIE)?.value;
  if (!token) return null;
  try {
    return { ...(await resolveToken(token)), token };
  } catch (err) {
    if (err instanceof ApiError && err.status === 401) return null;
    throw err;
  }
}

export async function setSessionCookie(token: string): Promise<void> {
  (await cookies()).set(SESSION_COOKIE, token, {
    httpOnly: true,
    secure: process.env.NODE_ENV === "production",
    sameSite: "lax",
    path: "/",
    maxAge: SESSION_TTL_SECONDS,
  });
}

export async function clearSessionCookie(): Promise<void> {
  (await cookies()).delete(SESSION_COOKIE);
}
