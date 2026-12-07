package co.lemonsquared.deeplink

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DeepLinkModelTest {
    @Test
    fun decodesResolvedLinkAndRepeatedQueryParameters() {
        val json = JSONObject(
            """
            {
              "id": "link_123",
              "url": "https://go.example.com/product?id=1&id=2",
              "pathname": "/product",
              "params": { "id": ["1", "2"], "source": "email" },
              "metadata": { "sku": "ABC" },
              "campaign": { "source": "newsletter" },
              "matchType": "direct",
              "linkId": "link_123",
              "clickId": "click_456"
            }
            """.trimIndent()
        )

        val link = DeepLink.fromJson(json)

        assertEquals("link_123", link.id)
        assertEquals("/product", link.pathname)
        assertEquals(listOf("1", "2"), link.params["id"])
        assertEquals(listOf("email"), link.params["source"])
        assertEquals("ABC", link.metadata.getString("sku"))
        assertEquals("direct", link.matchType)
        assertEquals("click_456", link.clickId)
    }

    @Test
    fun deferredOutcomesExposeRetryState() {
        val outcome = DeferredMatchOutcome.Processing(750)
        assertTrue(outcome is DeferredMatchOutcome.Processing)
        assertEquals(750L, (outcome as DeferredMatchOutcome.Processing).retryAfterMs)
    }
}
