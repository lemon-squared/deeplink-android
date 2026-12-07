package co.lemonsquared.deeplink

import android.content.Context
import android.os.Build
import android.net.Uri
import android.os.Handler
import android.os.Looper
import com.android.installreferrer.api.InstallReferrerClient
import com.android.installreferrer.api.InstallReferrerStateListener
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.TimeZone
import java.util.Locale
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

class DeepLinkClient(
    context: Context,
    private val options: DeepLinkOptions,
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .callTimeout(options.requestTimeoutSeconds, TimeUnit.SECONDS).build()
) {
    private val appContext = context.applicationContext
    private val installationId: String
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile var onLink: ((DeepLink) -> Unit)? = null
    private var hasReadInstallReferrer = false
    private var cachedInstallReferrer: InstallReferrerData? = null

    init {
        val base = Uri.parse(options.apiBaseUrl)
        require((base.scheme == "https" || base.scheme == "http") && !options.publishableKey.isBlank()) {
            "Invalid Lemon DeepLink configuration"
        }
        val prefs = appContext.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
        val existing = prefs.getString(INSTALLATION_ID, null)
        installationId = existing?.takeIf { runCatching { UUID.fromString(it) }.isSuccess }
            ?: UUID.randomUUID().toString().also { prefs.edit().putString(INSTALLATION_ID, it).apply() }
    }

    /** Fire-and-forget startup; network and matching never block Application startup. */
    fun start() {
        scope.launch {
            runCatching {
                registerInstallation()
                retryDeferredMatch()
            }
        }
    }

    suspend fun handleIncomingUri(uri: Uri): DeepLink? = withContext(Dispatchers.IO) {
        val scheme = uri.scheme?.lowercase(Locale.ROOT).orEmpty()
        val link = if (scheme == "http" || scheme == "https") {
            resolve(uri.toString())
        } else if (options.customSchemes.any { it.equals(scheme, ignoreCase = true) }) {
            val params = uri.queryParameterNames.associateWith { key -> uri.getQueryParameters(key) }
            DeepLink(
                id = "scheme:$scheme",
                url = uri.toString(),
                pathname = uri.path.orEmpty(),
                params = params,
                metadata = JSONObject(),
                campaign = null,
                matchType = "direct",
                linkId = null,
                clickId = null
            )
        } else {
            throw DeepLinkException.InvalidConfiguration
        }
        link?.also(::deliver)
    }

    suspend fun resolve(url: String): DeepLink? = withContext(Dispatchers.IO) {
        requireHttpUrl(url)
        DeepLink.fromJson(post("/resolve", JSONObject().put("url", url)))
    }

    suspend fun registerInstallation() = withContext(Dispatchers.IO) {
        val payload = JSONObject()
            .put("installationId", installationId)
            .put("platform", "android")
            .put("sdkVersion", options.sdkVersion)
            .put("firstLaunch", true)
            .put("locale", Locale.getDefault().toLanguageTag())
            .put("timezone", java.util.TimeZone.getDefault().id)
        options.appVersion?.let { payload.put("appVersion", it) }
        post("/installations", payload)
    }

    suspend fun matchDeferredLink(): DeferredMatchOutcome = withContext(Dispatchers.IO) {
        val referrer = readInstallReferrer()
        val metrics = appContext.resources.displayMetrics
        val context = JSONObject()
            .put("locale", Locale.getDefault().toLanguageTag())
            .put("timezone", TimeZone.getDefault().id)
            .put("osVersion", Build.VERSION.RELEASE)
            // The browser user-agent is a click-side signal; don't send a fake
            // "android" value from the native app as though it were comparable.
            .put("deviceModel", listOf(Build.MANUFACTURER, Build.MODEL)
                .filter { it.isNotBlank() }.joinToString(" ").take(128))
            .put("screen", JSONObject()
                .put("width", metrics.widthPixels)
                .put("height", metrics.heightPixels)
                .put("scale", metrics.density.toDouble()))
        val payload = JSONObject().put("installationId", installationId).put("platform", "android")
            .put("context", context)
        referrer?.token?.let { payload.put("referrerToken", it) }
        referrer?.clickTimeMs?.takeIf { it > 0 }?.let { payload.put("referrerClickTimeMs", it) }
        referrer?.installBeginTimeMs?.takeIf { it > 0 }?.let { payload.put("installBeginTimeMs", it) }
        val data = post("/deferred-match", payload)
        when (data.optString("status")) {
            "matched" -> DeferredMatchOutcome.Matched(DeepLink.fromJson(data.getJSONObject("link")))
            "not_first_launch" -> DeferredMatchOutcome.NotFirstLaunch
            "processing" -> DeferredMatchOutcome.Processing(data.optLong("retryAfterMs", 1000))
            else -> DeferredMatchOutcome.NoMatch(data.optString("reason", "no_candidate"))
        }
    }

    suspend fun retryDeferredMatch(maxAttempts: Int = 3): DeferredMatchOutcome {
        val attempts = maxAttempts.coerceAtLeast(1)
        repeat(attempts) { attempt ->
            val outcome = try {
                matchDeferredLink()
            } catch (error: java.io.IOException) {
                if (attempt == attempts - 1) throw error
                delay(250L * (attempt + 1))
                return@repeat
            } catch (error: IllegalStateException) {
                if (attempt == attempts - 1) throw error
                delay(250L * (attempt + 1))
                return@repeat
            }
            when (outcome) {
                is DeferredMatchOutcome.Processing -> {
                    if (attempt < attempts - 1) delay(outcome.retryAfterMs.coerceAtLeast(250))
                    else return outcome
                }
                is DeferredMatchOutcome.Matched -> { deliver(outcome.link); return outcome }
                else -> return outcome
            }
        }
        return DeferredMatchOutcome.NoMatch("no_candidate")
    }

    suspend fun track(name: String, properties: JSONObject = JSONObject()) = withContext(Dispatchers.IO) {
        require(name.isNotBlank() && name.length <= 100)
        require(properties.length() <= 50 && properties.toString().toByteArray().size <= 8192)
        val payload = JSONObject().put("eventId", UUID.randomUUID().toString())
            .put("name", name).put("occurredAt", SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }.format(Date()))
            .put("platform", "android").put("sdkVersion", options.sdkVersion)
            .put("installationId", installationId).put("properties", properties)
        post("/events", payload)
    }

    private suspend fun readInstallReferrer(): InstallReferrerData? {
        if (hasReadInstallReferrer) return cachedInstallReferrer
        val result = suspendCancellableCoroutine<InstallReferrerData?> { continuation ->
            val client = InstallReferrerClient.newBuilder(appContext).build()
            try {
                client.startConnection(object : InstallReferrerStateListener {
                    override fun onInstallReferrerSetupFinished(code: Int) {
                        try {
                            val referrer = if (code == InstallReferrerClient.InstallReferrerResponse.OK) {
                                val details = client.installReferrer
                                InstallReferrerData(
                                    token = Uri.parse("https://referrer.invalid/?${details.installReferrer}").getQueryParameter("click_id"),
                                    clickTimeMs = (details.referrerClickTimestampServerSeconds.takeIf { it > 0 } ?: details.referrerClickTimestampSeconds) * 1000L,
                                    installBeginTimeMs = (details.installBeginTimestampServerSeconds.takeIf { it > 0 } ?: details.installBeginTimestampSeconds) * 1000L
                                )
                            } else if (code == InstallReferrerClient.InstallReferrerResponse.SERVICE_UNAVAILABLE) {
                                throw IllegalStateException("Google Play Install Referrer is temporarily unavailable")
                            } else if (code == InstallReferrerClient.InstallReferrerResponse.DEVELOPER_ERROR) {
                                throw IllegalStateException("Google Play Install Referrer client configuration error")
                            } else null
                            if (continuation.isActive) continuation.resume(referrer)
                        } catch (error: Exception) {
                            if (continuation.isActive) continuation.resumeWithException(error)
                        } finally { client.endConnection() }
                    }
                    override fun onInstallReferrerServiceDisconnected() {
                        if (continuation.isActive) continuation.resumeWithException(
                            IllegalStateException("Google Play Install Referrer service disconnected")
                        )
                        client.endConnection()
                    }
                })
            } catch (error: Exception) {
                client.endConnection()
                if (continuation.isActive) continuation.resumeWithException(error)
            }
            continuation.invokeOnCancellation { runCatching { client.endConnection() } }
        }
        cachedInstallReferrer = result
        hasReadInstallReferrer = true
        return result
    }

    private data class InstallReferrerData(val token: String?, val clickTimeMs: Long, val installBeginTimeMs: Long)

    private fun post(path: String, payload: JSONObject): JSONObject {
        val url = "${options.apiBaseUrl.trimEnd('/')}/v1/sdk/${path.trimStart('/')}"
        val request = Request.Builder().url(url).header("x-deeplink-key", options.publishableKey)
            .header("Content-Type", "application/json")
            .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE)).build()
        httpClient.newCall(request).execute().use { response ->
            val json = runCatching { JSONObject(response.body?.string().orEmpty()) }
                .getOrElse { throw DeepLinkException.InvalidResponse }
            if (!response.isSuccessful) {
                val message = json.optJSONObject("error")?.optString("message").orEmpty()
                throw DeepLinkException.Http(response.code, message.ifBlank { "Request failed" })
            }
            return json.optJSONObject("data") ?: throw DeepLinkException.InvalidResponse
        }
    }

    private fun requireHttpUrl(value: String) {
        val uri = Uri.parse(value)
        if ((uri.scheme != "http" && uri.scheme != "https") || uri.host.isNullOrBlank()) {
            throw DeepLinkException.InvalidConfiguration
        }
    }

    private fun deliver(link: DeepLink) {
        Handler(Looper.getMainLooper()).post { onLink?.invoke(link) }
    }

    companion object {
        private const val PREFERENCES = "lemon_deeplink"
        private const val INSTALLATION_ID = "installation_id"
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
    }
}
