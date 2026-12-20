package io.github.aiyou1124.yamabiko

import android.Manifest
import android.content.pm.PackageManager
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.Image
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.LocalSaveableStateRegistry
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Dp
import java.util.Locale

class MainActivity : ComponentActivity() {
    private val editor by viewModels<ProfileEditor>()
    private val files = registerForActivityResult(ActivityResultContracts.OpenDocument()) {
        if (it != null) editor.importFile(it)
    }
    private val notifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }
    private val consent = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (it.resultCode == RESULT_OK) connect(authorized = true)
        else editor.problem = "未获得 VPN 授权，请在连接时允许系统请求。"
    }

    private fun connect(authorized: Boolean = false) {
        if (editor.profile.isBlank()) {
            editor.problem = "请等待配置加载后重新连接。"
            return
        }
        editor.problem = null
        try {
            val request = VpnService.prepare(this)
            if (request != null) {
                if (authorized) editor.problem = "系统未授予 VPN 权限，请检查其他 VPN 的常开设置。"
                else consent.launch(request)
                return
            }
            VpnSession.connect(this, editor.profile)
        } catch (_: RuntimeException) {
            editor.problem = "无法启动 VPN，请检查系统 VPN 设置。"
            return
        }
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED &&
            !getPreferences(MODE_PRIVATE).getBoolean("askedNotifications", false)
        ) {
            // Optional. The foreground service also works with notifications disabled.
            getPreferences(MODE_PRIVATE).edit().putBoolean("askedNotifications", true).apply()
            notifications.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        window.decorView.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        setContent {
            val state by VpnSession.state.collectAsState()
            val draft = editor.draft
            val dark = isSystemInDarkTheme()
            val colors = if (dark) {
                darkColorScheme(
                    primary = Color(0xFF83DB9A), onPrimary = Color(0xFF003918),
                    surface = Color(0xFF101511), onSurface = Color(0xFFE0E8DF),
                    onSurfaceVariant = Color(0xFFBFCAC0), outlineVariant = Color(0xFF404A42)
                )
            } else {
                lightColorScheme(
                    primary = Color(0xFF126A36), onPrimary = Color.White,
                    surface = Color(0xFFFAFCF8), onSurface = Color(0xFF162019),
                    onSurfaceVariant = Color(0xFF47554A), outlineVariant = Color(0xFFCED9CE)
                )
            }
            MaterialTheme(colorScheme = colors) {
                Surface(Modifier.fillMaxSize()) {
                    BoxWithConstraints(Modifier.safeDrawingPadding(), contentAlignment = Alignment.TopCenter) {
                        val height = maxHeight
                        if (draft == null) {
                            Dashboard(height, state, editor, { connect() }, { VpnSession.disconnect(this@MainActivity) }) {
                                try {
                                    files.launch(arrayOf("*/*"))
                                } catch (_: RuntimeException) {
                                    editor.problem = "无法打开文件选择器，请手动填写配置。"
                                }
                            }
                        } else {
                            DisposableEffect(Unit) {
                                window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
                                onDispose { window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE) }
                            }
                            CompositionLocalProvider(LocalSaveableStateRegistry provides null) {
                                ConfigScreen(editor, draft)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Dashboard(
    height: Dp,
    state: VpnState,
    editor: ProfileEditor,
    connect: () -> Unit,
    disconnect: () -> Unit,
    importFile: () -> Unit
) {
    val ready = editor.profile.isNotBlank()
    val active = state.phase != Phase.IDLE && state.phase != Phase.ERROR
    val status = when (state.phase) {
        Phase.IDLE -> "未连接"
        Phase.CONNECTING -> "正在连接"
        Phase.CONNECTED -> "已连接"
        Phase.STOPPING -> "正在断开"
        Phase.ERROR -> "连接失败"
    }
    val scheme = MaterialTheme.colorScheme
    val type = MaterialTheme.typography
    val enabled = !editor.busy && !active
    val short = height < 480.dp
    Column(
        Modifier.widthIn(max = 560.dp).fillMaxWidth().verticalScroll(rememberScrollState())
            .heightIn(min = height).padding(horizontal = 24.dp, vertical = if (short) 8.dp else 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Image(painterResource(R.drawable.ic_launcher), null, Modifier.size(40.dp))
            Spacer(Modifier.width(10.dp))
            Text("Yamabiko", style = type.headlineSmall, fontWeight = FontWeight.Bold)
        }
        if (editor.busy) LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 12.dp))
        if (!short) {
            Spacer(Modifier.height(48.dp))
            ConnectionTrack(state.phase)
            Spacer(Modifier.height(20.dp))
        }
        Text(
            status,
            Modifier.semantics { heading(); liveRegion = LiveRegionMode.Polite },
            style = type.headlineMedium,
            fontWeight = FontWeight.SemiBold,
            color = when (state.phase) {
                Phase.CONNECTED -> scheme.primary
                Phase.ERROR -> scheme.error
                else -> scheme.onSurface
            }
        )
        Spacer(Modifier.height(8.dp))
        val problem = editor.problem ?: state.detail.takeIf { state.phase == Phase.ERROR && it.isNotEmpty() }
        if (problem != null) {
            Problem(problem)
        } else if (state.phase == Phase.CONNECTED) {
            Row(Modifier.fillMaxWidth().padding(top = 8.dp)) {
                Traffic("已接收", state.received, Modifier.weight(1f))
                Traffic("已发送", state.sent, Modifier.weight(1f))
            }
        } else {
            Text(
                when {
                    state.phase == Phase.CONNECTING -> "正在与服务器建立隧道"
                    state.phase == Phase.STOPPING -> "正在关闭隧道"
                    ready -> "已保存本机配置"
                    editor.busy -> "正在读取配置"
                    else -> "添加 Tsubasa 服务器配置后即可连接"
                },
                textAlign = TextAlign.Center, color = scheme.onSurfaceVariant, style = type.bodyLarge
            )
        }

        Spacer(Modifier.height(if (short) 12.dp else 32.dp))
        val action = Modifier.fillMaxWidth().heightIn(min = 52.dp)
        val button = when {
            active -> disconnect
            ready -> connect
            else -> importFile
        }
        Button(
            onClick = button, modifier = action,
            enabled = if (active) state.phase != Phase.STOPPING else enabled
        ) {
            Text(
                when (state.phase) {
                    Phase.CONNECTING -> "取消连接"
                    Phase.CONNECTED, Phase.STOPPING -> "断开连接"
                    else -> if (ready) "连接 VPN" else "导入配置文件"
                },
                style = type.titleMedium
            )
        }
        if (!active) {
            Spacer(Modifier.height(8.dp))
            OutlinedButton(onClick = { editor.edit() }, modifier = action, enabled = enabled) {
                Text(if (ready) "查看和编辑配置" else "按示例填写", style = type.titleMedium)
            }
            if (ready) TextButton(onClick = importFile, enabled = enabled) { Text("导入其他配置") }
        }
        Spacer(Modifier.height(28.dp))
        HorizontalDivider()
        Spacer(Modifier.height(20.dp))
        Text(
            when {
                active -> "VPN 运行期间如需修改配置，请先断开连接。"
                ready -> "配置仅保存在本机。首次连接时，请允许 Android 建立 VPN 连接。"
                else -> "请选择可信的 yamabiko.toml 文件。手动填写时，请向服务器管理员确认地址、端口、密码和隧道地址。"
            },
            Modifier.fillMaxWidth(), style = type.bodyMedium, color = scheme.onSurfaceVariant
        )
        Spacer(Modifier.weight(1f))
        Text(
            "Yamabiko 核心  ${BuildConfig.CORE_VERSION}",
            Modifier.padding(top = 28.dp), style = type.bodySmall, color = scheme.onSurfaceVariant
        )
    }
}

@Composable
private fun Traffic(label: String, bytes: Long, modifier: Modifier) {
    var value = bytes.toDouble()
    val units = listOf("B", "KiB", "MiB", "GiB", "TiB")
    var i = 0
    while (value >= 1024 && i < units.lastIndex) {
        value /= 1024
        i++
    }
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Text(label, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(
            String.format(Locale.ROOT, if (i == 0) "%.0f %s" else "%.1f %s", value, units[i]),
            style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center
        )
    }
}

@Composable
private fun Problem(text: String) {
    Text(
        text, Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error,
        textAlign = TextAlign.Center
    )
}

@Composable
private fun ConfigScreen(editor: ProfileEditor, draft: String) {
    var confirmDelete by remember { mutableStateOf(false) }
    var confirmDiscard by remember { mutableStateOf(false) }
    val cancel = {
        if (draft == editor.profile) editor.edit(null) else confirmDiscard = true
    }
    BackHandler { if (!editor.busy) cancel() }
    if (confirmDelete || confirmDiscard) {
        val dismiss = { confirmDelete = false; confirmDiscard = false }
        AlertDialog(
            onDismissRequest = dismiss,
            title = { Text(if (confirmDelete) "删除本机配置？" else "放弃未保存的更改？") },
            text = { Text(if (confirmDelete) "删除后需要重新导入或填写配置。" else "原有配置将保持不变。") },
            confirmButton = {
                TextButton(onClick = {
                    if (confirmDelete) editor.save(clear = true) else editor.edit(null)
                    dismiss()
                }) { Text(if (confirmDelete) "删除" else "放弃", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = dismiss) { Text("继续编辑") } }
        )
    }

    BoxWithConstraints(Modifier.widthIn(max = 760.dp).fillMaxSize()) {
        val compact = maxHeight < 360.dp
        Column(Modifier.fillMaxSize().padding(horizontal = 12.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = cancel, enabled = !editor.busy) { Text("取消") }
                Text(
                    "隧道配置", Modifier.weight(1f).semantics { heading() },
                    style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center
                )
                TextButton(onClick = { editor.save() }, enabled = !editor.busy) { Text("保存") }
            }
            editor.problem?.let { Problem(it) }
            OutlinedTextField(
                value = draft,
                onValueChange = { editor.edit(it) },
                modifier = Modifier.fillMaxWidth().weight(1f).padding(bottom = 8.dp),
                label = { Text("yamabiko.toml") },
                textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                isError = editor.problem != null,
                readOnly = editor.busy,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false)
            )
            if (!compact) {
                Text(
                    "请保留 tun-addr，移除 socks-listen。配置包含密码，请勿与他人分享。",
                    Modifier.padding(horizontal = 4.dp, vertical = 8.dp),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (editor.profile.isNotBlank()) {
                    TextButton(onClick = { confirmDelete = true }, enabled = !editor.busy) {
                        Text("删除本机配置", color = MaterialTheme.colorScheme.error)
                    }
                }
            }
        }
    }
}
