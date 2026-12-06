package app.unidrive.engine

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/**
 * A Google sign-in in the "authorized user" JSON layout the desktop engine stores in the pool
 * manifest. Only what is needed to refresh is kept. The token endpoint is always Google's: a
 * `token_uri` in stored data is ignored, so it can never redirect a refresh token elsewhere.
 */
data class GoogleCredentials(val refreshToken: String, val clientId: String, val clientSecret: String) {
    fun toJson(): String = buildJsonObject {
        put("refresh_token", refreshToken)
        put("client_id", clientId)
        put("client_secret", clientSecret)
        put("token_uri", TOKEN_URL)
        put("scopes", buildJsonArray { add(JsonPrimitive(SCOPE)) })
        put("universe_domain", "googleapis.com")
    }.toString()

    companion object {
        const val SCOPE = "https://www.googleapis.com/auth/drive.file"
        const val TOKEN_URL = "https://oauth2.googleapis.com/token"

        fun fromJson(blob: String): GoogleCredentials {
            try {
                val o = Json.parseToJsonElement(blob).jsonObject
                fun field(k: String) = o[k]?.jsonPrimitive?.takeIf { it.isString }?.content?.takeIf { it.isNotEmpty() }
                    ?: throw InvalidInputException("A stored Google sign-in is incomplete.")
                return GoogleCredentials(field("refresh_token"), field("client_id"), field("client_secret"))
            } catch (e: InvalidInputException) {
                throw e
            } catch (e: Exception) {
                throw InvalidInputException("A stored Google sign-in could not be read.")
            }
        }
    }
}
