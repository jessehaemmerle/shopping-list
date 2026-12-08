package at.example.einkauf.data

import at.example.einkauf.api.models.AuthResponse
import at.example.einkauf.api.models.ProductSource
import at.example.einkauf.api.models.ScanBatchResponse
import at.example.einkauf.data.api.ApiFactory
import at.example.einkauf.data.api.TokenProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Response shapes of openapi.yaml that once broke the generated clients. */
class ContractDecodingTest {
    private val json = ApiFactory(
        "http://localhost/",
        object : TokenProvider {
            override fun token(): String? = null
            override fun onUnauthorized(requestToken: String?) {}
        },
        "test",
    ).json

    @Test
    fun `product from Open Food Facts decodes source off`() {
        val body = """
            {"results":[{"client_event_id":"1b4e28ba-2fa1-11d2-883f-0016d3cca427","status":"added",
            "item":{"id":"2b4e28ba-2fa1-11d2-883f-0016d3cca427","list_id":"3b4e28ba-2fa1-11d2-883f-0016d3cca427",
            "ean":"4012345678901","name":"Milch","quantity":1,"category":"milchprodukte","status":"open",
            "checked_at":null,"added_by_user_id":null,"version":1,"needs_name":false,
            "created_at":"2026-12-08T10:00:00.000Z","updated_at":"2026-12-08T10:00:00.000Z"},
            "product":{"ean":"4012345678901","name":"Milch","brand":null,"quantity_label":null,"image_url":null,
            "category":"milchprodukte","source":"off","is_instore":false,"needs_name":false}},
            {"client_event_id":"4b4e28ba-2fa1-11d2-883f-0016d3cca427","status":"duplicate"}]}
        """.trimIndent()
        val response = json.decodeFromString(ScanBatchResponse.serializer(), body)
        assertEquals(ProductSource.OFF, response.results[0].product?.source)
        assertNull("omitted item", response.results[1].item)
        assertNull("omitted product", response.results[1].product)
    }

    @Test
    fun `sign-up without household`() {
        val body = """{"token":"t","user":{"id":"1b4e28ba-2fa1-11d2-883f-0016d3cca427","email":"a@example.at","name":"A"}}"""
        assertNull(json.decodeFromString(AuthResponse.serializer(), body).household)
    }
}
