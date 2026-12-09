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
        assertEquals(DeepLink.Scan, parseDeepLink("piepliste", "scan", null))
        assertEquals(DeepLink.Join("ABCDEFGH"), parseDeepLink("piepliste", "join", "/ABCDEFGH"))
        assertEquals(DeepLink.Join("ABCD-EFGH"), parseDeepLink("https", "piepliste.at", "/join/ABCD-EFGH"))
        assertNull(parseDeepLink("https", "piepliste.at", "/liste"))
        assertNull(parseDeepLink("piepliste", "other", null))
    }

    @Test
    fun inviteCodesFromQrAndInput() {
        assertEquals("ABCDEFGH", inviteCodeFrom("https://piepliste.at/join/ABCDEFGH"))
        assertEquals("abcd-efgh", inviteCodeFrom("  abcd-efgh "))
    }
}
