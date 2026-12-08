package co.lemonsquared.deeplink

import androidx.test.core.app.ApplicationProvider
import android.content.Context
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class DeepLinkClientInstallReferrerTest {
    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun injectedInstallReferrerIsSentWithDeferredMatchRequest() = runBlocking {
        server.enqueue(
            MockResponse()
                .setHeader("Content-Type", "application/json")
                .setBody("""{"data":{"status":"no_match","reason":"no_candidate"}}""")
        )
        var providerCalls = 0
        val provider = InstallReferrerProvider {
            providerCalls += 1
            InstallReferrerData(
                token = "click-token-123",
                clickTimeMs = 1_800_000_000_000,
                installBeginTimeMs = 1_800_000_010_000
            )
        }
        val context = ApplicationProvider.getApplicationContext<Context>()
        val client = DeepLinkClient(
            context = context,
            options = DeepLinkOptions(
                apiBaseUrl = server.url("/").toString().trimEnd('/'),
                publishableKey = "test_key"
            ),
            installReferrerProvider = provider
        )

        val outcome = client.matchDeferredLink()
        assertEquals(DeferredMatchOutcome.NoMatch("no_candidate"), outcome)
        assertEquals(1, providerCalls)

        val request = server.takeRequest()
        val body = JSONObject(request.body.readUtf8())
        assertEquals("click-token-123", body.getString("referrerToken"))
        assertEquals(1_800_000_000_000L, body.getLong("referrerClickTimeMs"))
        assertEquals(1_800_000_010_000L, body.getLong("installBeginTimeMs"))
        assertTrue(body.has("context"))
    }
}
