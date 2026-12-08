package at.example.einkauf.ui.onboarding

/** Extracts the invite code from a QR code / link (`…/join/ABCD-EFGH`) or returns the input. */
fun inviteCodeFrom(text: String): String =
    Regex("/join/([A-Za-z0-9-]{8,9})").find(text)?.groupValues?.get(1) ?: text.trim()
