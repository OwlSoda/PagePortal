package com.owlsoda.pageportal

import android.content.Intent
import android.os.Bundle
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
import com.owlsoda.pageportal.data.preferences.PreferencesRepository
import com.owlsoda.pageportal.features.auth.OAuthManager
import com.owlsoda.pageportal.features.player.AudiobookPlayerViewModel
import com.owlsoda.pageportal.navigation.PagePortalNavHost
import com.owlsoda.pageportal.ui.adaptive.LocalFoldableState
import com.owlsoda.pageportal.ui.adaptive.rememberFoldableLayoutState
import com.owlsoda.pageportal.ui.theme.PagePortalTheme
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    @Inject
    lateinit var preferencesRepository: PreferencesRepository

    @Inject
    lateinit var oauthManager: OAuthManager

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        intent?.data?.let { uri ->
            if (uri.scheme == "pageportal" && uri.host == "oauth2redirect") {
                oauthManager.handleRedirect(uri)
            }
        }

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
        intent.data?.let { uri ->
            if (uri.scheme == "pageportal" && uri.host == "oauth2redirect") {
                oauthManager.handleRedirect(uri)
            }
        }
    }
}
