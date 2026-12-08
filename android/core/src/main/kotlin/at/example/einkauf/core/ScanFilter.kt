package at.example.einkauf.core

/**
 * Continuous scanning (SPEC §2 step 4): the same code is ignored for 2 s,
 * a different code is accepted at once.
 */
class DuplicateScanFilter(
    private val windowMillis: Long = 2_000,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private var lastCode: String? = null
    private var lastAt: Long = Long.MIN_VALUE

    fun accept(ean: String): Boolean {
        val now = clock()
        if (ean == lastCode && now - lastAt < windowMillis) {
            lastAt = now // keep ignoring while the code stays in view
            return false
        }
        lastCode = ean
        lastAt = now
        return true
    }

    fun reset() {
        lastCode = null
        lastAt = Long.MIN_VALUE
    }
}
