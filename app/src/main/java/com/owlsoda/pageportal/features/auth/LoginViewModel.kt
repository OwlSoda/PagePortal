package com.owlsoda.pageportal.features.auth

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.owlsoda.pageportal.core.repository.AuthRepository
import com.owlsoda.pageportal.data.repository.StorytellerV3Repository
import com.owlsoda.pageportal.services.ServiceType
import com.owlsoda.pageportal.services.storyteller.v3.StorytellerDeviceAuthManager
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

enum class StorytellerAuthMethod {
    BROWSER_SSO,
    PASSWORD,
    API_TOKEN
}

data class LoginUiState(
    val serverUrl: String = "",
    val useHttps: Boolean = true,
    val authMethod: StorytellerAuthMethod = StorytellerAuthMethod.BROWSER_SSO,
    val username: String = "",
    val password: String = "",
    val apiToken: String = "",
    val deviceUserCode: String? = null,
    val deviceVerificationUrl: String? = null,
    val browserLaunchUrl: String? = null,
    val isPollingDeviceAuth: Boolean = false,
    val deviceAuthStatusText: String = "Waiting for browser approval...",
    val loggedInViaBrowser: Boolean = false,
    val isLoading: Boolean = false,
    val error: String? = null,
    val isLoggedIn: Boolean = false
)

