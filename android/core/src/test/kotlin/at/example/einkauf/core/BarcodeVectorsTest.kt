package at.example.einkauf.core

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Runs the shared vectors from openapi/testdata/barcodes.json (SPEC §5.1). */
class BarcodeVectorsTest {
    @Serializable
    data class Vector(val input: String, val symbology: String?, val expected: String?, val instore: Boolean, val note: String)

    @Serializable
    data class Vectors(val description: String, val vectors: List<Vector>)

    private val vectors: List<Vector> by lazy {
        val path = System.getProperty("barcodeVectors") ?: "../../openapi/testdata/barcodes.json"
        Json.decodeFromString<Vectors>(File(path).readText()).vectors
    }

    @Test
    fun allSharedVectors() {
        assertTrue("expected the shared vector file to contain cases", vectors.size > 30)
        val failures = vectors.mapNotNull { v ->
            val result = BarcodeNormalizer.normalize(v.input, v.symbology)
            val expected = v.expected?.let { NormalizedBarcode(it, v.instore) }
            if (result == expected) null else "${v.input} [${v.symbology}] (${v.note}): expected $expected, got $result"
        }
        assertEquals(failures.joinToString("\n"), 0, failures.size)
    }

    @Test
    fun checkDigitAndUpcE() {
        assertEquals(1, BarcodeNormalizer.checkDigit("401234567890"))
        assertEquals("042100005264", BarcodeNormalizer.expandUpcE("04252614"))
        assertNull(BarcodeNormalizer.expandUpcE("24252614"))
    }
}
