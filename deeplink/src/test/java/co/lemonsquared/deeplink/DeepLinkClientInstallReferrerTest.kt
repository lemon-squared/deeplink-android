package co.lemonsquared.deeplink

import android.content.Context
import android.net.Uri
import android.os.Looper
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
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf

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
    fun directAppLinkIsNotOverriddenByDeferredMatch() = runBlocking {
        server.enqueue(
            MockResponse()
                .setHeader("Content-Type", "application/json")
                .setBody(
                    """{"data":{"status":"matched","link":{"id":"deferred","url":"https://shop.example/deferred","pathname":"/deferred","params":{},"metadata":{},"matchType":"best_effort"}}}"""
                )
        )
        val context: Context = RuntimeEnvironment.getApplication()
        val client = DeepLinkClient(
            context = context,
            options = DeepLinkOptions(
                apiBaseUrl = server.url("/").toString().trimEnd('/'),
                publishableKey = "test_key",
                customSchemes = setOf("myapp")
            ),
            installReferrerProvider = InstallReferrerProvider { null }
        )
        val deliveredIds = mutableListOf<String>()
        client.onLink = { deliveredIds += it.id }

        client.handleIncomingUri(Uri.parse("myapp://product/42"))
        shadowOf(Looper.getMainLooper()).idle()
        val outcome = client.retryDeferredMatch()
        assertTrue(outcome is DeferredMatchOutcome.Matched)
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals(listOf("scheme:myapp"), deliveredIds)
    }

    @Test
    fun parsesDeterministicClickIdFromGooglePlayReferrerPayload() {
        assertEquals(
            "opaque-click-token",
            parseClickIdFromInstallReferrer("utm_source=campaign&click_id=opaque-click-token&utm_medium=email")
        )
    }

    @Test
    fun parsesClickIdWhenReferrerStartsWithQuestionMark() {
        assertEquals(
            "token%2Fwith%2Fencoding",
            parseClickIdFromInstallReferrer("?click_id=token%252Fwith%252Fencoding")
        )
    }

    @Test
    fun missingClickIdDoesNotProduceToken() {
        assertEquals(null, parseClickIdFromInstallReferrer("utm_source=campaign"))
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
        val context: Context = RuntimeEnvironment.getApplication()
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
