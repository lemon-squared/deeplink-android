package co.lemonsquared.deeplink

import android.content.Context
import android.net.Uri
import com.android.installreferrer.api.InstallReferrerClient
import com.android.installreferrer.api.InstallReferrerStateListener
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Normalized Install Referrer values used by deferred matching and JVM tests. */
data class InstallReferrerData(
    val token: String?,
    val clickTimeMs: Long,
    val installBeginTimeMs: Long
)

fun interface InstallReferrerProvider {
    suspend fun read(): InstallReferrerData?
}

internal fun parseClickIdFromInstallReferrer(value: String): String? {
    val query = value.removePrefix("?")
    return Uri.parse("https://referrer.invalid/?$query").getQueryParameter("click_id")
}

internal class PlayInstallReferrerProvider(
    private val context: Context
) : InstallReferrerProvider {
    override suspend fun read(): InstallReferrerData? =
        suspendCancellableCoroutine { continuation ->
            val client = InstallReferrerClient.newBuilder(context).build()
            try {
                client.startConnection(object : InstallReferrerStateListener {
                    override fun onInstallReferrerSetupFinished(code: Int) {
                        try {
                            val result = when (code) {
                                InstallReferrerClient.InstallReferrerResponse.OK -> {
                                    val details = client.installReferrer
                                    InstallReferrerData(
                                        token = parseClickIdFromInstallReferrer(details.installReferrer),
                                        clickTimeMs = (
                                            details.referrerClickTimestampServerSeconds.takeIf { it > 0 }
                                                ?: details.referrerClickTimestampSeconds
                                            ) * 1000L,
                                        installBeginTimeMs = (
                                            details.installBeginTimestampServerSeconds.takeIf { it > 0 }
                                                ?: details.installBeginTimestampSeconds
                                            ) * 1000L
                                    )
                                }
                                InstallReferrerClient.InstallReferrerResponse.SERVICE_UNAVAILABLE ->
                                    throw IllegalStateException("Google Play Install Referrer is temporarily unavailable")
                                InstallReferrerClient.InstallReferrerResponse.DEVELOPER_ERROR ->
                                    throw IllegalStateException("Google Play Install Referrer client configuration error")
                                else -> null
                            }
                            if (continuation.isActive) continuation.resume(result)
                        } catch (error: Exception) {
                            if (continuation.isActive) continuation.resumeWithException(error)
                        } finally {
                            client.endConnection()
                        }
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
}
