# SPEC — Einkaufsliste mit Barcode-Scan (iOS, Android, Backend)

Stand: 2026-12-08 · Status: verbindlich für die Umsetzung. Änderungen nur mit Eintrag in `docs/DECISIONS.md`.

## 1. Ziel und Umfang

**Problem:** Wenn ein Lebensmittel aufgebraucht ist, soll es mit möglichst wenig Aufwand auf der gemeinsamen Einkaufsliste landen.

**Lösung:** App öffnen → Kamera auf den Barcode → Artikel steht für alle Haushaltsmitglieder auf der Liste. Im Supermarkt wird in derselben App abgehakt, auch ohne Netz.

**Im Umfang (Version 1.0):**

- Native Apps für iOS und Android mit gleichem Funktionsumfang
- Konto, Haushalt mit mehreren Mitgliedern, mehrere Listen pro Haushalt
- Barcode-Scan mit Dauer-Scan, Rückgängig, Modus Hinzufügen/Entfernen
- Produktauflösung über Open Food Facts mit eigenem Cache und eigenen Namen
- Einkaufsmodus mit Offline-Fähigkeit
- Live-Updates bei offener App, Push-Nachrichten sonst
- Widget und Sprach-/Schnellstart (Siri-Kurzbefehl, Android App Shortcut)
- Web-Fallback: Login und Liste ansehen/abhaken im Browser

**Nicht im Umfang (nicht bauen, auch nicht „vorbereiten“):**

- Vorratsverwaltung, Mindesthaltbarkeit, Preise, Rezepte
- Scan im Web-Fallback
- Tablet-spezifische Layouts, Apple Watch, Wear OS
- Bezahlfunktionen, Werbung, Analytics-SDKs von Drittanbietern

## 2. Nutzerablauf (Hauptpfad)

1. Registrieren (E-Mail + Passwort) → Haushalt anlegen **oder** per Einladungslink/QR-Code beitreten.
2. App startet direkt im Tab **Scannen** mit offener Kamera.
3. Barcode im Bild → Vibration + Banner „Vollmilch 3,5 % · Menge 2 · Rückgängig“ (4 s sichtbar).
4. Weitere Produkte ohne Tippen scannen. Derselbe Code wird innerhalb von 2 s ignoriert.
5. Alle anderen Haushaltsmitglieder sehen den Artikel sofort (offene App) oder bekommen einen Push.
6. Im Supermarkt: Tab **Liste** → Einkaufsmodus → abhaken. Ohne Netz wird lokal abgehakt und später synchronisiert.

## 3. Architektur

```
iOS-App (Swift) ─┐                      ┌─ PostgreSQL
                 ├─ HTTPS/JSON + SSE ─ Backend (Next.js) ─┼─ Open Food Facts API (nur bei unbekannter EAN)
Android (Kotlin)─┘                      └─ APNs / FCM (Push)
Web-Fallback (Next.js-Seiten, gleiche API)
```

- Die Apps senden nur EAN, Modus, Menge und Metadaten. Produktauflösung, Zusammenführung und Benachrichtigung passieren im Backend.
- `openapi/openapi.yaml` (OpenAPI 3.1) beschreibt jede Route. Generierte Clients:
  - iOS: `swift-openapi-generator` als Build-Plugin im Paket `ios/Packages/APIClient`
  - Android: `openapi-generator` (Generator `kotlin`, Bibliothek `jvm-retrofit2`, Serialisierung `kotlinx_serialization`) im Modul `:data`
  - Skript `scripts/gen-clients.sh` erzeugt beide.

## 4. Datenmodell (PostgreSQL, Drizzle)

Alle IDs sind UUID v7, Zeiten `timestamptz` in UTC. Jede Tabelle mit `created_at`, `updated_at`.

