package co.lemonsquared.deeplink

import org.json.JSONArray
import org.json.JSONObject

data class DeepLink(
    val id: String,
    val url: String,
    val pathname: String,
    val params: Map<String, List<String>>,
    val metadata: JSONObject,
    val campaign: JSONObject?,
    val matchType: String,
    val linkId: String?,
    val clickId: String?
) {
    companion object {
        internal fun fromJson(json: JSONObject): DeepLink {
            val raw = json.optJSONObject("params") ?: JSONObject()
            val params = buildMap {
                raw.keys().forEach { key ->
                    when (val value = raw.get(key)) {
                        is JSONArray -> put(key, (0 until value.length()).map { value.optString(it) })
                        JSONObject.NULL -> put(key, emptyList())
                        else -> put(key, listOf(value.toString()))
                    }
                }
            }
            return DeepLink(json.getString("id"), json.getString("url"), json.getString("pathname"),
                params, json.optJSONObject("metadata") ?: JSONObject(), json.optJSONObject("campaign"),
                json.getString("matchType"), json.optString("linkId").takeIf { it.isNotEmpty() },
                json.optString("clickId").takeIf { it.isNotEmpty() })
        }
    }
}

sealed interface DeferredMatchOutcome {
    data class Matched(val link: DeepLink) : DeferredMatchOutcome
    data class NoMatch(val reason: String) : DeferredMatchOutcome
    data object NotFirstLaunch : DeferredMatchOutcome
    data class Processing(val retryAfterMs: Long) : DeferredMatchOutcome
}

sealed class DeepLinkException(message: String) : Exception(message) {
    data object InvalidConfiguration : DeepLinkException("Invalid Lemon DeepLink configuration")
    data object InvalidResponse : DeepLinkException("Invalid Lemon DeepLink API response")
    data class Http(val status: Int, val detail: String) : DeepLinkException("DeepLink API error ($status): $detail")
}
