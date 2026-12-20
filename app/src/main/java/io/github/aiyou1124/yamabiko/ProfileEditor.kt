package io.github.aiyou1124.yamabiko

import android.app.Application
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import java.io.ByteArrayOutputStream
import java.io.InputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val MAX_SIZE = 256 * 1024

private const val EXAMPLE = """# 修改密码、服务器地址和端口
password = ""
exits = ["home=server.example:15300"]

# 每台设备使用独立的隧道地址
tun-addr = "10.9.0.2/24"

# 与服务端的选项保持一致
[fec]
enabled = true

[obfs]
enabled = true

[route]
split = "client"
"""

// Keep drafts through rotations without putting credentials in a saved state Bundle.
class ProfileEditor(private val app: Application) : AndroidViewModel(app) {
    var profile by mutableStateOf("")
        private set
    var draft by mutableStateOf<String?>(null)
        private set
    var problem by mutableStateOf<String?>(null)
    var busy by mutableStateOf(false)
        private set

    init {
        transfer("无法读取本机配置，请重新导入。") {
            profile = withContext(Dispatchers.IO) { ProfileStore.load(app).orEmpty() }
        }
    }

    fun edit(text: String? = profile.ifBlank { EXAMPLE }) {
        problem = null
        draft = text
    }

    fun importFile(uri: Uri) {
        transfer("无法读取文件。请选择不超过 256 KiB 的 UTF-8 文本。") {
            val text = withContext(Dispatchers.IO) {
                require(uri.scheme == "content")
                val input = requireNotNull(app.contentResolver.openInputStream(uri))
                input.use { readProfile(it) }
            }
            edit(text)
        }
    }

    fun save(clear: Boolean = false) {
        val text = if (clear) "" else (draft ?: return).removePrefix("\uFEFF")
        if (!clear) {
            problem = checkProfile(text)
            if (problem != null) return
        }
        transfer("保存失败，请检查设备存储空间后重试。") {
            withContext(Dispatchers.IO) { ProfileStore.save(app, text) }
            profile = text
            VpnSession.clearError()
            edit(null)
        }
    }

    private fun transfer(failure: String, action: suspend () -> Unit) {
        if (busy) return
        busy = true
        problem = null
        viewModelScope.launch {
            try {
                action()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // A parser / content provider error may contain the plaintext configuration.
                problem = failure
            } finally {
                busy = false
            }
        }
    }
}

internal fun readProfile(input: InputStream): String {
    val buffer = ByteArray(8192)
    val bytes = ByteArrayOutputStream()
    while (true) {
        val count = input.read(buffer)
        if (count < 0) break
        require(count > 0 && bytes.size() + count <= MAX_SIZE)
        bytes.write(buffer, 0, count)
    }
    return bytes.toByteArray().decodeToString(throwOnInvalidSequence = true)
        .removePrefix("\uFEFF").also { require(it.isNotBlank() && '\u0000' !in it) }
}

// Catch common mistakes without duplicating the upstream TOML parser.
internal fun checkProfile(text: String): String? {
    if (text.encodeToByteArray().size > MAX_SIZE) return "配置文件不能超过 256 KiB。"
    if ('\u0000' in text) return "配置中包含无效字符。"
    val root = text.lineSequence().map { it.trim() }.takeWhile { !it.startsWith('[') }
        .filter { !it.startsWith('#') && '=' in it }
        .associate { it.substringBefore('=').trim() to it.substringAfter('=').trim() }
    fun present(key: String): Boolean {
        val value = root[key]?.substringBefore('#')?.trim().orEmpty()
        return value.isNotEmpty() && value != "\"\"" && value != "[]" &&
            !(value.startsWith('[') && value.endsWith(']') && value.drop(1).dropLast(1).isBlank())
    }
    return when {
        present("socks-listen") -> "VPN 模式不支持 socks-listen，请移除此项。"
        !present("tun-addr") -> "请在首个分节前填写 tun-addr，例如 10.9.0.2/24。"
        !present("nodes") && !present("exits") && !present("server") ->
            "请填写 exits、nodes 或 server。"
        !present("nodes") && root["exits"]?.substringBefore('#')?.contains("=server.example:") == true ->
            "请将示例地址 server.example 改为实际的服务器地址。"
        !present("nodes") && !present("password") -> "请填写与服务端一致的 password。"
        else -> null
    }
}