| Tabelle | Felder | Regeln |
| --- | --- | --- |
| `users` | id, email (unique, lowercase), name, password_hash | von Better Auth verwaltet |
| `sessions` | id, user_id, token_hash, device_name, platform (`ios`/`android`/`web`), expires_at, last_used_at | Token nur als Hash; einzeln widerrufbar |
| `households` | id, name | |
| `household_members` | household_id, user_id, role (`owner`/`member`) | PK (household_id, user_id); ein Nutzer ist in V1 in genau einem Haushalt |
| `household_invites` | id, household_id, code (8 Zeichen, A–Z 2–9 ohne verwechselbare), expires_at, created_by | 7 Tage gültig, mehrfach nutzbar bis Ablauf |
| `shopping_lists` | id, household_id, name, is_default, position | genau eine `is_default` pro Haushalt |
| `products` | ean (PK, 13 Stellen), name, brand, quantity_label, image_url, off_categories (text[]), category, source (`off`/`none`), fetched_at | globaler Cache |
| `product_overrides` | household_id, ean, name, category | PK (household_id, ean); hat Vorrang vor `products` |
| `list_items` | id, list_id, ean (nullable), name, quantity (int ≥ 1), category, status (`open`/`checked`), checked_at, added_by_user_id, version (int) | höchstens ein `open`-Eintrag pro (list_id, ean) – Unique-Index partiell |
| `scan_events` | id, user_id, household_id, list_id, ean, mode (`add`/`remove`), quantity, client_event_id (unique), scanned_at, result (jsonb), undone_at | Idempotenz und Verlauf |
| `push_tokens` | id, user_id, session_id, platform (`apns`/`fcm`), token (unique), updated_at | beim Logout löschen |

**Kategorien (feste Liste, Reihenfolge = Sortierung im Laden):** `obst_gemuese`, `brot_backwaren`, `milchprodukte`, `fleisch_fisch`, `tiefkuehl`, `vorrat`, `getraenke`, `suesses_snacks`, `drogerie`, `sonstiges`. Zuordnung aus `off_categories` über eine Mapping-Tabelle in `backend/src/services/categories.ts` mit Tests.

## 5. Fachregeln

### 5.1 Barcode-Normalisierung (in allen drei Codebasen identisch, gleiche Testvektoren)

- Erlaubt: EAN-13, EAN-8, UPC-A, UPC-E. Alles andere (QR, Code 128 …) ignorieren, ohne Fehlermeldung.
- UPC-A → EAN-13 durch vorangestellte `0`. UPC-E → zu UPC-A expandieren, dann wie oben. EAN-8 bleibt 8-stellig.
- Prüfziffer validieren; ungültige Codes verwerfen (kein Banner, kein Event).
- Codes mit Präfix `20`–`29` (Instore-/Gewichtsartikel) nicht bei Open Food Facts nachschlagen; als „Artikel aus der Frischetheke“ mit Benennen-Hinweis anlegen.
- Testvektoren liegen in `openapi/testdata/barcodes.json` und werden von allen drei Testsuites gelesen.

### 5.2 Scan-Verarbeitung (`POST /v1/scans`)

1. Für jedes Event: existiert `client_event_id` bereits → gespeichertes `result` unverändert zurückgeben.
2. EAN normalisieren und prüfen (5.1); ungültig → `result.status = "invalid"`.
3. Ziel-Liste: `list_id` aus dem Event, sonst Standardliste des Haushalts.
4. Produkt: `product_overrides` → `products` (falls `fetched_at` < 30 Tage) → Open Food Facts (Timeout 3 s). Bei Timeout/Fehler: Platzhalter „Unbekanntes Produkt“ anlegen, Nachladen per Hintergrundjob (Retry nach 1 min, 10 min, 1 h).
5. Modus `add`: offener Eintrag mit gleicher EAN → `quantity += qty`, sonst neuer Eintrag. Modus `remove`: `quantity -= qty`; bei ≤ 0 Eintrag löschen; kein Eintrag → `result.status = "not_on_list"`.
6. Event speichern, SSE-Event an den Haushalt senden, Push an alle anderen Mitglieder (gebündelt, siehe 5.5).
7. Antwort pro Event: `{ client_event_id, status: "added"|"incremented"|"removed"|"decremented"|"not_on_list"|"invalid"|"duplicate", item, product }`.

### 5.3 Rückgängig (`POST /v1/scans/{id}/undo`)

- Nur der Scannende, nur innerhalb von 10 min, nur einmal. Macht genau die Mengenänderung des Events rückgängig. Danach SSE-Event.

### 5.4 Synchronisierung und Konflikte

