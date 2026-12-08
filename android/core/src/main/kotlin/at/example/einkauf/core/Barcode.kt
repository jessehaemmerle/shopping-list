package at.example.einkauf.core

/**
 * Barcode normalization (SPEC §5.1). Behaves exactly like the backend and
 * iOS implementations; all three run openapi/testdata/barcodes.json.
 */
data class NormalizedBarcode(
    /** EAN-13 (13 digits) or EAN-8 (8 digits). */
    val ean: String,
    /** In-store / weighed item (EAN-13 prefix 20–29). */
    val isInstore: Boolean,
)

object BarcodeNormalizer {
    const val EAN13 = "ean13"
    const val EAN8 = "ean8"
    const val UPCA = "upca"
    const val UPCE = "upce"
    private val supported = setOf(EAN13, EAN8, UPCA, UPCE)
    private val whitespace = Regex("\\s+")

    /** GS1 check digit for [body] (the digits without the check digit). */
    fun checkDigit(body: String): Int {
        var sum = 0
        for (i in body.indices) {
            val digit = body[body.length - 1 - i] - '0'
            sum += digit * if (i % 2 == 0) 3 else 1
        }
        return (10 - sum % 10) % 10
    }

    /** Expands an 8-digit UPC-E (number system 0/1, 6 digits, check digit) to UPC-A. */
    fun expandUpcE(upce: String): String? {
        if (upce.length != 8 || upce[0] !in "01" || !upce.all { it in '0'..'9' }) return null
        val ns = upce[0]
        val d = upce.substring(1, 7)
        val body = when (d[5]) {
            '0', '1', '2' -> "$ns${d[0]}${d[1]}${d[5]}0000${d[2]}${d[3]}${d[4]}"
            '3' -> "$ns${d[0]}${d[1]}${d[2]}00000${d[3]}${d[4]}"
            '4' -> "$ns${d[0]}${d[1]}${d[2]}${d[3]}00000${d[4]}"
            else -> "$ns${d[0]}${d[1]}${d[2]}${d[3]}${d[4]}0000${d[5]}"
        }
        return body + upce[7]
    }

    /**
     * Returns null for everything that is discarded silently: unsupported
     * symbologies, wrong length or characters, wrong check digit. Without a
     * symbology (manual entry) the type follows from the length.
     */
    fun normalize(raw: String, symbology: String? = null): NormalizedBarcode? {
        if (symbology != null && symbology !in supported) return null
        val code = raw.replace(whitespace, "")
        if (code.isEmpty() || !code.all { it in '0'..'9' }) return null
        val type = symbology ?: when (code.length) {
            13 -> EAN13
            12 -> UPCA
            8 -> EAN8
            else -> return null
        }
        val ean = when (type) {
            EAN13 -> code.takeIf { it.length == 13 }
            EAN8 -> code.takeIf { it.length == 8 }
            UPCA -> if (code.length == 12) "0$code" else null
            UPCE -> if (code.length == 8) expandUpcE(code)?.let { "0$it" } else null
            else -> null
        } ?: return null
        if (checkDigit(ean.dropLast(1)) != ean.last() - '0') return null
        return NormalizedBarcode(ean, isInstore = ean.length == 13 && ean[0] == '2')
    }
}
