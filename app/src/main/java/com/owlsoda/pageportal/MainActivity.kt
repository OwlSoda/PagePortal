package com.owlsoda.pageportal

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.lifecycleScope
import com.owlsoda.pageportal.data.preferences.PreferencesRepository
import com.owlsoda.pageportal.data.repository.StorytellerUploadCoordinator
import com.owlsoda.pageportal.features.auth.OAuthManager
import com.owlsoda.pageportal.features.player.AudiobookPlayerViewModel
import com.owlsoda.pageportal.navigation.PagePortalNavHost
import com.owlsoda.pageportal.ui.adaptive.LocalFoldableState
import com.owlsoda.pageportal.ui.adaptive.rememberFoldableLayoutState
import com.owlsoda.pageportal.ui.theme.PagePortalTheme
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch
import javax.inject.Inject

@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    @Inject
    lateinit var preferencesRepository: PreferencesRepository

    @Inject
    lateinit var oauthManager: OAuthManager

    @Inject
    lateinit var uploadCoordinator: StorytellerUploadCoordinator

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        handleIncomingIntent(intent)

        setContent {
            val themeMode by preferencesRepository.themeMode.collectAsState(initial = "SYSTEM")
            val foldableState = rememberFoldableLayoutState(activity = this)

            CompositionLocalProvider(LocalFoldableState provides foldableState) {
                PagePortalTheme(mode = themeMode) {
                    Surface(
                        modifier = Modifier.fillMaxSize(),
                        color = MaterialTheme.colorScheme.background
                    ) {
                        val audiobookViewModel: AudiobookPlayerViewModel = hiltViewModel()
                        PagePortalNavHost(audiobookPlayerViewModel = audiobookViewModel)
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIncomingIntent(intent)
    }

    private fun handleIncomingIntent(intent: Intent?) {
        if (intent == null) return

        // 1. OAuth Custom Tab redirect
        intent.data?.let { uri ->
            if (uri.scheme == "pageportal" && uri.host == "oauth2redirect") {
                oauthManager.handleRedirect(uri)
                return
            }
        }

        // 2. Android Share Sheet book upload to Storyteller (Tus v1.0.0)
        if (intent.action == Intent.ACTION_SEND) {
            val sharedUri: Uri? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
            } else {
                @Suppress("DEPRECATION")
                intent.getParcelableExtra(Intent.EXTRA_STREAM)
            }
            if (sharedUri != null) {
                lifecycleScope.launch {
                    val result = uploadCoordinator.enqueueUriUpload(sharedUri)
                    result.onSuccess { filename ->
                        Toast.makeText(
                            this@MainActivity,
                            "Uploading '$filename' to Storyteller...",
                            Toast.LENGTH_LONG
                        ).show()
                    }.onFailure { err ->
                        Toast.makeText(
                            this@MainActivity,
                            "Upload failed: ${err.message}",
                            Toast.LENGTH_LONG
                        ).show()
                    }
                }
            }
        }
    }
}
