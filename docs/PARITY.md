# Feature-Parität iOS / Android

✅ umgesetzt und getestet · 🟡 umgesetzt, auf dieser Plattform noch nicht gebaut/ausgeführt (siehe PROGRESS.md) · ❌ fehlt

| Funktion (SPEC) | iOS | Android | Tests |
| --- | --- | --- | --- |
| Registrieren, Login, Abmelden, 401 → Login | 🟡 | ✅ | Android-Data-Tests, Live-Backend-Test |
| Haushalt anlegen, per Code/Link/QR beitreten | 🟡 | ✅ | Backend-Integrationstests |
| Kamera-Erklärung vor der Berechtigung | 🟡 | ✅ | – |
| Scan: Vollbild, Fokusrahmen, Hinzufügen/Entfernen, Menge, Taschenlampe, EAN eintippen, Listen-Auswahl | 🟡 | ✅ | ScanViewModel-Tests (beide) |
| EAN-Normalisierung §5.1 mit gemeinsamen Testvektoren | ✅ (Linux `swift test` in CI) | ✅ | `openapi/testdata/barcodes.json` |
| Gleicher Code 2 s nur einmal, ungültige Codes still ignoriert | 🟡 | ✅ | Core-Tests (beide), ScanViewModel-Tests |
| Banner sofort (Cache), Server-Menge nachgereicht, „Gespeichert – wird gesendet“ offline | 🟡 | ✅ | ScanViewModel-Tests, Banner-Regeln |
| Rückgängig im Banner und im Verlauf | 🟡 | ✅ | Sync-Tests (offline/abgelaufen) |
| Haptik (Erfolg kurz, unbekannt doppelt) und Ansage für VoiceOver/TalkBack | 🟡 | ✅ | ScanViewModel-Tests |
| Kamera nur bei sichtbarem Tab | 🟡 | ✅ | – |
| Liste nach Kategorie, Wischen zum Abhaken/Löschen, Autovervollständigung, Pull-to-Refresh | 🟡 | ✅ | ListViewModel-Test (Android) |
| Einkaufsmodus (große Zeilen, erledigte unten, Display bleibt an, offline) | 🟡 | ✅ | Layout-Regeln (Core, beide) |
| Unbekannte Produkte benennen | 🟡 | ✅ | Backend-Integrationstests |
| Verlauf (50 Scans, Status, Rückgängig) | 🟡 | ✅ | Backend-Integrationstests |
| Einstellungen: Mitglieder, Einladung Link + QR, Listen verwalten, Geräte, OFF-Hinweis, Datenschutz, Konto löschen | 🟡 | ✅ | Backend-Integrationstests |
| Live-Updates per SSE + Delta-Sync nach Reconnect | 🟡 | ✅ | Android-Live-Test: 39 ms Latenz |
| Offline-Warteschlangen, „10 Scans offline → genau 10 Events“ | 🟡 | ✅ | SyncEngine-Tests (beide), Android zusätzlich gegen echtes Backend |
| Konfliktregeln (Abhaken gewinnt, Menge vom Server) | 🟡 | ✅ | SyncEngine-Tests (beide) |
| Push (APNs/FCM, gebündelt, lokalisiert) | 🟡 | ✅ | Backend-Tests für Bündelung |
| Token sicher gespeichert (Keychain / Keystore) | 🟡 | ✅ | Android: Token verschlüsselt auf Platte |
| Quick Action / App Shortcut „Scannen“ | 🟡 | ✅ | – |
| Siri-Intent `ScanIntent` | 🟡 | – (nur iOS laut SPEC) | – |
| Widget mit offenen Artikeln und Scan-Knopf | 🟡 (+ Sperrbildschirm) | ✅ | – |
| Deep Links `piepliste://scan`, `piepliste://join/CODE`, `https://…/join/CODE` | 🟡 | ✅ | Deep-Link-Tests (beide) |
| Lokalisierung de-AT + en | 🟡 | ✅ | gleiche Schlüssel auf beiden Plattformen |
| UI-Test Scan → Banner mit Fake-Scanner | 🟡 (XCUITest) | 🟡 (Compose-Test, braucht Emulator) | – |
