# Lemon DeepLink Android SDK

Native Kotlin SDK for Android API 23+.

## Configure

```kotlin
val deepLink = DeepLinkClient(
    context = applicationContext,
    options = DeepLinkOptions(
        apiBaseUrl = "https://api.example.com",
        publishableKey = BuildConfig.LEMON_DEEPLINK_KEY,
        appVersion = BuildConfig.VERSION_NAME,
        customSchemes = setOf("myapp")
    )
)
deepLink.onLink = { link ->
    // Route inside your app; navigation remains host-owned.
}
deepLink.start() // Non-blocking startup.
```

Register the same scheme in your Android manifest intent filter. `handleIncomingUri` resolves HTTP(S) App Links through Lemon DeepLink and parses only schemes explicitly listed in `customSchemes`.

Handle App Links and custom schemes from an Activity:

```kotlin
lifecycleScope.launch {
    deepLink.handleIncomingUri(intent.data ?: return@launch)
}
```

Track events with `deepLink.track("checkout_completed", JSONObject())`.

The SDK reads Google Play Install Referrer and extracts the opaque `click_id` inserted by Lemon DeepLink's redirect service. It also sends Google's referrer-click and install-begin timestamps so the API can validate ordering and click-time consistency before deterministic attribution. If the referrer is unavailable or invalid, the SDK sends locale, timezone, OS version, device family and screen metrics for weighted probabilistic fallback. It stores a random installation UUID in app-private SharedPreferences. It does not access advertising IDs, location, contacts or hardware identifiers.

Networking, registration, deferred matching and event ingestion live in this native SDK. The host application owns navigation. React Native and Flutter adapters should bridge this SDK rather than duplicate it.
