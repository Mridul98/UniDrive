package app.unidrive.engine

import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketTimeoutException
import java.net.URLDecoder
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * Google sign-in for a Desktop-type OAuth client, as the desktop engine does it: the system
 * browser opens Google's page, Google sends the browser back to a tiny web server on this
 * device (127.0.0.1), and the code it brings is exchanged for a refresh token (PKCE protected).
 * The browser is opened by [openBrowser], so this class has no Android dependency.
 */
class OAuthLoopback(
    private val clientId: String,
    private val clientSecret: String,
    private val openBrowser: (String) -> Unit,
    private val http: OkHttpClient = OkHttpClient(),
    private val authUrl: String = "https://accounts.google.com/o/oauth2/v2/auth",
    private val tokenUrl: String = GoogleCredentials.TOKEN_URL,
    private val timeoutMs: Int = 5 * 60 * 1000,
    private val random: SecureRandom = SecureRandom(),
) {
    private fun token(bytes: Int): String =
        Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(bytes).also { random.nextBytes(it) })

    /** Blocks until the person finishes in the browser, [cancel] is set, or the time runs out. */
    fun signIn(cancel: AtomicBoolean = AtomicBoolean(false)): GoogleCredentials {
        val verifier = token(48)
        val challenge = Base64.getUrlEncoder().withoutPadding().encodeToString(Codes.sha256(verifier.toByteArray()))
        val state = token(16)
        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { server ->
            server.soTimeout = 500
            val redirect = "http://127.0.0.1:${server.localPort}"
            openBrowser(
                authUrl.toHttpUrl().newBuilder()
                    .addQueryParameter("client_id", clientId).addQueryParameter("redirect_uri", redirect)
                    .addQueryParameter("response_type", "code").addQueryParameter("scope", GoogleCredentials.SCOPE)
                    .addQueryParameter("code_challenge", challenge).addQueryParameter("code_challenge_method", "S256")
                    .addQueryParameter("state", state).addQueryParameter("access_type", "offline")
                    .addQueryParameter("prompt", "consent").build().toString(),
            )
            val code = waitForCode(server, state, cancel)
            return exchange(code, verifier, redirect)
        }
    }

    private fun waitForCode(server: ServerSocket, state: String, cancel: AtomicBoolean): String {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (true) {
            if (cancel.get()) throw CancelledException("Sign-in was cancelled.")
            if (System.currentTimeMillis() > deadline) throw UniDriveException("Google sign-in timed out. Please try again.")
            val socket = try {
                server.accept()
            } catch (e: SocketTimeoutException) {
                continue
            }
            socket.use { s ->
                s.soTimeout = 5000
                val line = try {
                    s.getInputStream().bufferedReader().readLine().orEmpty()
                } catch (e: IOException) {
                    ""
                }
                // "GET /?code=...&state=... HTTP/1.1": ignore anything else (favicon, scanners).
                val target = line.split(' ').getOrNull(1) ?: ""
                val query = target.substringAfter('?', "")
                val params = query.split('&').filter { it.isNotEmpty() }.associate {
                    URLDecoder.decode(it.substringBefore('='), "UTF-8") to URLDecoder.decode(it.substringAfter('=', ""), "UTF-8")
                }
                val hasResult = "code" in params || "error" in params
                val page = if (hasResult) "UniDrive: sign-in complete. You can close this tab and return to UniDrive." else "UniDrive"
                s.getOutputStream().write(
                    ("HTTP/1.1 200 OK\r\nContent-Type: text/plain; charset=utf-8\r\nConnection: close\r\n\r\n$page").toByteArray(),
                )
                if (!hasResult) return@use
                if (params["state"] != state) throw UniDriveException("Google sign-in could not be verified. Please try again.")
                if ("error" in params) throw UniDriveException("Google sign-in was cancelled or denied. Please try again.")
                return params.getValue("code")
            }
        }
    }

    private fun exchange(code: String, verifier: String, redirect: String): GoogleCredentials {
        val body = FormBody.Builder().add("client_id", clientId).add("client_secret", clientSecret)
            .add("code", code).add("code_verifier", verifier).add("redirect_uri", redirect)
            .add("grant_type", "authorization_code").build()
        val resp = try {
            http.newCall(Request.Builder().url(tokenUrl).post(body).build()).execute()
        } catch (e: IOException) {
            throw DriveException(0, "Couldn't reach Google to finish signing in.", e)
        }
        resp.use {
            val text = it.body?.string().orEmpty()
            if (!it.isSuccessful) throw UniDriveException("Google refused the sign-in (${it.code}). Check the client ID and secret.")
            val refresh = Json.parseToJsonElement(text).jsonObject["refresh_token"]?.jsonPrimitive?.contentOrNull
                ?: throw UniDriveException("Google did not give UniDrive long-term access. Sign in again and approve all permissions.")
            return GoogleCredentials(refresh, clientId, clientSecret)
        }
    }
}