- `list_items.version` steigt bei jeder Änderung. `PATCH` sendet `version`; passt sie nicht → `409` mit aktuellem Stand.
- Abhaken offline: Client merkt sich die Änderung mit Zeitstempel; beim Sync gewinnt bei `409` der Status `checked` (Abhaken geht nie verloren), Mengen nimmt der Client vom Server.
- `GET /v1/lists/{id}/items?since=<cursor>` liefert Änderungen inkl. gelöschter IDs (`deleted: [...]`) für Delta-Sync.

### 5.5 Push

- Auslöser: neue Artikel auf einer Liste des Haushalts durch jemand anderen.
- Bündelung: höchstens eine Nachricht pro Nutzer und 5 min („3 neue Artikel: Milch, Brot, …“).
- Kein Push an Geräte mit gerade offener SSE-Verbindung desselben Nutzers.
- Versand direkt: APNs über HTTP/2 mit Token-Auth (.p8), FCM über HTTP v1 API. Ungültige Tokens (APNs 410, FCM `UNREGISTERED`) sofort löschen.

### 5.6 Open Food Facts

- `GET https://world.openfoodfacts.org/api/v2/product/{ean}.json?fields=product_name,product_name_de,brands,quantity,image_front_small_url,categories_tags`
- Eigener `User-Agent`: `Einkauf/1.0 (<KONTAKT-EMAIL>)` aus der Umgebungsvariable `OFF_USER_AGENT`.
- Name: `product_name_de` vor `product_name`; Marke vorangestellt, wenn nicht schon enthalten.
- Quelle in der App unter Einstellungen nennen (Daten unter ODbL).

## 6. API (Auszug, Details in `openapi.yaml`)

Basis `/v1`. Auth über `Authorization: Bearer <token>` außer bei Registrierung/Login. Fehlerformat überall: `{ "error": { "code": "string", "message": "string" } }`.

| Methode | Pfad | Zweck |
| --- | --- | --- |
| POST | `/v1/auth/sign-up`, `/v1/auth/sign-in`, `/v1/auth/sign-out` | Better Auth, liefert Bearer-Token |
| GET/DELETE | `/v1/me/sessions[/{id}]` | angemeldete Geräte ansehen und abmelden |
| POST | `/v1/households` | Haushalt anlegen |
| POST | `/v1/households/invites` | Einladung erzeugen → `{ code, url, expires_at }` |
| POST | `/v1/households/join` | `{ code }` → beitreten |
| GET | `/v1/lists` | Listen des Haushalts |
| GET | `/v1/lists/{id}/items?since=` | Einträge, Delta-Sync |
| POST | `/v1/lists/{id}/items` | manuell hinzufügen `{ name, quantity, category? }` |
| PATCH | `/v1/items/{id}` | `{ version, status?, quantity?, name? }` |
| DELETE | `/v1/items/{id}` | Eintrag löschen |
| POST | `/v1/scans` | `{ events: [ { client_event_id, ean, mode, quantity, scanned_at, list_id? } ] }`, max. 100 Events |
| POST | `/v1/scans/{id}/undo` | Rückgängig |
| PUT | `/v1/products/{ean}/override` | eigener Name/Kategorie für den Haushalt |
| GET | `/v1/events` | SSE-Stream des Haushalts: `item.upserted`, `item.deleted`, `list.changed` |
| PUT/DELETE | `/v1/push-tokens` | Push-Token registrieren/entfernen |

Rate-Limits: Scans 60/min pro Nutzer, Login 10/min pro IP.

## 7. Apps — Screens und Verhalten

Beide Apps haben dieselben vier Tabs: **Scannen** (Start), **Liste**, **Verlauf**, **Einstellungen**.

| Screen | Muss können |
| --- | --- |
| Onboarding | Registrieren/Login, Haushalt anlegen oder Code/QR scannen; Kamera-Berechtigung mit eigener Erklärung vorher |
| Scannen | Vollbild-Kamera, Fokusrahmen, Modus-Schalter Hinzufügen/Entfernen, Mengen-Stepper (Standard 1), Taschenlampe, „EAN eintippen“, Listen-Auswahl; Banner mit Rückgängig |
| Liste | nach Kategorie gruppiert (Reihenfolge aus §4), Wischen zum Abhaken/Löschen, manuell hinzufügen mit Autovervollständigung, Pull-to-Refresh |
| Einkaufsmodus | große Zeilen (≥ 56 pt/dp), Abhaken per Tipp, erledigte nach unten, Bildschirm bleibt an, funktioniert offline |
| Unbekannte Produkte | Liste der EANs ohne Namen, einmal benennen → `PUT /override` |
| Verlauf | letzte 50 Scans mit Status und Rückgängig (solange erlaubt) |
| Einstellungen | Haushalt und Mitglieder, Einladung (Link + QR), Listen verwalten, Geräte/Sessions, Datenquelle OFF, Konto löschen |

