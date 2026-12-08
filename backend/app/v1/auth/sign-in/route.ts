import { clientIp, json, parseBody, route, omitNull } from "@/src/lib/http";
import { consumeLoginAttempt } from "@/src/lib/rate-limit";
import { signInBody } from "@/src/lib/validation";
import { signIn } from "@/src/services/accounts";

export const POST = route(async (req) => {
  consumeLoginAttempt(clientIp(req.headers));
  const body = await parseBody(req, signInBody);
  return json(omitNull(await signIn(body, { userAgent: req.headers.get("user-agent") }), "household"));
});
