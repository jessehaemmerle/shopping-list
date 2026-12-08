import { clientIp, json, parseBody, route, omitNull } from "@/src/lib/http";
import { loginLimiter } from "@/src/lib/rate-limit";
import { signInBody } from "@/src/lib/validation";
import { signIn } from "@/src/services/accounts";

export const POST = route(async (req) => {
  loginLimiter.consume(`ip:${clientIp(req)}`);
  const body = await parseBody(req, signInBody);
  return json(omitNull(await signIn(body, { userAgent: req.headers.get("user-agent") }), "household"));
});
