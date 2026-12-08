/**
 * Barcode normalization (SPEC §5.1). Must behave exactly like the iOS and
 * Android implementations; all three run openapi/testdata/barcodes.json.
 */

export type Symbology = "ean13" | "ean8" | "upca" | "upce";

export type NormalizedBarcode = {
  /** EAN-13 (13 digits) or EAN-8 (8 digits). */
  ean: string;
  /** In-store / weighed item (EAN-13 prefix 20–29): never looked up at Open Food Facts. */
  isInstore: boolean;
};

const SUPPORTED = new Set<string>(["ean13", "ean8", "upca", "upce"]);

/** GS1 check digit for the given digits (without the check digit). */
export function checkDigit(body: string): number {
  let sum = 0;
  for (let i = 0; i < body.length; i++) {
    const digit = body.charCodeAt(body.length - 1 - i) - 48;
    sum += digit * (i % 2 === 0 ? 3 : 1);
  }
  return (10 - (sum % 10)) % 10;
}

function hasValidCheckDigit(code: string): boolean {
  return checkDigit(code.slice(0, -1)) === code.charCodeAt(code.length - 1) - 48;
}

/** Expands an 8-digit UPC-E (number system, 6 digits, check digit) to UPC-A. */
export function expandUpcE(upce: string): string | null {
  if (!/^[01][0-9]{7}$/.test(upce)) return null;
  const ns = upce[0]!;
  const d = upce.slice(1, 7);
  const [d1, d2, d3, d4, d5, d6] = d.split("") as [string, string, string, string, string, string];
  let body: string;
  if (d6 === "0" || d6 === "1" || d6 === "2") body = `${ns}${d1}${d2}${d6}0000${d3}${d4}${d5}`;
  else if (d6 === "3") body = `${ns}${d1}${d2}${d3}00000${d4}${d5}`;
  else if (d6 === "4") body = `${ns}${d1}${d2}${d3}${d4}00000${d5}`;
  else body = `${ns}${d1}${d2}${d3}${d4}${d5}0000${d6}`;
  return body + upce[7];
}

/**
 * Normalizes a scanned or typed code. Returns null for anything that must be
 * discarded silently: unsupported symbologies, wrong length, wrong check digit.
 * Without a symbology (manual entry, API input) the type follows from the
 * length: 13 = EAN-13, 12 = UPC-A, 8 = EAN-8.
 */
export function normalizeBarcode(raw: string, symbology?: string | null): NormalizedBarcode | null {
  if (symbology != null && !SUPPORTED.has(symbology)) return null;
  const code = raw.replace(/\s+/g, "");
  if (!/^[0-9]+$/.test(code)) return null;

  const type: Symbology | null =
    (symbology as Symbology | null | undefined) ??
    (code.length === 13 ? "ean13" : code.length === 12 ? "upca" : code.length === 8 ? "ean8" : null);

  let ean: string;
  switch (type) {
    case "ean13":
      if (code.length !== 13) return null;
      ean = code;
      break;
    case "ean8":
      if (code.length !== 8) return null;
      ean = code;
      break;
    case "upca":
      if (code.length !== 12) return null;
      ean = `0${code}`;
      break;
    case "upce": {
      if (code.length !== 8) return null;
      const upca = expandUpcE(code);
      if (!upca) return null;
      ean = `0${upca}`;
      break;
    }
    default:
      return null;
  }
  if (!hasValidCheckDigit(ean)) return null;
  return { ean, isInstore: ean.length === 13 && ean[0] === "2" };
}