**Scan-Details (beide Plattformen):**

- iOS: `DataScannerViewController` mit `recognizedDataTypes: [.barcode(symbologies: [.ean13, .ean8, .upce])]`, `isHighFrameRateTrackingEnabled = true`. Auf Geräten ohne Unterstützung (`isSupported == false`) AVFoundation `AVCaptureMetadataOutput`.
- Android: CameraX `ImageAnalysis` + ML Kit `BarcodeScanning` mit Formaten `EAN_13`, `EAN_8`, `UPC_A`, `UPC_E`; Analyse mit `STRATEGY_KEEP_ONLY_LATEST`.
- Haptik: Erfolg kurz, unbekanntes Produkt doppelt, ungültig keine.
- Kamera läuft nur, solange der Tab sichtbar ist.

**Offline (beide Plattformen):**

- Lokale Datenbank: iOS SwiftData, Android Room. Tabellen: `pending_scans`, `pending_item_changes`, `cached_items`, `cached_products`.
- Scans gehen immer zuerst in `pending_scans` (UUID als `client_event_id`) und werden sofort, sonst bei Netzrückkehr, gestapelt gesendet. iOS: `NWPathMonitor` + `BGAppRefreshTask`; Android: `WorkManager` mit Netzwerk-Constraint.
- Banner zeigt offline lokal aufgelöste Namen aus `cached_products`, sonst „Gespeichert – wird gesendet“.

**Schnellstart:**

- iOS: Home-Screen-Quick-Action „Scannen“, App Intent `ScanIntent` (Siri: „In Piepliste scannen“), Widget (WidgetKit) mit Anzahl offener Artikel und Scan-Knopf (Deep Link `piepliste://scan`).
- Android: Static App Shortcut „Scannen“, Glance-Widget mit Anzahl offener Artikel und Scan-Knopf (Deep Link `piepliste://scan`).

**Barrierefreiheit:** Dynamic Type / Schriftgröße bis XXL ohne abgeschnittene Texte, VoiceOver/TalkBack-Labels für alle Bedienelemente, Kontrast ≥ 4,5:1, Banner zusätzlich als Ansage.

## 8. Sicherheit und Datenschutz

- Token: iOS Keychain (`kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly`), Android Keystore-verschlüsselt in DataStore. Nie in UserDefaults/SharedPreferences im Klartext.
- Nur HTTPS; App Transport Security ohne Ausnahmen, Android `cleartextTrafficPermitted=false`.
- Kamerabilder verlassen das Gerät nie und werden nicht gespeichert.
- Backend: jede Abfrage auf `household_id` des Nutzers begrenzt; Tests prüfen, dass fremde IDs `404` liefern.
- Konto löschen löscht alle personenbezogenen Daten sofort; Haushalt wird gelöscht, wenn das letzte Mitglied geht. Scan-Verlauf nach 90 Tagen automatisch löschen.
- Hosting in der EU. Datenschutzerklärung als Seite im Web-Fallback, verlinkt in beiden Apps.

## 9. Qualität und Tests

| Bereich | Pflicht |
| --- | --- |
| Backend | Vitest-Unit-Tests für Services; Integrationstests gegen echte Test-DB (Docker) für jede Route; Open Food Facts gemockt (`msw`) |
| iOS | XCTest für ViewModels, Barcode-Logik und Sync; mindestens ein XCUITest für Scan → Banner mit Test-Scanner-Eingabe |
| Android | JUnit für ViewModels, Barcode-Logik und Sync; Compose-UI-Test für Scan → Banner mit Fake-Analyzer |
| Vertrag | `pnpm openapi:lint`; Backend-Antworten in Tests gegen das Schema validiert |
| CI | GitHub Actions: Backend + Android auf Linux, iOS auf `macos-latest`; alle Jobs müssen grün sein |

