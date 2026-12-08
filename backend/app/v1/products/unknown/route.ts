import { requireHousehold } from "@/src/auth/session";
import { authed, json } from "@/src/lib/http";
import { unknownProducts } from "@/src/services/products";

export const GET = authed(async (_req, ctx) => json(await unknownProducts(requireHousehold(ctx))));
