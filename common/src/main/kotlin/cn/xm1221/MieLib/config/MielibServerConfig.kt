package cn.xm1221.MieLib.config

import dev.architectury.event.events.common.PlayerEvent
import me.shedaniel.autoconfig.AutoConfig
import me.shedaniel.autoconfig.ConfigData
import me.shedaniel.autoconfig.ConfigHolder
import me.shedaniel.autoconfig.annotation.Config
import me.shedaniel.autoconfig.annotation.ConfigEntry.Category
import me.shedaniel.autoconfig.annotation.ConfigEntry.Gui.Tooltip
import me.shedaniel.autoconfig.annotation.ConfigEntry.Gui.TransitiveObject
import me.shedaniel.autoconfig.serializer.PartitioningSerializer
import me.shedaniel.autoconfig.serializer.PartitioningSerializer.GlobalData
import me.shedaniel.autoconfig.serializer.Toml4jConfigSerializer
import net.minecraft.network.FriendlyByteBuf
import net.minecraft.world.InteractionResult
import cn.xm1221.MieLib.Mielib
import cn.xm1221.MieLib.networking.msg.MsgSyncConfigS2C

object MielibServerConfig {
    @JvmStatic
    lateinit var holder: ConfigHolder<GlobalConfig>

    @JvmStatic
    val config get() = syncedServerConfig ?: holder.config.server

    // only used on the client
    private var syncedServerConfig: ServerConfig? = null

    fun init() {
        holder = AutoConfig.register(
            GlobalConfig::class.java,
            PartitioningSerializer.wrap(::Toml4jConfigSerializer),
        )

        // prevent this holder from saving the server config; that happens in the client config gui
        holder.registerSaveListener { _, _ -> InteractionResult.FAIL }
    }

    fun initServer() {
        PlayerEvent.PLAYER_JOIN.register { player ->
            MsgSyncConfigS2C(holder.config.server).sendToPlayer(player)
        }
    }

    fun onSyncConfig(serverConfig: ServerConfig?) {
        syncedServerConfig = serverConfig
    }

    @Config(name = Mielib.MODID)
    class GlobalConfig(
        @Category("server")
        @TransitiveObject
        val server: ServerConfig = ServerConfig(),
    ) : GlobalData()

    @Config(name = "server")
    class ServerConfig : ConfigData {
        @Tooltip
        var dummyServerConfigOption: Int = 64
            private set

        /**
         * 启用 HexCLI（无头服务器上的 Hex 命令行，见 HEXCLI.md）。默认关闭。
         * 启动参数 `-Dmielib.hexcli=true|false` 优先于本项。服务端专用，不参与网络同步。
         */
        @Tooltip
        var enableHexCli: Boolean = false
            private set

        /**
         * HexCLI 远程客户端的 TCP 端口（只绑定回环地址）。0 = 每次启动自动挑一个空闲端口。
         * 启动参数 `-Dmielib.hexcli.port=<n>` 优先于本项。服务端专用，不参与网络同步。
         */
        @Tooltip
        var hexCliPort: Int = 0
            private set

        /**
         * 启用 HexCLI 的 HTTP JSON 端点（浏览器前端用，见 docs/hexcli-http.md）。默认关闭。
         * 还需要 HexCLI 本身已启用；启动参数 `-Dmielib.hexcli.http=true` 优先于本项。服务端专用，不参与网络同步。
         */
        @Tooltip
        var enableHexCliHttp: Boolean = false
            private set

        /**
         * HTTP 端点的端口。0 = 每次启动自动挑一个空闲端口。
         * 启动参数 `-Dmielib.hexcli.http.port=<n>` 优先于本项。服务端专用，不参与网络同步。
         */
        @Tooltip
        var hexCliHttpPort: Int = 0
            private set

        /**
         * HTTP 端点的绑定地址，默认显式 `127.0.0.1`（`::1` 在部分加载器上会让 IPv4 客户端连不上）。
         * 启动参数 `-Dmielib.hexcli.http.bind=<addr>` 优先于本项。服务端专用，不参与网络同步。
         */
        @Tooltip
        var hexCliHttpBind: String = "127.0.0.1"
            private set

        /**
         * HTTP 端点的 CORS 白名单：`*` 或逗号分隔的 origin，允许 `http://localhost:*` 这样的端口通配。
         * 默认 `http://127.0.0.1:*,http://localhost:*,https://hextools.xm1221.cn,http://hextools.xm1221.cn`。
         * 启动参数 `-Dmielib.hexcli.http.cors=<list>` 优先于本项。服务端专用，不参与网络同步。
         */
        @Tooltip
        var hexCliHttpCors: String = "http://127.0.0.1:*,http://localhost:*,https://hextools.xm1221.cn,http://hextools.xm1221.cn"
            private set

        @Tooltip
        var renderMaxTempPerPlayer: Int = 256
            private set

        @Tooltip
        var renderMaxPermanentPerPlayer: Int = 64
            private set

        @Tooltip
        var renderMaxShapeExtent: Double = 64.0
            private set

        @Tooltip
        var renderMaxAlpha: Double = 0.8
            private set

        @Tooltip
        var renderMaxDurationSeconds: Int = 300
            private set

        @Tooltip
        var renderMaxVistaSide: Int = 32
            private set

        @Tooltip
        var renderMaxVistaScenesPerPlayer: Int = 16
            private set

        @Tooltip
        var renderMaxVistaScenesTotal: Int = 256
            private set

        @Tooltip
        var renderSyncDistance: Double = 128.0
            private set

        @Tooltip
        var renderMaxPointsPerShape: Int = 512
            private set

        @Tooltip
        var renderRemoteWindowRadius: Int = 12
            private set

        fun encode(buf: FriendlyByteBuf) {
            buf.writeInt(dummyServerConfigOption)
            buf.writeInt(renderMaxTempPerPlayer)
            buf.writeInt(renderMaxPermanentPerPlayer)
            buf.writeDouble(renderMaxShapeExtent)
            buf.writeDouble(renderMaxAlpha)
            buf.writeInt(renderMaxDurationSeconds)
            buf.writeInt(renderMaxVistaSide)
            buf.writeInt(renderMaxVistaScenesPerPlayer)
            buf.writeInt(renderMaxVistaScenesTotal)
            buf.writeDouble(renderSyncDistance)
            buf.writeInt(renderMaxPointsPerShape)
            buf.writeInt(renderRemoteWindowRadius)
        }

        fun decode(buf: FriendlyByteBuf): ServerConfig {
            dummyServerConfigOption = buf.readInt()
            renderMaxTempPerPlayer = buf.readInt()
            renderMaxPermanentPerPlayer = buf.readInt()
            renderMaxShapeExtent = buf.readDouble()
            renderMaxAlpha = buf.readDouble()
            renderMaxDurationSeconds = buf.readInt()
            renderMaxVistaSide = buf.readInt()
            renderMaxVistaScenesPerPlayer = buf.readInt()
            renderMaxVistaScenesTotal = buf.readInt()
            renderSyncDistance = buf.readDouble()
            renderMaxPointsPerShape = buf.readInt()
            renderRemoteWindowRadius = buf.readInt()
            return this
        }
    }
}
