package at.example.einkauf

import at.example.einkauf.ui.DeepLink
import at.example.einkauf.ui.onboarding.inviteCodeFrom
import at.example.einkauf.ui.parseDeepLink
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ParsingTest {
    @Test
    fun deepLinks() {
        assertEquals(DeepLink.Scan, parseDeepLink("einkauf", "scan", null))
        assertEquals(DeepLink.Join("ABCDEFGH"), parseDeepLink("einkauf", "join", "/ABCDEFGH"))
        assertEquals(DeepLink.Join("ABCD-EFGH"), parseDeepLink("https", "einkauf.example.at", "/join/ABCD-EFGH"))
        assertNull(parseDeepLink("https", "einkauf.example.at", "/liste"))
        assertNull(parseDeepLink("einkauf", "other", null))
    }

    @Test
    fun inviteCodesFromQrAndInput() {
        assertEquals("ABCDEFGH", inviteCodeFrom("https://einkauf.example.at/join/ABCDEFGH"))
        assertEquals("abcd-efgh", inviteCodeFrom("  abcd-efgh "))
    }
}
