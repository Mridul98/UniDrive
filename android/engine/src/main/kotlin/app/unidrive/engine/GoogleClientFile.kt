package app.unidrive.engine

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

/** The Google sign-in client (ID and secret) from the JSON file Google Cloud lets you download. */
data class GoogleClient(val clientId: String, val clientSecret: String)

/**
 * Reads a downloaded "Desktop app" OAuth client file with the same checks as the desktop engine
 * (`validate_client_config`): size cap, `installed` only, ID shape, and Google-only endpoints, so
 * a tampered file cannot point sign-in at another server.
 */
object GoogleClientFile {
    private const val MAX_BYTES = 16 * 1024
    private const val AUTH_URI = "https://accounts.google.com/o/oauth2/auth"
    private val ID_SHAPE = Regex("^[0-9]{6,30}-[a-z0-9]{10,64}\\.apps\\.googleusercontent\\.com$")

    private val BAD = "That file isn't a Google OAuth client file. In Google Cloud, create an OAuth client ID " +
        "of type 'Desktop app' and download its JSON."

    fun parse(raw: ByteArray): GoogleClient {
        if (raw.size > MAX_BYTES) throw InvalidInputException(BAD)
        val data = try {
            Json.parseToJsonElement(raw.toString(Charsets.UTF_8)).jsonObject
        } catch (e: Exception) {
            throw InvalidInputException(BAD)
        }
        if ("web" in data) {
            throw InvalidInputException(
                "This is a 'Web application' client. UniDrive needs a 'Desktop app' OAuth client: create one in Google Auth Platform → Clients.",
            )
        }
        val c = data["installed"] as? JsonObject
        if (data.keys != setOf("installed") || c == null) throw InvalidInputException(BAD)
        val id = text(c, "client_id")
        val secret = text(c, "client_secret")
        if (id == null || !ID_SHAPE.matches(id) || secret == null || secret.length !in 10..200) {
            throw InvalidInputException(BAD)
        }
        if ((text(c, "auth_uri") ?: AUTH_URI) != AUTH_URI ||
            (text(c, "token_uri") ?: GoogleCredentials.TOKEN_URL) != GoogleCredentials.TOKEN_URL
        ) {
            throw InvalidInputException("The client file points at non-Google sign-in servers; refusing it.")
        }
        return GoogleClient(id, secret)
    }

    private fun text(o: JsonObject, key: String): String? {
        val v = o[key] as? JsonPrimitive ?: return null
        return if (v.isString) v.content else null
    }
}
