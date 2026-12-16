package com.yingqiao.bridge.ui.login

import com.yingqiao.bridge.domain.model.LoginHistoryItem

data class LoginUiState(
    val server: String = "",
    val username: String = "",
    val password: String = "",
    val accessCode: String = "",
    val useHttps: Boolean = true,
    val confirmHttp: Boolean = false,
    val showPassword: Boolean = false,
    val loading: Boolean = false,
    val error: String = "",
    val history: List<LoginHistoryItem> = emptyList(),
    val showHistory: Boolean = false,
)

sealed interface LoginEvent {
    data class ServerChanged(val value: String) : LoginEvent
    data class UsernameChanged(val value: String) : LoginEvent
    data class PasswordChanged(val value: String) : LoginEvent
    data class AccessCodeChanged(val value: String) : LoginEvent
    data class HttpsChanged(val value: Boolean) : LoginEvent
    data object TogglePasswordVisible : LoginEvent
    data object ToggleHistory : LoginEvent
    data class SelectHistory(val index: Int) : LoginEvent
    data class DeleteHistory(val index: Int) : LoginEvent
    data object ClearHistory : LoginEvent
    data object ClearSecrets : LoginEvent
    data object Submit : LoginEvent
}

// This public shortcut can only select the packaged clip. It never authenticates a NAS user.
internal val LoginUiState.hasDemoPair: Boolean
    get() = username.trim() == "demo" && password == "demo"

internal val LoginUiState.isLocalDemo: Boolean
    get() = hasDemoPair && (server.isBlank() || server.trim() == "demo") && accessCode.isBlank()
