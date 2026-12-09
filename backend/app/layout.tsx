import type { Metadata, Viewport } from "next";
import "./globals.css";
import { messages } from "@/src/web/i18n";

export const metadata: Metadata = {
  title: "Piepliste",
  description: "Gemeinsame Einkaufsliste",
  robots: { index: false, follow: false },
};

export const viewport: Viewport = { width: "device-width", initialScale: 1, themeColor: "#1f6f4a" };

export default async function RootLayout({ children }: { children: React.ReactNode }) {
  const { lang } = await messages();
  return (
    <html lang={lang}>
      <body>{children}</body>
    </html>
  );
}
