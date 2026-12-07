package app.unchain.core.model

import kotlinx.serialization.Serializable

enum class ThemeId {
    SYSTEM,
    LIGHT,
    SAKURA,
    LATTE,
    SOLARIZED_LIGHT,
    DARK,
    AMOLED,
    NOSTR_PURPLE,
    SYNTHWAVE,
    SUNSET,
    OCEAN,
    FOREST,
    ROSE_PINE,
    CATPPUCCIN,
    TOKYO_NIGHT,
    DRACULA,
    NORD,
    GRUVBOX,
    GRAPHITE,
    TERMINAL_GREEN,
    AMBER,
}

enum class ProxyType { NONE, HTTP, SOCKS5 }

enum class EngineChannel { STABLE, NIGHTLY }

@Serializable
data class ProxySettings(val type: ProxyType = ProxyType.NONE, val host: String = "127.0.0.1", val port: Int = 9050) {
    val enabled: Boolean get() = type != ProxyType.NONE && host.isNotBlank() && port in 1..65535

    /** The form yt-dlp expects. `socks5h` keeps DNS resolution on the proxy side. */
    val url: String? get() = when {
        !enabled -> null
        type == ProxyType.SOCKS5 -> "socks5h://${bracketed()}:$port"
        else -> "http://${bracketed()}:$port"
    }

    private fun bracketed() = if (':' in host && !host.startsWith('[')) "[$host]" else host
}

@Serializable
data class AppSettings(
    val theme: ThemeId = ThemeId.SYSTEM,
    val textScale: Float = 1f,
    val defaultMode: PipelineMode = PipelineMode.DOWNLOAD_ONLY,
    val defaultPreset: QualityPreset = QualityPreset.NOSTR_COMPATIBLE,
    val compatibleMaxHeight: Int = 1080,
    /** 0 means no limit. */
    val compatibleMaxSizeMb: Int = 0,
    val defaultContainer: Container = Container.AUTO,
    val defaultAudioFormat: AudioFormat = AudioFormat.M4A,
    val embedMetadata: Boolean = true,
    val saveThumbnail: Boolean = true,
    val concurrentTransfers: Int = 2,
    val autoRetry: Boolean = true,
    val maxAttempts: Int = 4,
    /** KiB per second; 0 means unlimited. */
    val bandwidthLimitKbps: Int = 0,
    val wifiOnly: Boolean = false,
    val chargingOnly: Boolean = false,
    val proxy: ProxySettings = ProxySettings(),
    val connectTimeoutSeconds: Int = 20,
    val readTimeoutSeconds: Int = 60,
    val uploadPolicy: UploadPolicy = UploadPolicy.PRIMARY_ONLY,
    /** Tree URI chosen with the system picker; null saves through MediaStore. */
    val saveTreeUri: String? = null,
    val engineChannel: EngineChannel = EngineChannel.STABLE,
    val keepHistory: Boolean = true,
    val publicUploadAcknowledged: Boolean = false,
    /** BCP 47 tag of the interface language; empty follows the system. */
    val language: String = "",
)
