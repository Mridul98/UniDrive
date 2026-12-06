package app.unidrive.engine

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class GoogleClientFileTest {
    private val id = "123456789012-abcdefghij0123456789.apps.googleusercontent.com"
    private fun file(body: String) = body.toByteArray()

    @Test
    fun readsADesktopClientFile() {
        val c = GoogleClientFile.parse(
            file("""{"installed":{"client_id":"$id","client_secret":"GOCSPX-abcdefghijk","auth_uri":"https://accounts.google.com/o/oauth2/auth","token_uri":"https://oauth2.googleapis.com/token","project_id":"p"}}"""),
        )
        assertEquals(GoogleClient(id, "GOCSPX-abcdefghijk"), c)
    }

    @Test
    fun refusesAWebClientWithAHelpfulMessage() {
        val e = assertFailsWith<InvalidInputException> {
            GoogleClientFile.parse(file("""{"web":{"client_id":"$id","client_secret":"GOCSPX-abcdefghijk"}}"""))
        }
        assert(e.message!!.contains("Desktop app"))
    }

    @Test
    fun refusesNonGoogleEndpoints() {
        assertFailsWith<InvalidInputException> {
            GoogleClientFile.parse(file("""{"installed":{"client_id":"$id","client_secret":"GOCSPX-abcdefghijk","token_uri":"https://evil.example/token"}}"""))
        }
    }

    @Test
    fun refusesJunk() {
        for (bad in listOf("", "not json", "[]", """{"installed":{}}""", """{"installed":{"client_id":"x","client_secret":"short"}}""",
            """{"installed":{"client_id":"$id","client_secret":"GOCSPX-abcdefghijk"},"extra":1}""")) {
            assertFailsWith<InvalidInputException>(bad) { GoogleClientFile.parse(file(bad)) }
        }
        assertFailsWith<InvalidInputException> { GoogleClientFile.parse(ByteArray(20_000)) }
    }
}
