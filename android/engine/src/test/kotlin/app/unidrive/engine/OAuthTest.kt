package app.unidrive.engine

import java.net.HttpURLConnection
import java.net.URL
import java.util.Base64
import java.util.concurrent.atomic.AtomicBoolean
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class OAuthTest {
    private fun browser(extra: String = "", stateOverride: String? = null): (String) -> Unit = { url ->
        val u = url.toHttpUrl()
        val state = stateOverride ?: u.queryParameter("state")!!
        thread {
            val target = u.queryParameter("redirect_uri")!! + "/?" + (if (extra.isEmpty()) "code=abc123&state=$state" else "$extra&state=$state")
            (URL(target).openConnection() as HttpURLConnection).apply { inputStream.readBytes() }
        }
    }

    @Test
    fun `completes the loopback sign-in with PKCE`() {
        MockWebServer().use { token ->
            token.enqueue(MockResponse().setBody("""{"access_token":"a","refresh_token":"R1","expires_in":3600}"""))
            token.start()
            var authUrl = ""
            val flow = OAuthLoopback("cid", "csecret", { authUrl = it; browser()(it) }, tokenUrl = token.url("/token").toString())
            val creds = flow.signIn()
            assertEquals(GoogleCredentials("R1", "cid", "csecret"), creds)
            val form = token.takeRequest().body.readUtf8()
            val challenge = authUrl.toHttpUrl().queryParameter("code_challenge")!!
            val verifier = Regex("code_verifier=([^&]+)").find(form)!!.groupValues[1]
            assertEquals(challenge, Base64.getUrlEncoder().withoutPadding().encodeToString(Codes.sha256(verifier.toByteArray())))
            assertTrue(form.contains("code=abc123") && form.contains("grant_type=authorization_code"))
            val q = authUrl.toHttpUrl()
            assertEquals("S256", q.queryParameter("code_challenge_method"))
            assertEquals("offline", q.queryParameter("access_type"))
            assertEquals(GoogleCredentials.SCOPE, q.queryParameter("scope"))
            assertTrue(q.queryParameter("redirect_uri")!!.startsWith("http://127.0.0.1:"))
        }
    }

    @Test
    fun `refuses a wrong state, a denial and a missing refresh token`() {
        MockWebServer().use { token ->
            token.start()
            val url = token.url("/token").toString()
            assertFailsWith<UniDriveException> { OAuthLoopback("c", "s", browser(stateOverride = "forged"), tokenUrl = url).signIn() }
            assertFailsWith<UniDriveException> { OAuthLoopback("c", "s", browser("error=access_denied"), tokenUrl = url).signIn() }
            token.enqueue(MockResponse().setBody("""{"access_token":"a","expires_in":3600}"""))
            assertFailsWith<UniDriveException> { OAuthLoopback("c", "s", browser(), tokenUrl = url).signIn() }
        }
    }

    @Test
    fun `can be cancelled and times out`() {
        val cancel = AtomicBoolean(false)
        assertFailsWith<CancelledException> {
            OAuthLoopback("c", "s", { cancel.set(true) }).signIn(cancel)
        }
        assertFailsWith<UniDriveException> { OAuthLoopback("c", "s", {}, timeoutMs = 700).signIn() }
    }
}
