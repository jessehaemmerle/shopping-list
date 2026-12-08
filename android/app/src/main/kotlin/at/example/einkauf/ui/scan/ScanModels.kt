package at.example.einkauf.ui.scan

/** A detected code before normalization. Symbology uses the names of `BarcodeNormalizer`. */
data class DetectedBarcode(val raw: String, val symbology: String?)

enum class ScanTarget { PRODUCTS, QR }
