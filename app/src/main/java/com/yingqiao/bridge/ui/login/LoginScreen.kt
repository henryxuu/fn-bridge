package com.yingqiao.bridge.ui.login

import android.app.Activity
import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.pico.spatial.ui.design.Button
import com.pico.spatial.ui.design.ButtonDefaults
import com.pico.spatial.ui.design.IconButton
import com.pico.spatial.ui.design.IconButtonDefaults
import com.pico.spatial.ui.design.LocalContentColor
import com.pico.spatial.ui.design.Switch
import com.yingqiao.bridge.ui.theme.bridgeSwitchColors
import com.pico.spatial.ui.design.Text
import com.pico.spatial.ui.design.TextField
import com.pico.spatial.ui.design.TextFieldDefaults
import com.pico.spatial.ui.foundation.hover.spatialHoverEffect
import com.yingqiao.bridge.R
import com.yingqiao.bridge.ui.common.BrandMark
import com.yingqiao.bridge.data.repository.AuthRepositoryImpl
import com.yingqiao.bridge.platform.FnIdLoginActivity
import com.yingqiao.bridge.data.remote.NasSignIn
import com.yingqiao.bridge.ui.common.Glyph
import com.yingqiao.bridge.ui.common.Glyphs
import com.yingqiao.bridge.ui.theme.BrowseColors

