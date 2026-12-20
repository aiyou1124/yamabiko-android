package io.github.aiyou1124.yamabiko

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.InetAddresses
import android.net.IpPrefix
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import android.system.OsConstants
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import mobile.Mobile

enum class Phase { IDLE, CONNECTING, CONNECTED, STOPPING, ERROR }

data class VpnState(
    val phase: Phase = Phase.IDLE,
    val detail: String = "",
    val received: Long = 0,
    val sent: Long = 0,
)

internal class VpnRequest(private var config: String?) {
    val stopped = CompletableDeferred<Unit>()
    fun takeConfig(): String = checkNotNull(config).also { config = null }
}

private const val CONNECT = "io.github.aiyou1124.yamabiko.CONNECT"
private const val DISCONNECT = "io.github.aiyou1124.yamabiko.DISCONNECT"
private const val CHANNEL_ID = "vpn"
private const val NOTIFICATION_ID = 1

/**
 * UI and service live in the same process. Neither system intents nor
 * notifications carry the TOML. A new request waits for the old core to stop.
 */
object VpnSession {
    private val mutableState = MutableStateFlow(VpnState())
    val state: StateFlow<VpnState> = mutableState.asStateFlow()
    @Volatile internal var current: VpnRequest? = null
        private set

    @Synchronized
    internal fun reserve(config: String): VpnRequest? {
        if (current != null) return null
        val request = VpnRequest(config)
        current = request
        mutableState.value = VpnState(Phase.CONNECTING)
        return request
    }

    fun connect(context: Context, config: String) {
        val request = reserve(config) ?: return
        try {
            checkNotNull(context.startForegroundService(
                Intent(context, YamabikoVpnService::class.java).setAction(CONNECT),
            ))
        } catch (_: Exception) {
            finish(request, "无法启动 VPN 服务，请回到前台重试。")
        }
    }

    @Suppress("UNUSED_PARAMETER")
    fun disconnect(context: Context) {
        current?.let { stop(it) }
    }

    @Synchronized
    fun clearError() {
        if (current == null && mutableState.value.phase == Phase.ERROR) mutableState.value = VpnState()
    }

    @Synchronized
    internal fun stop(request: VpnRequest) {
        if (request !== current) return
        mutableState.value = mutableState.value.copy(phase = Phase.STOPPING)
        request.stopped.complete(Unit)
    }

    @Synchronized
    internal fun connected(request: VpnRequest, received: Long, sent: Long) {
        if (current === request && !request.stopped.isCompleted) {
            mutableState.value = VpnState(Phase.CONNECTED, received = received, sent = sent)
        }
    }

    @Synchronized
    internal fun finish(request: VpnRequest, error: String?) {
        if (current !== request) return
        current = null
        mutableState.value = if (error == null || request.stopped.isCompleted) {
            VpnState()
        } else {
            VpnState(Phase.ERROR, error)
        }
    }
}

