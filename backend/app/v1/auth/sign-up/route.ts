import { clientIp, json, parseBody, route, omitNull } from "@/src/lib/http";
import { consumeLoginAttempt } from "@/src/lib/rate-limit";
import { signUpBody } from "@/src/lib/validation";
import { signUp } from "@/src/services/accounts";

export const POST = route(async (req) => {
  consumeLoginAttempt(clientIp(req.headers));
  const body = await parseBody(req, signUpBody);
  return json(omitNull(await signUp(body, { userAgent: req.headers.get("user-agent") }), "household"), 201);
});
