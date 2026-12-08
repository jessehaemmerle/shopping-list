import { redirect } from "next/navigation";
import { webSession } from "@/src/web/session";

export const dynamic = "force-dynamic";

export default async function Home() {
  redirect((await webSession()) ? "/liste" : "/anmelden");
}
