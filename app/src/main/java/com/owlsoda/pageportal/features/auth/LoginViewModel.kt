package com.owlsoda.pageportal.features.auth

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.owlsoda.pageportal.core.repository.AuthRepository
import com.owlsoda.pageportal.services.ServiceType
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

data class LoginUiState(
    val serverUrl: String = "",
    val useHttps: Boolean = true,
    val username: String = "",
    val password: String = "",
    val isLoading: Boolean = false,
    val error: String? = null,
    val isLoggedIn: Boolean = false
)

@HiltViewModel
class LoginViewModel @Inject constructor(
    private val authRepository: AuthRepository,
    private val oauthManager: OAuthManager,
    savedStateHandle: SavedStateHandle
) : ViewModel() {

    private val isAddingAccount: Boolean = savedStateHandle.get<Boolean>("addAccount") ?: false
    private val _uiState = MutableStateFlow(LoginUiState())
    val uiState: StateFlow<LoginUiState> = _uiState.asStateFlow()

    init {
        if (!isAddingAccount) {
            viewModelScope.launch {
                if (authRepository.hasConnectedServers()) {
                    _uiState.value = _uiState.value.copy(isLoggedIn = true)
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

        _uiState.value = _uiState.value.copy(
            serverUrl = cleanUrl,
            useHttps = useHttps,
            error = null
        )
    }

    fun toggleScheme() {
        _uiState.value = _uiState.value.copy(useHttps = !_uiState.value.useHttps)
    }

    fun updateUsername(username: String) {
        _uiState.value = _uiState.value.copy(username = username, error = null)
    }

    fun updatePassword(password: String) {
        _uiState.value = _uiState.value.copy(password = password, error = null)
    }

    fun updateError(message: String) {
        _uiState.value = _uiState.value.copy(error = message, isLoading = false)
    }

    fun login() {
        viewModelScope.launch {
            try {
                val state = _uiState.value

                if (state.serverUrl.isBlank()) {
                    _uiState.value = state.copy(error = "Please enter a Storyteller server URL")
                    return@launch
                }
                if (state.username.isBlank()) {
                    _uiState.value = state.copy(error = "Please enter a username or email")
                    return@launch
                }
                if (state.password.isBlank()) {
                    _uiState.value = state.copy(error = "Please enter a password")
                    return@launch
                }

                val scheme = if (state.useHttps) "https" else "http"
                val normalizedUrl = "$scheme://${state.serverUrl.trim().trimEnd('/')}"

                _uiState.value = state.copy(isLoading = true, error = null)

                val result = authRepository.login(
                    serviceType = ServiceType.STORYTELLER,
                    serverUrl = normalizedUrl,
                    username = state.username,
                    password = state.password
                )

                result.fold(
                    onSuccess = {
                        _uiState.value = _uiState.value.copy(
                            isLoading = false,
                            isLoggedIn = true
                        )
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

                        _uiState.value = _uiState.value.copy(
                            isLoading = false,
                            error = errorMessage
                        )
                    }
                )
            } catch (e: Exception) {
                _uiState.value = _uiState.value.copy(
                    isLoading = false,
                    error = "Unexpected error: ${e.message ?: e.javaClass.simpleName}"
                )
            }
        }
    }
}
