package app.unidrive

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.fragment.app.FragmentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import app.unidrive.ui.UniDriveRoot

class MainActivity : FragmentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        val splash = installSplashScreen()   // must run before super.onCreate
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val model = (application as UniDriveApp).model
        model.activity = java.lang.ref.WeakReference(this)
        // Lets the "UniDrive is working" notification show while a transfer runs in the background.
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
        model.start()
        // Hold the splash until the app knows which screen to show (a moment: it only reads the saved sign-in).
        splash.setKeepOnScreenCondition { model.stage == app.unidrive.Stage.Loading }
        if (savedInstanceState == null) takeShared(intent)
        setContent { UniDriveRoot(model) }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        takeShared(intent)
    }

    /** Files sent to UniDrive from another app's Share menu. */
    @Suppress("DEPRECATION")
    private fun takeShared(i: Intent) {
        val uris: List<Uri> = when (i.action) {
            Intent.ACTION_SEND -> listOfNotNull(
                if (Build.VERSION.SDK_INT >= 33) i.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
                else i.getParcelableExtra<Uri>(Intent.EXTRA_STREAM))
            Intent.ACTION_SEND_MULTIPLE ->
                (if (Build.VERSION.SDK_INT >= 33) i.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java)
                else i.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM)) ?: emptyList()
            else -> return
        }
        if (uris.isNotEmpty()) (application as UniDriveApp).model.shared = uris
        i.action = null   // handled: a rotation must not offer the same files again
    }
}
