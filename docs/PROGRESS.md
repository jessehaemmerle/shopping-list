# Stand

## 2026-12-08

### Erledigt

- **Backend** (Phase 1, 4, 5, 7): Vertrag `openapi/openapi.yaml`, Drizzle-Schema und Migrationen,
  Better Auth mit Bearer-Token, Scan-Verarbeitung, Rückgängig, Open Food Facts, Delta-Sync,
  SSE, Push-Bündelung (APNs/FCM), Aufräum-Jobs (Scan-Verlauf 90 Tage), Web-Fallback
  (Login, Liste ansehen/abhaken, Datenschutzerklärung, Einladungsseite), Dockerfile.
  152 Tests (Vitest, echte Test-DB, OFF über msw gemockt, alle Antworten gegen das Schema validiert).
- **Android** (Phase 3–6): Module `:core`, `:data`, `:app` — generierter Client, Room,
  WorkManager, Keystore-verschlüsselter Token, Hilt, Compose-UI aller Screens, Glance-Widget,
  App Shortcut, Deep Links, FCM (optional), de + en.
- **iOS** (Phase 2, 4–6): Pakete `EinkaufCore`, `APIClient` (swift-openapi-generator),
  `EinkaufData`; SwiftUI-App mit allen Screens, VisionKit + AVFoundation-Fallback,
  Keychain, NWPathMonitor + BGAppRefreshTask, APNs, Quick Action, App Intent,
  Widget (Home- und Sperrbildschirm), Deep Links, String Catalogs de + en.
- **CI**: `.github/workflows/ci.yml` (Backend mit PostgreSQL, Android, iOS-Pakete unter Linux, iOS auf macOS).
- **Vertragskorrekturen**: optionale Referenzen statt `oneOf`+`null`, `"off"` gequotet,
  Push-Token-Löschen per Query-Parameter (DECISIONS.md).
- **Prüf-Agenten** (Sicherheit, Android/Vertrag, iOS): keine kritischen Sicherheitsbefunde;
  alle kritischen und hohen Befunde behoben (Rate Limits/Client-IP, SSE-Revalidierung,
  OFF-Budget, Body-Limit; Android-Absturz bei Serverfehlern, SSE-Endlosschleife, Sync-Race,
  Gradle-Konfiguration, Benachrichtigungs-Berechtigung, Haushaltswechsel; iOS-Compilerfehler,
  Sync-Race, Live-Updates nach Anmeldung, Quick Action). Details in DECISIONS.md.

### Geprüft (auf der Entwicklungsmaschine, Linux)

| Prüfung | Ergebnis |
| --- | --- |
| Backend `pnpm lint`, `typecheck`, `test` (152), `openapi:lint`, `build`, `pnpm audit --prod --audit-level=high` | grün (1 Befund „moderate“) |
| Backend gegen laufenden Server: Registrieren → Haushalt → Scan zweimal → Menge 2, Web-Fallback mit Playwright (auch ohne JavaScript) | grün |
| Android `:core` (13 Tests) im echten Gradle-Projekt | grün |
| Android `:data` (16 Tests, davon 4 gegen das echte Backend: 10 Offline-Scans → genau 10 Events, Konflikt, SSE-Latenz, Delta-Sync; Tap während laufender Anfrage) | grün (Harness, siehe DECISIONS.md) |
| Android App-ViewModels (9 Tests), komplette App + Instrumentation-Tests kompilieren | grün (Harness) |
| iOS-Pakete mit Swift 6.2.4 unter Linux: `EinkaufCore` (7 Tests), `APIClient` (generiert + kompiliert), `EinkaufData` (20 Tests: SyncEngine 14, SessionStore 3, Banner-Regeln 3), 5 Wiederholungen, ThreadSanitizer | grün |

### Offen / nicht geprüft

- **iOS-App, Widget, `EinkaufTests` (inkl. SwiftData-Tests) und XCUITests** brauchen macOS/Xcode
  und wurden hier nicht gebaut; die Umstellung auf iOS 17 (`@Observable`, SwiftData) ist dort
  zum ersten Mal zu prüfen. Erste Prüfung ist der CI-Job `ios` (macos-15). Die Pakete darunter sind unter Linux
  kompiliert und getestet (dabei ein Linux-Fix in `Transport.swift`).
- **Android mit AGP** (Lint, KSP für Room/Hilt, `testDebugUnitTest`) braucht akzeptierte
  SDK-Lizenzen: `sdkmanager --licenses` einmal selbst ausführen.
- **Instrumentation-/UI-Tests** (Compose `ScanBannerUiTest`, XCUITest) brauchen Emulator/Simulator.
- Phase-4-Kriterium „Scan auf Gerät A erscheint in < 2 s auf Gerät B“ ist nur
  Backend↔Android-Client gemessen (39 ms), nicht auf zwei echten Geräten.

- Bekannte Restpunkte aus den Reviews (niedrig): Android-SSE läuft nur auf dem Listen-Tab
  (sonst Push); iOS-Rückgängig für einen Scan mit verlorener Antwort wird lokal entfernt
  (Android sendet ihn erst); iOS-Widget wird bei jeder Speicheränderung neu geladen;
  Fehlermeldung „abgelaufen“ statt „offline“ beim Rückgängig ohne Netz (iOS).

### Blocker / Entscheidungen des Owners

- Freigaben erteilt (2026-12-09): Name „Piepliste“ mit `at.piepliste.app`/`piepliste.at`, iOS 17 mit
  `@Observable` und SwiftData, ZXing. Offen: Domain registrieren, Hosting-Ziel.
- Signierung, APNs-Schlüssel, `google-services.json`, Store-Einträge: siehe `docs/SETUP.md`.
