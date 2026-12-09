# Setup und Release

Was nicht ins Repo gehört (Signierung, Schlüssel, `google-services.json`) und
was vor dem ersten Release einmal von Hand zu tun ist. App-Name
„Piepliste“, IDs `at.piepliste.app`. Das Backend läuft vorerst unter
`https://fehlt.haemmerle.cloud` (API, Web-Fallback, Einladungslinks); die Apps
verwenden diese Adresse im Release-Build (siehe `docs/DECISIONS.md`).

## 1. Entwicklung lokal

```bash
docker compose up -d db
cp .env.example backend/.env.local     # BETTER_AUTH_SECRET setzen: openssl rand -base64 32
cd backend && pnpm install && pnpm db:migrate && pnpm dev
```

- **Android**: Android Studio oder SDK mit akzeptierten Lizenzen (`sdkmanager --licenses`).
  API-URL in `android/gradle.properties` (`einkauf.apiUrl.debug`, Standard `http://10.0.2.2:3000`
  für den Emulator; Klartext ist nur im Debug-Build und nur für diese Adresse erlaubt).
- **iOS**: Xcode 16+, `ios/Einkauf.xcodeproj` öffnen. Debug spricht mit `http://localhost:3000`
  (Simulator). Paket-Plugins beim ersten Build erlauben (Generator) oder
  `xcodebuild -skipPackagePluginValidation`. Neue Swift-Dateien einfach in die Ordner legen;
  Projektänderungen (Targets, Settings) in `scripts/gen-xcodeproj.py`, dann ausführen.
- **API ändern**: `openapi/openapi.yaml` → `pnpm openapi:lint` → `scripts/gen-clients.sh` → Backend → Apps.

## 2. iOS-Signierung (nicht im Repo)

1. Apple Developer Program, App-ID `at.piepliste.app` mit Capabilities:
   Push Notifications, App Groups (`group.at.piepliste.app`), Associated Domains.
2. Zweite App-ID `at.piepliste.app.widget` mit derselben App Group.
3. In Xcode bei beiden Targets das Team wählen („Automatically manage signing“).
   `DEVELOPMENT_TEAM` nicht committen (lokal oder per `xcodebuild DEVELOPMENT_TEAM=…`).
4. Release: in `ios/Config/Einkauf.entitlements` `aps-environment` auf `production`
   (oder per Build-Setting überschreiben), Release-API-URL in `scripts/gen-xcodeproj.py`.

## 3. APNs-Schlüssel (Backend)

1. developer.apple.com → Keys → neuer Schlüssel mit „Apple Push Notifications service“.
2. `.p8` herunterladen und **nur auf dem Server** ablegen (z. B. `/etc/einkauf/apns.p8`, Rechte 600).
3. In `backend/.env.local` bzw. der Server-Umgebung: `APNS_KEY_ID`, `APNS_TEAM_ID`,
   `APNS_BUNDLE_ID=at.piepliste.app`, `APNS_PRIVATE_KEY_PATH`, `APNS_SANDBOX=false` für TestFlight/App Store.
4. Beim Start loggt das Backend `[jobs] started (apns: on, …)`.

## 4. FCM (Android-Push)

1. Firebase-Projekt anlegen, Android-App `at.piepliste.app` hinzufügen.
2. `google-services.json` nach `android/app/` legen — ist in `.gitignore`. Nur mit dieser Datei
   wird das Google-Services-Plugin angewendet und `BuildConfig.PUSH_ENABLED = true`.
3. Für das Backend ein Service-Account-JSON mit der Rolle „Firebase Cloud Messaging API Admin“
   erzeugen, auf dem Server ablegen, `FCM_SERVICE_ACCOUNT_PATH` setzen.
4. Analytics ist im Manifest abgeschaltet; es wird nur FCM verwendet.

## 5. Android-Signierung (nicht im Repo)

1. Upload-Keystore erzeugen: `keytool -genkeypair -v -keystore upload.jks -keyalg RSA -keysize 4096 -validity 10000 -alias upload`.
2. Außerhalb des Repos aufbewahren; Pfad und Passwörter in `~/.gradle/gradle.properties`
   oder als CI-Secrets, nie in `android/gradle.properties`.
3. Play App Signing aktivieren (Google verwaltet den App-Signaturschlüssel).

## 6. Universal Links / App Links (Einladungslinks)

Einladungslinks haben die Form `https://fehlt.haemmerle.cloud/join/CODE`. Ohne die folgenden
Dateien öffnen sie die Web-Seite mit dem Code (funktioniert immer); mit ihnen direkt die App.

- iOS: `https://fehlt.haemmerle.cloud/.well-known/apple-app-site-association`
  ```json
  {"applinks":{"details":[{"appIDs":["TEAMID.at.piepliste.app"],"components":[{"/":"/join/*"}]}]}}
  ```
- Android: `https://fehlt.haemmerle.cloud/.well-known/assetlinks.json` mit dem SHA-256 des
  App-Signaturschlüssels aus der Play Console.

Beide Dateien am Reverse Proxy ausliefern (`Content-Type: application/json`).

## 7. Store-Einträge

Nichts davon wird automatisch veröffentlicht.

- **App Store Connect**: App anlegen (Name, Bundle-ID), Kategorie „Essen und Trinken“,
  Datenschutzangaben: E-Mail, Name (Konto), Produktinteraktion (Scans) — mit dem Konto verknüpft,
  kein Tracking. Kamera: nur Barcodes, keine Bilder. Datenschutz-URL `https://fehlt.haemmerle.cloud/datenschutz`.
  Screenshots: 6,9" und 6,5". Export Compliance: nur Standard-HTTPS (`ITSAppUsesNonExemptEncryption = false`).
