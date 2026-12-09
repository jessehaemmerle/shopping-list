# Piepliste — Einkaufsliste per Barcode-Scan

Piep, und es steht auf der Liste: Was aufgebraucht ist, wird gescannt und steht sofort auf der gemeinsamen
Einkaufsliste des Haushalts. Native Apps für iOS (Swift/SwiftUI) und Android
(Kotlin/Compose), Backend mit Next.js, PostgreSQL und Open Food Facts.

| Ordner | Inhalt |
| --- | --- |
| `openapi/openapi.yaml` | API-Vertrag, einzige Quelle für die generierten Clients |
| `backend/` | Next.js-API, Web-Fallback (Liste ansehen/abhaken), Drizzle, Tests |
| `android/` | Module `:core` (Regeln), `:data` (Client, Room, Sync), `:app` (Compose) |
| `ios/` | Xcode-Projekt `Einkauf`, Pakete unter `ios/Packages` |
| `docs/` | `SPEC.md`, `DECISIONS.md`, `PARITY.md`, `PROGRESS.md`, `SETUP.md` |

Schnellstart und alle Befehle: [`CLAUDE.md`](CLAUDE.md#befehle).
Einrichtung, Signierung, Push und Release: [`docs/SETUP.md`](docs/SETUP.md).
Aktueller Stand und offene Punkte: [`docs/PROGRESS.md`](docs/PROGRESS.md).

Produktdaten: [Open Food Facts](https://openfoodfacts.org), Open Database License (ODbL).
