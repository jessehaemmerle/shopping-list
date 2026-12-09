export const metadata = { title: "Datenschutzerklärung – Piepliste" };

/**
 * Privacy policy (SPEC §8). Template text: operator, contact and hosting
 * details must be filled in before release (docs/SETUP.md).
 */
export default function PrivacyPage() {
  return (
    <main className="prose">
      <h1>Datenschutzerklärung</h1>
      <p className="hint">Stand: 8. Dezember 2026. Vorlage – vor Veröffentlichung Betreiber- und Kontaktdaten ergänzen und rechtlich prüfen lassen.</p>

      <h2>Verantwortlich</h2>
      <p>[Name und Anschrift des Betreibers] · E-Mail: [Kontakt-E-Mail]</p>

      <h2>Welche Daten wir verarbeiten</h2>
      <ul>
        <li>Konto: E-Mail-Adresse, Name, Passwort (nur als Hash gespeichert).</li>
        <li>Angemeldete Geräte: Gerätename, Plattform, Zeitpunkt der letzten Nutzung. Anmelde-Token speichern wir nur als Hash.</li>
        <li>Haushalt: Name, Mitglieder, Einkaufslisten und deren Einträge.</li>
        <li>Scans: gescannte Strichcodes (EAN), Zeitpunkt, Modus und Menge. Der Scan-Verlauf wird nach 90 Tagen automatisch gelöscht.</li>
        <li>Push-Nachrichten: Geräte-Token von Apple (APNs) bzw. Google (Firebase Cloud Messaging), nur wenn du Benachrichtigungen erlaubst. Beim Abmelden wird das Token gelöscht.</li>
      </ul>

      <h2>Kamera</h2>
      <p>Die App nutzt die Kamera nur zum Erkennen von Strichcodes auf dem Gerät. Kamerabilder werden weder gespeichert noch übertragen; nur die erkannte Nummer (EAN) verlässt das Gerät.</p>

      <h2>Zweck und Rechtsgrundlage</h2>
      <p>Wir verarbeiten die Daten, um die gemeinsame Einkaufsliste bereitzustellen (Art. 6 Abs. 1 lit. b DSGVO). Es gibt keine Werbung, kein Tracking und keine Analyse-Dienste von Drittanbietern.</p>

      <h2>Empfänger</h2>
      <ul>
        <li>Open Food Facts: Für unbekannte Strichcodes fragen wir die öffentliche Produktdatenbank ab. Dabei wird nur die EAN übertragen, keine personenbezogenen Daten. Produktdaten stehen unter der Open Database License (ODbL).</li>
        <li>Apple bzw. Google für die Zustellung von Push-Nachrichten.</li>
        <li>Hosting: [Anbieter], Rechenzentrum in der EU.</li>
      </ul>

      <h2>Speicherdauer und Löschung</h2>
      <p>
        Du kannst dein Konto jederzeit in der App unter Einstellungen löschen. Dabei werden alle personenbezogenen Daten sofort gelöscht. Einträge, die du auf einer
        gemeinsamen Liste angelegt hast, bleiben für die anderen Mitglieder ohne Bezug zu dir erhalten. Ein Haushalt wird gelöscht, wenn das letzte Mitglied austritt.
      </p>

      <h2>Deine Rechte</h2>
      <p>
        Du hast das Recht auf Auskunft, Berichtigung, Löschung, Einschränkung der Verarbeitung, Datenübertragbarkeit und Widerspruch. Beschwerden kannst du bei der
        Österreichischen Datenschutzbehörde (dsb.gv.at) einbringen.
      </p>
      <footer>
        <a href="/anmelden">Zurück</a>
      </footer>
    </main>
  );
}
