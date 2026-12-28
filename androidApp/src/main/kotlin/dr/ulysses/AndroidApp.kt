package dr.ulysses

import android.app.Application
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import dr.ulysses.entities.FileChanges
import dr.ulysses.inject.initKoin
import dr.ulysses.network.ApprovalNotifications
import dr.ulysses.network.KeepAliveService
import dr.ulysses.network.NetworkManager
import org.koin.android.ext.koin.androidContext
import org.koin.android.ext.koin.androidLogger

class AndroidApp : Application() {
    override fun onCreate() {
        super.onCreate()
        initKoin {
            androidContext(this@AndroidApp)
            androidLogger()
        }
        // The connections live as long as the app, not its screen
        NetworkManager.start()
        KeepAliveService.watch(this)
        ApprovalNotifications.watch(this)
    }
}

class AppActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        FileChanges.attach(this)
        setContent {
            App()
        }
    }

    // Also after the notification permission is given: the notification from before that was dropped
    override fun onResume() {
        super.onResume()
        KeepAliveService.start(this)
    }

    override fun onStart() {
        super.onStart()
        ApprovalNotifications.isAppOpen.value = true
    }

    override fun onStop() {
        super.onStop()
        ApprovalNotifications.isAppOpen.value = false
    }
}
