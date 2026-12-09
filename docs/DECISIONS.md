# Entscheidungen

Neue Entscheidungen werden unten angehängt (Datum, Entscheidung, Begründung).
Punkte mit **→ Freigabe nötig** weichen von CLAUDE.md/SPEC.md ab oder
füllen eine Lücke, die laut CLAUDE.md eigentlich vorher geklärt werden
soll. Die Umsetzung lief ohne Rückfragen; diese Punkte bitte bestätigen
oder ändern.

## 2026-12-08 — Platzhalter aus SPEC §11 → entschieden 2026-12-09

Vom Owner freigegeben: App-Name **„Piepliste“** (Piep beim Scannen, und es
steht auf der Liste).

- Bundle-/Application-ID `at.piepliste.app` (Widget `at.piepliste.app.widget`,
  App Group `group.at.piepliste.app`), URL-Schema `piepliste://`.
- Domain `piepliste.at` (Einladungslinks, Universal/App Links, Release-API-URL),
  Kontakt im `OFF_USER_AGENT`: `kontakt@piepliste.at`.
- Am 2026-12-09 hatten `piepliste.at`, `.app` und `.de` keinen DNS-Eintrag
  (vermutlich frei, nicht verbindlich geprüft). `nachschub.at`/`.app` waren
  vergeben. Ausweichname: „Scanzettel“ (Domains ebenfalls ohne Eintrag).
- Interne Bezeichner bleiben: Kotlin-Pakete und Android-`namespace`
  (`at.example.einkauf`), Xcode-Targets und Swift-Module (`Einkauf…`),
  Ordner, Gradle-Property-Namen. Nutzer sehen sie nie; ein Umbenennen ohne
  Android-Build auf der Entwicklungsmaschine wäre nur Risiko.
- Hosting: weiter offen. Das Backend läuft als Docker-Image (`backend/Dockerfile`) auf jedem EU-Host.

## 2026-12-08 — iOS: Mindestversion 16 vs. `@Observable` und SwiftData → entschieden 2026-12-09

Vom Owner entschieden: **Mindestversion iOS 17** (CLAUDE.md angepasst).

- ViewModels mit `@Observable` (`@State`/`@Bindable`/`@Environment` in den
  Views). Interne Zustände (Tasks, Continuations, Filter) sind
  `@ObservationIgnored`, damit sie keine Neuzeichnung auslösen.
- Offline-Speicher in SwiftData: je ein `@Model` für `pending_scans`,
  `pending_item_changes` (mit Position für die Reihenfolge), `cached_items`,
  `cached_products`, dazu Cursor und Listen als kleine JSON-Werte.
- `LocalStore` (Actor) bleibt die einzige Zugriffsstelle und hält die Tabellen
  im Speicher. Jede Änderung wird vor der Rückkehr geschrieben, nur die
  geänderten Zeilen. Ein Scan überlebt also einen Absturz direkt danach.
- Der SwiftData-Kontext wird erst beim ersten Zugriff auf dem Actor
  angelegt: Ein auf dem Main-Thread erzeugter Kontext ist an die Main-Queue
  gebunden und dürfte nicht vom Actor benutzt werden.
- Ein unlesbarer Speicher wird verworfen statt die App abstürzen zu lassen;
  er enthält nur Caches und die Offline-Warteschlange.
- Unter Linux (Paket-Tests) gibt es kein SwiftData: Dort speichert dieselbe
  Logik in eine JSON-Datei oder nur im Speicher. Die SwiftData-Schicht prüfen
  `EinkaufTests/SwiftDataStoreTests` im CI-Job `ios`.
- Keine Migration vom bisherigen JSON-Speicher: Die App war nie veröffentlicht.
- Folge: Geräte, die bei iOS 16 bleiben (iPhone 8/8 Plus/X), werden nicht unterstützt.

## 2026-12-08 — Android: zusätzliche Abhängigkeit ZXing (`com.google.zxing:core`) → freigegeben 2026-12-09

Für den Einladungs-QR-Code (SPEC §7 „Einladung (Link + QR)“) braucht Android
einen QR-Generator; ML Kit kann nur lesen. ZXing core (Apache-2.0, ohne
Android-Abhängigkeiten) ist in `gradle/libs.versions.toml` eingetragen.
iOS nutzt `CIFilter.qrCodeGenerator()` aus dem System. Vom Owner freigegeben,
damit beide Apps die Einladung gleich anbieten (Link, Code und QR).

## 2026-12-08 — Backend: Test-Werkzeuge

Nur als devDependencies: `ajv` + `ajv-formats` + `yaml` (Antworten in Tests
gegen `openapi.yaml` validieren, SPEC §9), `tsx` (Migrationsskript),
`msw` (Open Food Facts gemockt, SPEC §9). Keine Laufzeit-Abhängigkeiten außerhalb SPEC.

## 2026-12-08 — Backend: Auth-Details

- Better Auth speichert Session-Tokens nur als SHA-256-Hash (`lib/hash.ts`);
  ein Datenbank-Leak gibt keine gültigen Bearer-Tokens preis.
