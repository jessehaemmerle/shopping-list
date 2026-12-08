import { clientIp, json, parseBody, route, omitNull } from "@/src/lib/http";
import { loginLimiter } from "@/src/lib/rate-limit";
import { signUpBody } from "@/src/lib/validation";
import { signUp } from "@/src/services/accounts";

export const POST = route(async (req) => {
  loginLimiter.consume(`ip:${clientIp(req)}`);
  const body = await parseBody(req, signUpBody);
  return json(omitNull(await signUp(body, { userAgent: req.headers.get("user-agent") }), "household"), 201);
});