@HiltViewModel
class LoginViewModel @Inject constructor(
    private val authRepository: AuthRepository,
    private val deviceAuthManager: StorytellerDeviceAuthManager,
    private val storytellerV3Repository: StorytellerV3Repository,
    savedStateHandle: SavedStateHandle
) : ViewModel() {

    private val isAddingAccount: Boolean = savedStateHandle.get<Boolean>("addAccount") ?: false
    private val _uiState = MutableStateFlow(LoginUiState())
    val uiState: StateFlow<LoginUiState> = _uiState.asStateFlow()

    private val pollNudge = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    private var devicePollJob: Job? = null

    init {
        if (!isAddingAccount) {
            viewModelScope.launch {
                if (authRepository.hasConnectedServers()) {
                    _uiState.update { it.copy(isLoggedIn = true) }
                }
            }
        }
    }

    fun updateServerUrl(url: String) {
        var cleanUrl = url.trim()
        var useHttps = _uiState.value.useHttps

        if (cleanUrl.contains("://")) {
            useHttps = cleanUrl.startsWith("https://", ignoreCase = true)
            cleanUrl = cleanUrl.substringAfter("://")
        }

        _uiState.update {
            it.copy(serverUrl = cleanUrl, useHttps = useHttps, error = null)
        }
    }

    fun toggleScheme() {
        _uiState.update { it.copy(useHttps = !it.useHttps) }
    }

    fun selectAuthMethod(method: StorytellerAuthMethod) {
        cancelDeviceAuth()
        _uiState.update { it.copy(authMethod = method, error = null) }
    }

    fun updateUsername(username: String) {
        _uiState.update { it.copy(username = username, error = null) }
    }

    fun updatePassword(password: String) {
        _uiState.update { it.copy(password = password, error = null) }
    }

    fun updateApiToken(token: String) {
        _uiState.update { it.copy(apiToken = token, error = null) }
    }

    fun consumeBrowserLaunchUrl() {
        _uiState.update { it.copy(browserLaunchUrl = null) }
    }

    fun reopenBrowserAuth() {
        val url = _uiState.value.deviceVerificationUrl ?: return
        _uiState.update { it.copy(browserLaunchUrl = url) }
    }

    /**
     * Nudges the active device-authorization poll loop to check approval immediately
     * (called automatically when returning from Chrome Custom Tabs or via the Check Now button).
     */
    fun checkDeviceAuthNow() {
        if (!_uiState.value.isPollingDeviceAuth) return
        _uiState.update { it.copy(deviceAuthStatusText = "Checking browser approval...") }
        pollNudge.tryEmit(Unit)
    }

    fun updateError(message: String) {
        _uiState.update { it.copy(error = message, isLoading = false, isPollingDeviceAuth = false) }
    }

    fun cancelDeviceAuth() {
        devicePollJob?.cancel()
        devicePollJob = null
        _uiState.update {
            it.copy(
                deviceUserCode = null,
                deviceVerificationUrl = null,
                browserLaunchUrl = null,
                isPollingDeviceAuth = false,
                deviceAuthStatusText = "Waiting for browser approval...",
                isLoading = false
            )
        }
    }

    private fun normalizedBaseUrl(): String? {
        val state = _uiState.value
        if (state.serverUrl.isBlank()) return null
        val scheme = if (state.useHttps) "https" else "http"
        return "$scheme://${state.serverUrl.trim().trimEnd('/')}"
    }

    /**
     * Starts RFC 8628 Device Authorization Grant for Browser/OIDC/SSO sign-in.
     * Opens the verification URL in a Chrome Custom Tab while polling for approval.
     */
    fun startBrowserDeviceLogin() {
        val baseUrl = normalizedBaseUrl()
        if (baseUrl == null) {
            updateError("Please enter your Storyteller server URL")
            return
        }

        cancelDeviceAuth()
        _uiState.update { it.copy(isLoading = true, error = null) }

        devicePollJob = viewModelScope.launch {
            val startResult = deviceAuthManager.start(baseUrl)
            startResult.fold(
                onFailure = { error ->
                    val hint = if (error.message?.contains("404") == true) {
                        "Browser/SSO device login requires Storyteller v3. Use Password or API Token for v2 servers."
                    } else {
                        error.message ?: "Could not start browser login"
                    }
                    _uiState.update { it.copy(isLoading = false, error = hint) }
                },
                onSuccess = { session ->
                    val openUrl = session.verificationUriComplete ?: session.verificationUri
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            isPollingDeviceAuth = true,
                            deviceAuthStatusText = "Waiting for browser approval...",
                            deviceUserCode = session.userCode,
                            deviceVerificationUrl = openUrl,
                            browserLaunchUrl = openUrl
                        )
                    }

                    when (
                        val outcome = deviceAuthManager.pollUntilComplete(
                            serverUrl = baseUrl,
                            deviceCode = session.deviceCode,
                            initialIntervalSeconds = session.interval,
                            expiresInSeconds = session.expiresIn,
                            nudgeFlow = pollNudge
                        )
                    ) {
                        is StorytellerDeviceAuthManager.PollOutcome.Approved -> {
                            val saveResult = authRepository.loginWithToken(
                                serviceType = ServiceType.STORYTELLER,
                                serverUrl = baseUrl,
                                token = outcome.accessToken,
                                username = outcome.user.displayUsername,
                                userId = outcome.user.id.ifBlank { null }
                            )
                            saveResult.fold(
                                onSuccess = { server ->
                                    runCatching { storytellerV3Repository.refreshCapabilities(server) }
                                    _uiState.update {
                                        it.copy(
                                            isPollingDeviceAuth = false,
                                            deviceUserCode = null,
                                            loggedInViaBrowser = true,
                                            isLoggedIn = true
                                        )
                                    }
                                },
                                onFailure = { err ->
                                    updateError(err.message ?: "Failed to save Storyteller session")
                                }
                            )
                        }
                        StorytellerDeviceAuthManager.PollOutcome.Denied -> {
                            updateError("Sign-in request was denied in the browser.")
                        }
                        StorytellerDeviceAuthManager.PollOutcome.Expired -> {
                            updateError("Sign-in code expired. Please try again.")
                        }
                        is StorytellerDeviceAuthManager.PollOutcome.Failed -> {
                            updateError(outcome.message)
                        }
                    }
                }
            )
        }
    }

    /**
     * Authenticates using a Storyteller personal API Token (`GET /api/v2/user` validation).
     */
    fun loginWithApiToken() {
        val baseUrl = normalizedBaseUrl()
        val token = _uiState.value.apiToken.trim()
        if (baseUrl == null) {
            updateError("Please enter your Storyteller server URL")
            return
        }
        if (token.isBlank()) {
            updateError("Please paste your Storyteller API token")
            return
        }

        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true, error = null) }
            val validation = deviceAuthManager.validateApiToken(baseUrl, token)
            validation.fold(
                onFailure = { err ->
                    updateError(err.message ?: "API token could not be verified")
                },
                onSuccess = { user ->
                    val saveResult = authRepository.loginWithToken(
                        serviceType = ServiceType.STORYTELLER,
                        serverUrl = baseUrl,
                        token = token,
                        username = user.displayUsername,
                        userId = user.id.ifBlank { null }
                    )
                    saveResult.fold(
                        onSuccess = { server ->
                            runCatching { storytellerV3Repository.refreshCapabilities(server) }
                            _uiState.update { it.copy(isLoading = false, isLoggedIn = true) }
                        },
                        onFailure = { err ->
                            updateError(err.message ?: "Failed to save server connection")
                        }
                    )
                }
            )
        }
    }

    /**
     * Authenticates with classic Storyteller username/email + password.
     */
    fun login() {
        viewModelScope.launch {
            try {
                val state = _uiState.value
                val baseUrl = normalizedBaseUrl()

                if (baseUrl == null) {
                    updateError("Please enter a Storyteller server URL")
                    return@launch
                }
                if (state.username.isBlank()) {
                    updateError("Please enter a username or email")
                    return@launch
                }
                if (state.password.isBlank()) {
                    updateError("Please enter a password")
                    return@launch
                }

                _uiState.update { it.copy(isLoading = true, error = null) }

                val result = authRepository.login(
                    serviceType = ServiceType.STORYTELLER,
                    serverUrl = baseUrl,
                    username = state.username,
                    password = state.password
                )

                result.fold(
                    onSuccess = { server ->
                        runCatching { storytellerV3Repository.refreshCapabilities(server) }
                        _uiState.update { it.copy(isLoading = false, isLoggedIn = true) }
                    },
                    onFailure = { error ->
                        val errorMessage = when {
                            error.message?.contains("timeout", ignoreCase = true) == true ->
                                "Connection timeout. Please check your server URL and network connection."
                            error.message?.contains("refused", ignoreCase = true) == true ->
                                "Connection refused. Is your Storyteller server running?"
                            error.message?.contains("host", ignoreCase = true) == true ->
                                "Cannot reach server. Please check the URL."
                            else -> error.message ?: "Login failed. Please check your credentials."
                        }
                        updateError(errorMessage)
                    }
                )
            } catch (e: Exception) {
                updateError("Unexpected error: ${e.message ?: e.javaClass.simpleName}")
            }
        }
    }

    override fun onCleared() {
        devicePollJob?.cancel()
        super.onCleared()
    }
}
