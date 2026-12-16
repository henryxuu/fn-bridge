package com.yingqiao.bridge.ui.login

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.yingqiao.bridge.data.repository.AuthException
import com.yingqiao.bridge.data.repository.AuthRepository
import com.yingqiao.bridge.data.repository.AuthRepositoryImpl
import com.yingqiao.bridge.R
import com.yingqiao.bridge.platform.AppGraph
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

class LoginViewModel(
    private val authRepository: AuthRepository,
    private val configStore: com.yingqiao.bridge.data.local.ConfigStore,
    private val preview: Boolean = false,
) : ViewModel() {
    private val _state = MutableStateFlow(LoginUiState())
    val state: StateFlow<LoginUiState> = _state.asStateFlow()

    init {
        if (!preview) restoreHistory()
    }

    private fun restoreHistory() {
        val lastBase = configStore.getLastBaseUrl()
        val history = authRepository.history()
        val first = history.firstOrNull()
        _state.value = _state.value.copy(
            server = lastBase.ifBlank { first?.domain.orEmpty() },
            username = first?.account.orEmpty(),
            password = "",
            accessCode = "",
            useHttps = first?.useHttps ?: true,
            history = history,
        )
    }

    fun dispatch(event: LoginEvent) {
        if (event != LoginEvent.Submit) _state.value = _state.value.copy(confirmHttp = false)
        if (preview && (event == LoginEvent.Submit || event == LoginEvent.ClearHistory ||
                event is LoginEvent.DeleteHistory || event is LoginEvent.SelectHistory)) return
        when (event) {
            is LoginEvent.ServerChanged -> _state.value = _state.value.copy(
                server = event.value, password = "", accessCode = "", showPassword = false, error = "",
            )
            LoginEvent.ClearSecrets -> _state.value = _state.value.copy(
                password = "", accessCode = "", showPassword = false, error = "", showHistory = false,
            )
            is LoginEvent.UsernameChanged -> _state.value = _state.value.copy(username = event.value, error = "")
            is LoginEvent.PasswordChanged -> _state.value = _state.value.copy(password = event.value, error = "")
            is LoginEvent.AccessCodeChanged -> _state.value = _state.value.copy(accessCode = event.value, error = "")
            is LoginEvent.HttpsChanged -> _state.value = _state.value.copy(useHttps = event.value)
            LoginEvent.TogglePasswordVisible ->
                _state.value = _state.value.copy(showPassword = !_state.value.showPassword)
            LoginEvent.ToggleHistory ->
                _state.value = _state.value.copy(showHistory = !_state.value.showHistory)
            is LoginEvent.SelectHistory -> {
                val item = _state.value.history.getOrNull(event.index) ?: return
                _state.value = _state.value.copy(
                    server = item.domain,
                    username = item.account,
                    password = "",
                    accessCode = "",
                    useHttps = if (AuthRepositoryImpl.isFnId(item.domain)) true else item.useHttps,
                    showHistory = false,
                    error = "",
                )
            }
            is LoginEvent.DeleteHistory -> {
                val item = _state.value.history.getOrNull(event.index) ?: return
                authRepository.deleteHistory(item.domain, item.account)
                _state.value = _state.value.copy(history = authRepository.history())
            }
            LoginEvent.ClearHistory -> {
                authRepository.clearHistory()
                _state.value = _state.value.copy(history = emptyList(), showHistory = false)
            }
            LoginEvent.Submit -> submit()
        }
    }

    private fun submit() {
        val current = _state.value
        if (current.loading) return
        // Never transmit the public demo pair, even with a remembered server or access code.
        if (current.hasDemoPair) {
            _state.value = current.copy(error = "请点「本机演示」，或清空服务器地址和访问码后再试。")
            return
        }
        if (current.server.isBlank()) {
            _state.value = current.copy(error = AppGraph.appContext.getString(R.string.vm_login_need_server))
            return
        }
        if (current.username.isBlank()) {
            _state.value = current.copy(error = AppGraph.appContext.getString(R.string.vm_login_need_username))
            return
        }
        if (current.password.isBlank()) {
            _state.value = current.copy(error = AppGraph.appContext.getString(R.string.vm_login_need_password))
            return
        }
        val server = current.server.trim()
        val clear = server.startsWith("http://", true) ||
            (!AuthRepositoryImpl.isFnId(server) && !server.startsWith("https://", true) && !current.useHttps)
        if (clear && !current.confirmHttp) {
            _state.value = current.copy(confirmHttp = true, error = "HTTP 将明文传输账号和密码。仅在可信局域网继续。")
            return
        }
        _state.value = current.copy(confirmHttp = false, loading = true, error = "", showHistory = false)
        viewModelScope.launch {
            try {
                authRepository.login(
                    server = current.server,
                    username = current.username,
                    password = current.password,
                    accessCode = current.accessCode,
                    useHttps = current.useHttps,
                    trustAll = false,
                )
                // The app root observes the account flow and swaps screens.
                _state.value = _state.value.copy(loading = false, password = "", accessCode = "", showPassword = false)
            } catch (error: AuthException) {
                _state.value = _state.value.copy(
                    loading = false,
                    error = error.message ?: AppGraph.appContext.getString(R.string.vm_login_failed),
                )
            } catch (error: Throwable) {
                _state.value = _state.value.copy(
                    loading = false,
                    error = error.message ?: AppGraph.appContext.getString(R.string.vm_login_unreachable),
                )
            }
        }
    }

    companion object {
        fun factory(preview: Boolean): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                return LoginViewModel(
                    authRepository = AppGraph.authRepository,
                    configStore = AppGraph.configStore,
                    preview = preview,
                ) as T
            }
        }
    }
}
