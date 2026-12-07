package co.lemonsquared.deeplink

data class DeepLinkOptions(
    val apiBaseUrl: String,
    val publishableKey: String,
    val sdkVersion: String = "0.1.0",
    val appVersion: String? = null,
    val requestTimeoutSeconds: Long = 8,
    val customSchemes: Set<String> = emptySet()
)