- **Play Console**: App anlegen, Data-Safety-Formular entsprechend, Zielgruppe ab 18,
  Datenschutz-URL wie oben, Berechtigung Kamera begründen.
- Quellenangabe Open Food Facts (ODbL) ist in den Einstellungen beider Apps enthalten.

## 8. TestFlight und geschlossener Test

- **TestFlight**: `Product → Archive` (Release), hochladen, interne Tester hinzufügen.
  Vorher APNs auf Produktion stellen (Abschnitt 2/3).
- **Google Play, geschlossener Test**: `./gradlew bundleRelease`, AAB in „Geschlossener Test“
  hochladen, Testergruppe (E-Mail-Liste) anlegen. Für neue private Konten verlangt Google
  einen geschlossenen Test mit Testern über 14 Tage vor der Produktion.

## 9. Backend-Betrieb

### Laufender Betrieb (fehlt.haemmerle.cloud)

- Stack: `deploy/compose.yaml` (Backend + PostgreSQL 18), Compose-Projekt `piepliste`.
  Secrets in `deploy/.env` (Rechte 600, gitignored; Vorlage `deploy/env.example`).
- Start/Update: `cd deploy && sudo docker compose up -d --build` (Migrationen laufen beim Start).
- Das Backend lauscht nur auf `127.0.0.1:18120`; die Datenbank hat keinen Port und kein Internet.
- TLS und öffentliche Adresse: Caddy der Agent-Suite, Datei
  `~/agent-suite/proxy/sites/piepliste.caddy`. Neue Seiten wirken erst nach einem Neustart des
  Proxys (`sudo docker restart agent-suite-proxy`, wenige Sekunden Unterbrechung für alle Seiten).
- Push ist aus, bis APNs-/FCM-Schlüssel hinterlegt sind (Abschnitte 3 und 4).

- Docker-Image: `docker build -t einkauf-backend backend/`; Container mit `.env`-Werten aus der
  Server-Umgebung, PostgreSQL 18, TLS am Reverse Proxy, `TRUST_PROXY=true` nur dahinter.
- Migrationen: das Image führt sie beim Start aus (`RUN_MIGRATIONS=true`, Standard); bei mehreren Instanzen nur in einer.
- Nur **eine** Instanz mit `JOBS_ENABLED=true` (Push-Bündelung, OFF-Wiederholungen, Aufräumen).
  Rate Limits und SSE-Verteilung sind für eine Instanz ausgelegt.

### Backups

- Täglich: `pg_dump --format=custom --file=einkauf-$(date +%F).dump "$DATABASE_URL"`
  (Cron/Systemd-Timer), verschlüsselt außer Haus kopieren (z. B. `restic`), 30 Tage aufbewahren.
- Wiederherstellung monatlich testen: `pg_restore --clean --dbname=einkauf_restore einkauf-….dump`.
- Gelöschte Konten bleiben in Backups bis zum Ablauf der Aufbewahrung; in der
  Datenschutzerklärung erwähnt.

## 10. Sicherheits-Checkliste (SPEC §8)

| Punkt | Umsetzung | Geprüft |
| --- | --- | --- |
| Token iOS nur in der Keychain (`AfterFirstUnlockThisDeviceOnly`) | `KeychainSecretStore` | Code-Review |
| Token Android Keystore-verschlüsselt (AES-GCM) in DataStore | `KeystoreCipher`, `SessionStore` | Test: Token nie im Klartext auf Platte |
| Nur HTTPS; ATS ohne Ausnahmen; Android `cleartextTrafficPermitted=false` | Info.plist ohne ATS-Ausnahme; Debug-Ausnahme nur für `10.0.2.2` im Android-Debug-Build | Konfiguration |
| Kamerabilder verlassen das Gerät nie | Scanner liefert nur den Barcode-String (`DetectedBarcode`) | Code-Review |
| Jede Abfrage auf den Haushalt begrenzt, fremde IDs → 404 | Services filtern auf `household_id` | Backend-Integrationstests |
| Konto löschen löscht personenbezogene Daten sofort; letzter geht → Haushalt weg | `deleteAccount`, `removeMembership` | Backend-Tests |
| Scan-Verlauf nach 90 Tagen gelöscht | täglicher Job (`maintenance.ts`) | Backend-Test |
| Session-Tokens nur gehasht in der DB | `hashToken` | Backend-Test |
| Rate Limits Login/Beitreten/Scans | `rate-limit.ts` | Backend-Tests |
| Sicherheits-Header im Web-Fallback (CSP, X-Frame-Options, HttpOnly-Cookies) | `next.config.ts` | Playwright-Smoke-Test |
| Keine Secrets im Repo | `.gitignore`, `.env.example` | `git grep` vor Release |
| Hosting in der EU | Server-Standort wählen | offen |

## 11. Release-Checkliste

- [ ] Platzhalter (IDs, Domain, Kontakt) ersetzt, Freigaben aus `docs/DECISIONS.md` erledigt
- [ ] CI grün (Backend, Android, iOS-Pakete, iOS)
- [ ] `./gradlew connectedDebugAndroidTest` auf Emulator grün; XCUITest auf Simulator grün
- [ ] Zwei Geräte (iOS + Android) im selben Haushalt: Scan erscheint in < 2 s auf dem anderen
- [ ] Flugmodus: 10 Scans → Netz an → genau 10 Einträge im Verlauf (beide Plattformen)
- [ ] APNs (Produktion) und FCM auf echten Geräten empfangen
- [ ] AASA und assetlinks.json ausgeliefert, Einladungslink öffnet die App
- [ ] Datenschutzerklärung mit echten Angaben (Verantwortlicher, Hosting, Kontakt)
- [ ] Backups eingerichtet und Wiederherstellung getestet
- [ ] TestFlight-Build und geschlossener Play-Test verteilt