class YamabikoVpnService : VpnService() {
    @Volatile private var active: VpnRequest? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == DISCONNECT) active?.let { VpnSession.stop(it) }
        if (active != null) return START_NOT_STICKY

        val request = VpnSession.current
        if (request == null || intent?.action != CONNECT) {
            stopSelfResult(startId)
            return START_NOT_STICKY
        }
        active = request
        CoroutineScope(Dispatchers.Main.immediate).launch {
            val error = try {
                foreground("正在连接")
                withContext(Dispatchers.IO) { runTunnel(request) }
            } catch (_: LinkageError) {
                "无法加载 Yamabiko 核心，请检查安装包与设备架构。"
            } catch (_: Exception) {
                "无法启动 VPN 服务，请检查系统权限。"
            }
            active = null
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            VpnSession.finish(request, error)
        }
        return START_NOT_STICKY
    }

    override fun onRevoke() {
        active?.let { VpnSession.stop(it) } ?: stopSelf()
    }

    override fun onDestroy() {
        // The worker still owns the descriptor and the core until cleanup completes.
        active?.let { VpnSession.stop(it) }
        super.onDestroy()
    }

    private suspend fun runTunnel(request: VpnRequest): String? {
        if (request.stopped.isCompleted) return null
        val flow = TunnelPackets()
        try {
            val json = try {
                startCore(request, flow)
            } catch (e: Exception) {
                // Parser errors may quote the exact secret or a complete node URI.
                return safeStartError(e.message.orEmpty())
            }
            if (request.stopped.isCompleted) return null
            val tunnel = try {
                establishTunnel(TunnelSettings.parse(json))
            } catch (_: Exception) {
                return "无法建立 VPN 接口，请检查隧道地址、DNS 和 MTU。"
            } ?: return "系统未授予 VPN 权限，请重新连接。"

            tunnel.use {
                if (request.stopped.isCompleted) return null
                foreground("已连接")
                try {
                    flow.forward(tunnel, request)
                } catch (_: Exception) {
                    return "VPN 隧道已中断，请检查网络后重新连接。"
                }
            }
            return null
        } finally {
            Mobile.stopTunnel()
        }
    }

    private suspend fun startCore(request: VpnRequest, flow: TunnelPackets): String = coroutineScope {
        val dir = noBackupFilesDir.resolve("tunnel").apply { mkdirs() }
        // startTunnel waits synchronously for the server's handshake. Cancel it
        // from another thread so Stop also works during that wait.
        val cancelStart = launch(Dispatchers.IO) {
            request.stopped.await()
            while (!Mobile.tunnelRunning()) delay(50)
            Mobile.stopTunnel()
        }
        try {
            Mobile.startTunnel(request.takeConfig(), dir.absolutePath, flow)
        } finally {
            cancelStart.cancelAndJoin()
        }
    }

    private fun establishTunnel(settings: TunnelSettings): ParcelFileDescriptor? {
        val builder = Builder()
            .setSession("Yamabiko")
            .setConfigureIntent(openApp())
            .setBlocking(false)
            .setMtu(settings.mtu)
            .addAddress(settings.address, settings.prefix)
            // All upstream sockets, including direct connections opened later,
            // belong to this UID. Keep them outside our own TUN.
            .addDisallowedApplication(packageName)
        if (Build.VERSION.SDK_INT >= 29) builder.setMetered(false)
        for (dns in settings.dns) builder.addDnsServer(dns)
        val routes = ipv4Routes(settings.outside, Build.VERSION.SDK_INT >= 33)
        for (route in routes.include) builder.addRoute(route.address, route.prefix)
        if (Build.VERSION.SDK_INT >= 33) {
            for (route in routes.exclude) {
                builder.excludeRoute(IpPrefix(InetAddresses.parseNumericAddress(route.address), route.prefix))
            }
        }
        if (settings.address6 != null) {
            builder.addAddress(settings.address6, settings.prefix6)
            builder.addRoute("::", 0)
        } else {
            builder.allowFamily(OsConstants.AF_INET6)
        }
        return builder.establish()
    }

    private fun openApp() = PendingIntent.getActivity(
        this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE,
    )

    private fun foreground(status: String) {
        val manager = getSystemService(NotificationManager::class.java)
        checkNotNull(manager).createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "VPN 连接", NotificationManager.IMPORTANCE_LOW),
        )
        val disconnect = PendingIntent.getService(
            this, 1, Intent(this, YamabikoVpnService::class.java).setAction(DISCONNECT),
            PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_vpn)
            .setContentTitle("Yamabiko")
            .setContentText(status)
            .setContentIntent(openApp())
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null, "断开", disconnect).build())
            .build()
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }
}

internal fun safeStartError(raw: String): String = when {
    "did not come up" in raw || "timeout" in raw -> "连接超时，请核对服务器、密码和网络。"
    "socks-listen" in raw -> "VPN 模式不支持 socks-listen，请从配置中移除。"
    "[apps]" in raw -> "此模式不支持桌面端的 [apps] 规则，请移除后重试。"
    "gateway.enabled" in raw -> "手机端不支持网关模式，请关闭 gateway.enabled。"
    "transport =" in raw -> "请将 transport 设为 udp 或 tcp。"
    "tun-addr" in raw -> "请检查 tun-addr 隧道地址和 IPv6 设置。"
    "no such host" in raw -> "无法解析服务器地址，请检查主机名和网络。"
    "password" in raw -> "请检查配置中的连接密码。"
    else -> "核心启动失败，请检查 TOML 配置、服务器及网络。"
}
