import { headers } from "next/headers";

/** UI texts of the web fallback (de-AT default, English second). */
const de = {
  appName: "Piepliste",
  signInTitle: "Anmelden",
  email: "E-Mail",
  password: "Passwort",
  signIn: "Anmelden",
  signOut: "Abmelden",
  wrongCredentials: "E-Mail oder Passwort ist falsch.",
  tooManyAttempts: "Zu viele Versuche. Bitte in einer Minute erneut versuchen.",
  noAccountHint: "Konto anlegen und Barcodes scannen geht in der App für iPhone und Android.",
  listTitle: "Einkaufsliste",
  noHousehold: "Du bist noch in keinem Haushalt. Lege in der App einen Haushalt an oder tritt einem bei.",
  emptyList: "Die Liste ist leer.",
  done: "Erledigt",
  check: "Abhaken",
  uncheck: "Wieder offen",
  needsName: "Bitte in der App benennen",
  webHint: "Scannen ist nur in der App möglich.",
  privacy: "Datenschutz",
  dataSource: "Produktdaten: Open Food Facts (ODbL)",
  joinTitle: "Einladung in einen Haushalt",
  joinText: "Öffne diesen Link auf deinem Handy mit installierter Piepliste-App oder gib den Code in der App ein:",
  joinOpenApp: "In der App öffnen",
  lists: "Listen",
  categories: {
    obst_gemuese: "Obst & Gemüse",
    brot_backwaren: "Brot & Backwaren",
    milchprodukte: "Milchprodukte",
    fleisch_fisch: "Fleisch & Fisch",
    tiefkuehl: "Tiefkühl",
    vorrat: "Vorrat",
    getraenke: "Getränke",
    suesses_snacks: "Süßes & Snacks",
    drogerie: "Drogerie",
    sonstiges: "Sonstiges",
  },
};

export type Messages = typeof de;

const en: Messages = {
  appName: "Piepliste",
  signInTitle: "Sign in",
  email: "E-mail",
  password: "Password",
  signIn: "Sign in",
  signOut: "Sign out",
  wrongCredentials: "E-mail or password is wrong.",
  tooManyAttempts: "Too many attempts. Please try again in a minute.",
  noAccountHint: "Creating an account and scanning barcodes works in the iPhone and Android app.",
  listTitle: "Shopping list",
  noHousehold: "You are not in a household yet. Create or join one in the app.",
  emptyList: "The list is empty.",
  done: "Done",
  check: "Check off",
  uncheck: "Reopen",
  needsName: "Please name it in the app",
  webHint: "Scanning is only available in the app.",
  privacy: "Privacy",
  dataSource: "Product data: Open Food Facts (ODbL)",
  joinTitle: "Invitation to a household",
  joinText: "Open this link on your phone with the Piepliste app installed, or enter the code in the app:",
  joinOpenApp: "Open in the app",
  lists: "Lists",
  categories: {
    obst_gemuese: "Fruit & vegetables",
    brot_backwaren: "Bread & bakery",
    milchprodukte: "Dairy",
    fleisch_fisch: "Meat & fish",
    tiefkuehl: "Frozen",
    vorrat: "Pantry",
    getraenke: "Drinks",
    suesses_snacks: "Sweets & snacks",
    drogerie: "Drugstore",
    sonstiges: "Other",
  },
};

export async function messages(): Promise<{ t: Messages; lang: "de-AT" | "en" }> {
  const accept = (await headers()).get("accept-language") ?? "";
  const first = accept.split(",")[0]?.trim().toLowerCase() ?? "";
  return first.startsWith("en") ? { t: en, lang: "en" } : { t: de, lang: "de-AT" };
}