@Composable
fun LoginRoute(preview: Boolean = false, onDemo: (() -> Unit)? = null) {
    val viewModel: LoginViewModel = viewModel(
        key = if (preview) "emptyLoginPreview" else null,
        factory = LoginViewModel.factory(preview),
    )
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current

    val extractedFnId = AuthRepositoryImpl.extractFnId(state.server)

    fun launchSecureLogin() {
        val address = extractedFnId ?: AuthRepositoryImpl.normalizeServer(state.server, state.useHttps)
        if (preview || state.loading || NasSignIn.from(address) == null) return
        viewModel.dispatch(LoginEvent.ClearSecrets)
        val intent = FnIdLoginActivity.intent(context, address)
        if (context !is Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
    }

    fun enterDemo() {
        if (preview || viewModel.state.value.loading || onDemo == null) return
        viewModel.dispatch(LoginEvent.ClearSecrets)
        onDemo()
    }

    LoginScreen(
        state = state,
        onDemo = if (onDemo != null && !preview) ::enterDemo else null,
        isFnIdServer = extractedFnId != null,
        onWebFnConnect = ::launchSecureLogin,
        onEvent = { event ->
            when {
                event == LoginEvent.Submit && viewModel.state.value.isLocalDemo -> enterDemo()
                event == LoginEvent.Submit && viewModel.state.value.hasDemoPair -> viewModel.dispatch(event)
                event == LoginEvent.Submit && extractedFnId != null -> launchSecureLogin()
                else -> viewModel.dispatch(event)
            }
        },
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun LoginScreen(
    state: LoginUiState,
    isFnIdServer: Boolean = false,
    onWebFnConnect: () -> Unit = {},
    onDemo: (() -> Unit)? = null,
    onEvent: (LoginEvent) -> Unit,
) {
    var advanced by remember { mutableStateOf(false) }
    var about by remember { mutableStateOf(false) }
    val address = state.server.trim()
    val explicit = address.startsWith("http://", true) || address.startsWith("https://", true)
    val secure = isFnIdServer || if (explicit) address.startsWith("https://", true) else state.useHttps
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(
            Modifier.widthIn(max = 530.dp).fillMaxWidth()
                .clip(RoundedCornerShape(32.dp))
                .background(BrowseColors.surface)
                .border(1.dp, if (BrowseColors.light) Color.White else BrowseColors.border, RoundedCornerShape(32.dp))
                .padding(horizontal = 32.dp, vertical = 22.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Column(Modifier.fillMaxWidth().weight(1f, fill = false).verticalScroll(rememberScrollState())) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically) {
                    BrandMark(compact = true)
                    Row {
                        if (onDemo != null && !state.loading) LoginLink("本机演示", onDemo)
                        LoginLink("关于") { about = true }
                    }
                }
                Spacer(Modifier.height(16.dp))
                Text("连接飞牛影视", fontSize = 28.sp, color = BrowseColors.textPrimary, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(22.dp))
                val serverRing = rememberFieldRing()
                TextField(
                    value = state.server,
                    onValueChange = { onEvent(LoginEvent.ServerChanged(it)) },
                    modifier = serverRing,
                    trailingContent = {
                        Text(
                            if (secure) "HTTPS" else "HTTP",
                            color = if (secure) BrowseColors.textSecondary else BrowseColors.warning,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(end = 10.dp),
                        )
                    },
                    placeholder = {
                        Text(
                            text = stringResource(R.string.login_field_server_hint),
                            color = BrowseColors.textSecondary,
                            fontSize = 16.sp,
                        )
                    },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                    cornerRadius = 14.dp,
                    colors = loginFieldColors(),
                )
                Spacer(Modifier.height(12.dp))

                if (isFnIdServer) {
                    Text("FN Connect · 双重验证", color = BrowseColors.textPrimary,
                        fontSize = 18.sp, fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(vertical = 10.dp))
                    Text("在飞牛页面输入 NAS 账号和密码，再按提示填写验证器的 6 位动态码。",
                        color = BrowseColors.textSecondary, fontSize = 16.sp, lineHeight = 24.sp)
                    Spacer(Modifier.height(14.dp))
                } else {
                    val userRing = rememberFieldRing()
                    TextField(
                        value = state.username,
                        onValueChange = { onEvent(LoginEvent.UsernameChanged(it)) },
                        modifier = userRing,
                        placeholder = {
                            Text(
                                text = stringResource(R.string.login_field_username_hint),
                                color = BrowseColors.textSecondary,
                                fontSize = 16.sp,
                            )
                        },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                        cornerRadius = 14.dp,
                        colors = loginFieldColors(),
                    )
                    Spacer(Modifier.height(12.dp))

                    val passwordRing = rememberFieldRing()
                    TextField(
                        value = state.password,
                        onValueChange = { onEvent(LoginEvent.PasswordChanged(it)) },
                        modifier = passwordRing,
                        placeholder = {
                            Text(
                                text = stringResource(R.string.login_field_password_hint),
                                color = BrowseColors.textSecondary,
                                fontSize = 16.sp,
                            )
                        },
                        singleLine = true,
                        visualTransformation = if (state.showPassword) {
                            VisualTransformation.None
                        } else {
                            PasswordVisualTransformation()
                        },
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Password,
                            imeAction = ImeAction.Done,
                        ),
                        keyboardActions = androidx.compose.foundation.text.KeyboardActions(onDone = { onEvent(LoginEvent.Submit) }),
                        trailingContent = {
                            IconButton(
                                onClick = { onEvent(LoginEvent.TogglePasswordVisible) },
                                size = IconButtonDefaults.Small,
                                colors = IconButtonDefaults.iconButtonColors(
                                    Color.Transparent,
                                    BrowseColors.textSecondary,
                                ),
                            ) {
                                Glyph(
                                    symbol = if (state.showPassword) Glyphs.Eye else Glyphs.EyeOff,
                                    contentDescription = "显示或隐藏密码",
                                    size = 20.dp,
                                )
                            }
                        },
                        cornerRadius = 14.dp,
                        colors = loginFieldColors(),
                    )
                    Spacer(Modifier.height(12.dp))
                    if (secure && address.isNotEmpty() && NasSignIn.from(AuthRepositoryImpl.normalizeServer(address, state.useHttps)) != null) {
                        LoginLink("使用 NAS 双重验证登录", onWebFnConnect)
                    }
                }

                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    if (!isFnIdServer) LoginLink(if (advanced) "收起高级选项" else "高级选项") { advanced = !advanced }
                    if (state.history.isNotEmpty()) LoginLink(if (state.showHistory) "收起记录" else "最近使用") {
                        onEvent(LoginEvent.ToggleHistory)
                    }
                }
                if (advanced && !isFnIdServer) {
                    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically) {
                        Text(if (explicit) "协议由地址指定" else "使用 HTTPS", color = BrowseColors.textSecondary, fontSize = 15.sp)
                        if (!explicit) Switch(
                            checked = state.useHttps,
                            onCheckedChange = { onEvent(LoginEvent.HttpsChanged(it)) },
                            colors = bridgeSwitchColors(),
                        )
                    }
                    TextField(value = state.accessCode, onValueChange = { onEvent(LoginEvent.AccessCodeChanged(it)) },
                        modifier = rememberFieldRing(), singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        placeholder = { Text("设备访问码（仅开启时填写）", fontSize = 15.sp, color = BrowseColors.textSecondary) },
                        cornerRadius = 14.dp, colors = loginFieldColors())
                    Text("请勿在此填写验证器动态码。", fontSize = 13.sp,
                        color = BrowseColors.textSecondary, modifier = Modifier.padding(vertical = 8.dp))
                }
                if (state.showHistory) {
                    state.history.forEachIndexed { index, entry ->
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f).clip(RoundedCornerShape(12.dp)).spatialHoverEffect()
                                .clickable { onEvent(LoginEvent.SelectHistory(index)) }.padding(10.dp)) {
                                Text(entry.domain, fontSize = 16.sp, color = BrowseColors.textPrimary, maxLines = 1)
                                Text(entry.account, fontSize = 14.sp, color = BrowseColors.textSecondary, maxLines = 1)
                            }
                            LoginLink("忘记") { onEvent(LoginEvent.DeleteHistory(index)) }
                        }
                    }
                }
            }
            if (state.error.isNotBlank()) {
                Text(state.error.take(110), color = if (state.confirmHttp) BrowseColors.warning else BrowseColors.danger,
                    fontSize = 15.sp, lineHeight = 21.sp, modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp))
            }
            Spacer(Modifier.height(8.dp))
            Button(
                onClick = { onEvent(LoginEvent.Submit) }, enabled = !state.loading,
                modifier = Modifier.fillMaxWidth().height(54.dp), shape = RoundedCornerShape(27.dp),
                size = ButtonDefaults.Regular,
                colors = ButtonDefaults.buttonColors(containerColor = BrowseColors.brandBlue, contentColor = BrowseColors.onAccent),
            ) {
                Text(when {
                    state.loading -> "正在连接…"
                    state.isLocalDemo -> "进入本机演示"
                    state.confirmHttp -> "确认使用 HTTP 登录"
                    isFnIdServer -> "继续到飞牛安全登录"
                    else -> "登录"
                }, fontSize = 17.sp, color = BrowseColors.onAccent, fontWeight = FontWeight.SemiBold)
            }
        }
        if (about) com.yingqiao.bridge.ui.about.AboutOverlay { about = false }
    }
}