- Passwort-Hash in `accounts` (Better-Auth-Standard), Mindestlänge 8.
- Zusätzliche Tabellen über §4 hinaus: Better-Auth-Tabellen (`accounts`,
  `verifications`), `deleted_list_items` (Tombstones für Delta-Sync),
  `product_refresh_jobs` (OFF-Wiederholungen), `pending_push_items` und
  `push_dispatch_state` (Push-Bündelung §5.5).

## 2026-12-08 — Backend: Fachregeln, wo SPEC Details offenlässt

- Delta-Cursor `v1.<xmin>.<ms>` (PostgreSQL-Transaktions-ID, robust gegen Uhrzeit-Sprünge);
  unbekannte/zu alte Cursor → `reset: true` mit vollständiger Liste.
- Ein Scan mit bekannter `client_event_id` liefert das gespeicherte Ergebnis
  bzw. `duplicate`; es wird nie doppelt gezählt.
- Rückgängig über die `client_event_id` (die App kennt nur diese).
- Ohne `list_id` geht ein Scan auf die Standardliste, sonst auf die erste Liste.
- Unbekannte Produkte: `needs_name = true` am Artikel, Name = EAN bis zur Benennung.
- Rate Limits pro Instanz im Speicher: Scans 60/min, Login 10/min, Beitreten 10/min.
- `TRUST_PROXY` (Standard `false`): nur hinter einem Reverse Proxy auf `true`,
  sonst könnten Clients ihre IP für die Rate Limits fälschen.

## 2026-12-08 — Löschen von Artikeln nur online

Abhaken, Menge und Name funktionieren offline (Warteschlange
`pending_item_changes`). Löschen braucht eine Verbindung; offline zeigen
beide Apps „Zum Löschen wird eine Verbindung gebraucht.“ Begründung: SPEC §7
nennt keine Lösch-Warteschlange, und Löschen ist anders als Abhaken nicht
konfliktfrei zusammenführbar.

## 2026-12-08 — Android: FCM optional im Build

`google-services.json` wird nie eingecheckt (CLAUDE.md). Das Google-Services-
Plugin wird nur angewendet, wenn die Datei existiert; ohne sie baut die App
ohne Push (CI). Anleitung in `docs/SETUP.md`.

## 2026-12-08 — Vertrag: optionale Referenzen werden weggelassen statt `null`

`oneOf: [$ref, {type: null}]` (z. B. `ScanResult.item`, `AuthResponse.household`)
unterstützt swift-openapi-generator nicht: alle Teilschemata müssen unterstützt
sein, `null` ist es nicht, das Feld wäre im iOS-Client verschwunden. Diese
Felder sind jetzt optional und fehlen in der Antwort, wenn es keinen Wert gibt
(`omitNull` in `backend/src/lib/http.ts`). Felder mit `type: [string, 'null']`
bleiben unverändert (werden von beiden Generatoren unterstützt).

## 2026-12-08 — Vertrag: Enum-Wert `"off"` in Anführungszeichen

YAML-1.1-Parser (u. a. im Kotlin-Generator) lesen ein unquotiertes `off` als
`false`; der Android-Client hätte jedes Produkt aus Open Food Facts nicht
lesen können. Regressionstest: `ContractDecodingTest` (Android).

## 2026-12-08 — iOS: Struktur

- Pakete: `EinkaufCore` (EAN- und Sync-Regeln, keine Abhängigkeiten),
  `APIClient` (generierter Client, Middleware), `EinkaufData` (Offline-Speicher,
  Sync-Engine, Live-Events, Repositories). Core und Data laufen auch unter
  Linux (`swift test`, CI-Job `ios-packages`).
- Die App spricht mit dem Backend über das Protokoll `RemoteAPI`;
  `GeneratedRemoteAPI` setzt es mit dem generierten Client um. Enum-Werte
  werden über `rawValue` abgebildet, damit nur der Vertrag, nicht die
  generierten Case-Namen, maßgeblich ist.
- `Einkauf.xcodeproj` wird von `scripts/gen-xcodeproj.py` erzeugt (Xcode-16-
  Format mit synchronisierten Ordnern); neue Dateien brauchen keinen Eintrag.
- Dependency Injection von Hand (`AppEnvironment`), weil iOS außer dem
  OpenAPI-Generator keine Pakete verwenden darf.

## 2026-12-08 — Android: Prüfung ohne Android SDK

Auf der Entwicklungsmaschine waren die Android-SDK-Lizenzen nicht akzeptiert,
ein AGP-Build war deshalb nicht möglich. Geprüft wurde mit einem separaten
Gradle-Harness außerhalb des Repos (Kotlin/JVM, Android-Klassen aus
Robolectrics `android-all` nur zum Kompilieren): Module `core`, `data`,
App-ViewModels und die komplette App inklusive Instrumentation-Tests
kompilieren, alle JVM-Tests laufen. Lint, KSP (Room/Hilt) und
Instrumentation-Tests laufen erst in CI bzw. lokal mit SDK.