Für Scan-Tests nie die echte Kamera voraussetzen: Scanner hinter einem Protokoll/Interface (`BarcodeSource`) kapseln und in Tests durch eine Fake-Quelle ersetzen.

## 10. Phasen

Jede Phase endet mit allen grünen Befehlen aus CLAUDE.md und einem Eintrag in `docs/PROGRESS.md`.

**Phase 0 – Repo-Grundgerüst**
- [ ] Ordnerstruktur, `docker-compose.yml`, `.env.example`, CI-Gerüst, `scripts/gen-clients.sh`
- [ ] Leeres Next.js-Projekt, leere Xcode- und Gradle-Projekte, die bauen
- Fertig, wenn: alle drei Projekte bauen in CI.

**Phase 1 – Backend-MVP**
- [ ] `openapi.yaml` vollständig für §6
- [ ] Drizzle-Schema + Migrationen für §4, Better Auth mit Bearer-Token
- [ ] Barcode-Logik §5.1, Scan-Verarbeitung §5.2, Undo §5.3, Open-Food-Facts-Anbindung §5.6
- Fertig, wenn: Integrationstest „Registrieren → Haushalt → Scan 4012345678901 zweimal → Liste zeigt Menge 2“ grün ist.

**Phase 2 – iOS-App: Scan und Liste**
- [ ] Generierter Client, Login, Onboarding, Tabs
- [ ] Scan-Screen nach §7 inkl. Banner und Rückgängig
- [ ] Liste und Einkaufsmodus (online)
- Fertig, wenn: auf dem Simulator mit Fake-Scanner der Hauptpfad §2 Schritte 1–4 funktioniert und Tests grün sind.

**Phase 3 – Android-App: Parität zu Phase 2**
- [ ] Gleicher Umfang wie Phase 2, `docs/PARITY.md` vollständig abgehakt
- Fertig, wenn: derselbe Hauptpfad im Emulator funktioniert und Tests grün sind.

**Phase 4 – Haushalt und Live-Updates**
- [ ] Einladung per Link/QR, Beitreten, Mitglieder
- [ ] SSE im Backend und in beiden Apps, Delta-Sync §5.4
- [ ] Unbekannte Produkte benennen, Verlauf
- Fertig, wenn: Scan auf Gerät A erscheint in < 2 s auf Gerät B (beide Plattformen kombiniert getestet).

**Phase 5 – Offline und Push**
- [ ] Lokale Datenbanken, Warteschlangen, Konfliktregeln §5.4
- [ ] APNs/FCM-Versand mit Bündelung §5.5
- Fertig, wenn: Test „10 Scans im Flugmodus → Netz an → genau 10 Events, keine Duplikate“ auf beiden Plattformen grün ist.

**Phase 6 – Schnellstart und Feinschliff**
- [ ] Widgets, Quick Action/App Shortcut, Siri-Intent, Deep Links
- [ ] Barrierefreiheit §7, Lokalisierung de-AT + en, App-Icons (Platzhalter)
- Fertig, wenn: Scan vom gesperrten Homescreen bis Banner in ≤ 3 Interaktionen möglich ist.

**Phase 7 – Release-Vorbereitung**
- [ ] Web-Fallback (Login, Liste ansehen/abhaken, Datenschutzerklärung)
- [ ] `docs/SETUP.md`: Signierung, APNs-Schlüssel, FCM, Store-Einträge, TestFlight, geschlossener Test bei Google Play
- [ ] Security-Check nach §8, Backups der Datenbank dokumentiert
- Fertig, wenn: Checkliste in `docs/SETUP.md` vollständig und alle Tests grün sind.

## 11. Offene Punkte (vor Beginn klären)

Entschieden am 2026-12-09 (`docs/DECISIONS.md`): App-Name „Piepliste“, Bundle-/Application-ID
`at.piepliste.app`, Kontakt `kontakt@piepliste.at`, Domain `piepliste.at`. Hosting-Ziel ist weiter offen.

- App-Name, Bundle-ID / Application-ID (Platzhalter: `at.example.einkauf`)
- Kontakt-E-Mail für `OFF_USER_AGENT`
- Hosting-Ziel des Backends (eigener VPS oder Homelab) und Domain
