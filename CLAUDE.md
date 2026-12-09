# CLAUDE.md — Einkaufsliste (Barcode-Scan-App)

Native iOS- und Android-App: Nutzer scannen den EAN-Barcode eines aufgebrauchten Lebensmittels mit der Handykamera, das Backend löst ihn über Open Food Facts auf und setzt den Artikel auf die gemeinsame Einkaufsliste des Haushalts. Web ist nur Fallback (Liste ansehen, kein Scan).

Die vollständige Spezifikation steht in `docs/SPEC.md`. Lies sie vor jeder Aufgabe. Dort stehen Datenmodell, API, Abnahmekriterien und Phasen.

## Feste Entscheidungen (nicht neu verhandeln)

- **iOS:** Swift 6, SwiftUI, Mindestversion iOS 17 (seit 2026-12-09, für `@Observable` und SwiftData). Scan mit VisionKit `DataScannerViewController`, Fallback AVFoundation.
- **Android:** Kotlin, Jetpack Compose, minSdk 26 (Android 8). Scan mit CameraX + ML Kit Barcode Scanning.
- **Backend:** Next.js (App Router, nur Route Handlers für die API) + TypeScript strict, PostgreSQL, Drizzle ORM, Better Auth (Bearer-Token für die Apps), zod.
- **Vertrag:** `openapi/openapi.yaml` ist die einzige Quelle der Wahrheit für die API. Clients werden generiert, nie von Hand geschrieben.
- **Keine** Cross-Platform-Frameworks (kein React Native, Flutter, KMP). Keine Firebase-Abhängigkeit außer FCM für Android-Push.

Wenn eine Aufgabe eine dieser Entscheidungen berührt oder SPEC.md etwas offen lässt: anhalten und fragen, nicht raten.

## Repo-Struktur

```
openapi/openapi.yaml      API-Vertrag (zuerst ändern, dann Code)
backend/                  Next.js API + Web-Fallback, Drizzle-Schema, Tests
ios/                      Xcode-Projekt "Einkauf", Pakete unter ios/Packages
android/                  Gradle-Projekt, Module :app, :core, :data
docs/SPEC.md              Spezifikation
docs/DECISIONS.md         Neue Entscheidungen mit Datum und Begründung anhängen
docker-compose.yml        PostgreSQL für Entwicklung und Tests
```

## Befehle

```bash
# Backend
docker compose up -d db
cd backend && pnpm install
pnpm db:migrate            # Drizzle-Migrationen
pnpm dev                   # http://localhost:3000
pnpm test                  # Vitest, braucht laufende Test-DB
pnpm lint && pnpm typecheck
pnpm openapi:lint          # Redocly-Lint auf openapi/openapi.yaml

# iOS (nur auf macOS mit Xcode)
cd ios && xcodebuild -scheme Einkauf -destination 'platform=iOS Simulator,name=iPhone 16' -skipPackagePluginValidation test
swift test --package-path ios/Packages/EinkaufCore   # auch unter Linux
swift test --package-path ios/Packages/EinkaufData   # auch unter Linux
python3 scripts/gen-xcodeproj.py                     # Xcode-Projekt neu erzeugen (Targets/Settings)

# Android
cd android && ./gradlew lintDebug testDebugUnitTest
cd android && ./gradlew connectedDebugAndroidTest   # braucht Emulator
cd android && ./gradlew :data:test -Deinkauf.liveUrl=http://127.0.0.1:3000   # zusätzlich gegen laufendes Backend

# Clients aus openapi/openapi.yaml neu erzeugen
scripts/gen-clients.sh
```

Gibt es einen Befehl noch nicht, lege ihn in der jeweiligen Phase an und ergänze ihn hier.

## Arbeitsweise

1. Arbeite strikt Phase für Phase nach `docs/SPEC.md` §10. Eine Phase ist erst fertig, wenn alle Punkte unter „Fertig, wenn“ erfüllt und die Befehle oben grün sind.
2. API-Änderungen: erst `openapi.yaml` anpassen, dann `pnpm openapi:lint`, dann Clients neu generieren (`scripts/gen-clients.sh`), dann Backend, dann Apps.
3. Tests zuerst für Logik mit klaren Regeln (EAN-Prüfung, Mengen-Zusammenführung, Idempotenz, Offline-Sync).
4. Kleine Commits mit Conventional Commits (`feat(ios): …`, `fix(backend): …`). Nicht auf `main` pushen, ohne dass Tests laufen.
5. Feature-Parität: Was in einer App fertig ist, wird in `docs/PARITY.md` abgehakt. Die zweite Plattform folgt, bevor eine neue Funktion beginnt.
6. Am Ende jeder Sitzung: kurzer Stand in `docs/PROGRESS.md` (erledigt, offen, Blocker).

## Code-Regeln

- **Sprache:** Code, Bezeichner, Kommentare und Commits auf Englisch. UI-Texte auf Deutsch (de-AT) über Lokalisierungsdateien (`Localizable.xcstrings`, `strings.xml`), nie hart im Code. Englisch als zweite Sprache.
- **iOS:** MVVM mit `@Observable`, Swift Concurrency (`async/await`), keine Drittanbieter-Pakete außer `swift-openapi-generator`/`-runtime`/`-urlsession`.
- **Android:** MVVM mit ViewModel + `StateFlow`, Hilt für DI, Coroutines. Abhängigkeiten nur über `gradle/libs.versions.toml`.
- **Backend:** Jede Route validiert Eingaben mit zod. Jede Datenbankabfrage filtert auf den Haushalt des angemeldeten Nutzers. Keine Geschäftslogik in Route Handlers, sondern in `backend/src/services/`.
- Keine Secrets im Repo. `.env.example` pflegen; echte Werte kommen aus `.env.local` (gitignored).

## Was Claude Code nicht tun soll

- Keine Signierzertifikate, Provisioning Profiles, APNs-Schlüssel oder `google-services.json` erzeugen oder einchecken. Platzhalter und Anleitung in `docs/SETUP.md` reichen.
- Nichts in App Store Connect oder der Play Console veröffentlichen.
- Keine Abhängigkeit hinzufügen, die nicht in SPEC.md steht, ohne vorher zu fragen.
- Kamerabilder nie speichern oder senden. Nur die EAN verlässt das Gerät.