@Composable
private fun LoginLink(label: String, onClick: () -> Unit) {
    Text(label, color = BrowseColors.textSecondary, fontSize = 15.sp,
        modifier = Modifier.clip(RoundedCornerShape(14.dp)).spatialHoverEffect()
            .clickable(onClick = onClick).padding(horizontal = 10.dp, vertical = 13.dp))
}

/** Dark glass inputs: translucent fill, lighter when focused, no heavy border. */
@Composable
private fun loginFieldColors() = TextFieldDefaults.textFieldColors(
    backgroundColor = BrowseColors.surfaceControl,
    focusedColor = BrowseColors.surfaceHover,
    textColor = BrowseColors.textPrimary,
    placeholderColor = BrowseColors.textSecondary,
    errorColor = BrowseColors.danger,
)

/**
 * Focus affordance for a login input.
 *
 * On dark glass the fill change alone (`surfaceSubtle` → `surfaceHover`) is a ~6%
 * luminance shift, which is invisible at pointing distance. The 2dp brand ring matches
 * the selected-episode treatment in the detail screen, so focus reads the same way
 * everywhere in the app.
 */
@Composable
private fun rememberFieldRing(): Modifier {
    var focused by remember { mutableStateOf(false) }
    return Modifier
        .fillMaxWidth()
        // hasFocus aggregates the inner editable node the SpatialUI field owns.
        .onFocusChanged { focused = it.hasFocus }
        .border(
            width = 2.dp,
            color = if (focused) BrowseColors.brandBlue else Color.Transparent,
            shape = RoundedCornerShape(14.dp),
        )
}