## 2026-12-08 — Sicherheits-Review: umgesetzt

- **Client-IP**: nur mit `TRUST_PROXY=true`, und dann der **rechteste** Eintrag
  aus `X-Forwarded-For` (vom eigenen Proxy angehängt; linke Einträge kann der
  Client fälschen), sonst `X-Real-IP`. Ohne bekannte IP teilen sich alle Anfragen
  einen großzügigen Topf (300/min), damit niemand alle Logins sperren kann.
  Produktion mit `TRUST_PROXY=false` loggt beim Start eine Warnung.
- **Login**: zusätzlich höchstens 5 Fehlversuche pro E-Mail-Adresse in 15 Minuten
  (unabhängig von der IP; erfolgreiche Anmeldungen zählen nicht).
- **Rate Limiter**: Speicher begrenzt (Aufräumen höchstens einmal pro Sekunde,
  harte Obergrenze 50 000 Schlüssel).
- **Scans**: 60 **Anfragen**/min pro Nutzer, nicht Events – sonst käme eine
  Offline-Warteschlange mit 100 Events nie durch (Vertrag präzisiert).
- **Open Food Facts**: instanzweit höchstens 80 Abrufe/min (OFF erlaubt 100);
  darüber Platzhalter + Hintergrund-Wiederholung. `GET /v1/products/{ean}`
  120/min pro Nutzer.
- **SSE**: Sitzung und Mitgliedschaft werden bei jedem Ping (20 s) geprüft, der
  Stream endet nach Abmelden/Austritt; höchstens 3 Streams pro Sitzung.
- **Request-Body**: wird gestreamt gelesen und bei 256 KB abgebrochen (auch ohne
  `Content-Length`).
- **Push-Token**: Format `^[A-Za-z0-9_:-]+$` im Vertrag und in zod.
- **iOS**: Ein Token aus einer früheren Installation (Keychain überlebt das
  Löschen der App) wird beim ersten Start entfernt; Keychain-Fehler werden geloggt.
- **Docker**: Code im Image gehört root und ist für den App-Nutzer nur lesbar.
- **CI**: `pnpm audit --prod --audit-level=high`.

## 2026-12-08 — Sicherheits-Review: bewusst offen (V1)

- Einladungscodes können nicht widerrufen oder neu erzeugt werden; sie laufen
  nach 7 Tagen ab. (Später: „Code neu erzeugen“ für Owner.)
- Registrierung verrät, ob eine E-Mail existiert (`409 email_taken`). Ohne
  E-Mail-Bestätigung nicht vermeidbar; Rate Limits bremsen das Abfragen.
- Web-Fallback: Cookie ohne `__Host-`-Präfix, CSP ohne Nonces.
- Scan-Verlauf eines ausgetretenen Mitglieds bleibt bis zur 90-Tage-Löschung im
  Haushalt sichtbar.

## 2026-12-08 — Vertrag: Push-Token beim Löschen als Query-Parameter

`DELETE /v1/push-tokens?token=…` statt Request-Body: Retrofit (und andere
Clients) können mit DELETE keinen Body senden. Methode und Pfad bleiben wie in
SPEC §6. Das Token steht damit in der URL; Reverse-Proxy-Logs sollten Query-
Strings für diesen Pfad nicht speichern.

## 2026-12-08 — Offline-Sync: Änderungen während einer laufenden Anfrage

Eine Synchronisierung entfernt nur die Warteschlangen-Einträge, die sie gesendet
hat; spätere Taps (z. B. Abhaken und sofort wieder Aufheben) bleiben in der
Warteschlange, werden auf die neue Server-Version umgestellt und bleiben in der
Liste sichtbar. Server-Antworten, SSE-Events und Scan-Ergebnisse wenden noch
nicht gesendete lokale Änderungen erneut an. Ein Rückgängig für einen Scan,
dessen Anfrage das Gerät schon verlassen hat (Antwort evtl. verloren), geht
immer an den Server, nie nur lokal.

## 2026-12-09 — Betrieb vorerst unter fehlt.haemmerle.cloud

Auf Wunsch des Owners läuft das Backend „aktuell mal“ unter `https://fehlt.haemmerle.cloud`
auf dem eigenen Server statt unter `piepliste.at`.

- Stack `deploy/compose.yaml`: Backend und PostgreSQL in einem eigenen Compose-Projekt,
  Datenbank nur im internen Netz, Backend nur auf `127.0.0.1:18120`, Dateisystem schreibgeschützt,
  ohne Capabilities, 512 MB Speichergrenze. TLS macht der vorhandene Caddy der Agent-Suite.
- Die Apps verwenden die Adresse im Release-Build; Einladungslinks (`APP_BASE_URL`) und
  Universal/App Links zeigen auf sie. App-Name und IDs (`at.piepliste.app`) bleiben.
- `OFF_USER_AGENT` nennt die Website statt einer E-Mail-Adresse (keine Kontaktadresse festgelegt).
- Push bleibt aus, bis Schlüssel hinterlegt sind. Die Datenbank ist noch nicht im Backup der
  Agent-Suite.
