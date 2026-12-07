package app.unchain.core.ui

import android.text.format.DateUtils
import android.text.format.Formatter
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import app.unchain.core.common.ErrorCode
import app.unchain.core.model.PipelineMode
import app.unchain.core.model.QualityPreset
import app.unchain.core.model.TaskState
import app.unchain.core.model.ThemeId
import app.unchain.core.model.UploadPolicy

@StringRes
fun errorLabel(code: ErrorCode): Int = when (code) {
    ErrorCode.NETWORK -> R.string.error_network
    ErrorCode.TIMEOUT -> R.string.error_timeout
    ErrorCode.INVALID_URL -> R.string.error_invalid_url
    ErrorCode.UNSUPPORTED_URL -> R.string.error_unsupported_url
    ErrorCode.DRM_PROTECTED -> R.string.error_drm
    ErrorCode.ACCESS_RESTRICTED -> R.string.error_restricted
    ErrorCode.EXTRACTOR_FAILED -> R.string.error_extractor
    ErrorCode.NOT_FOUND -> R.string.error_not_found
    ErrorCode.STORAGE_FULL -> R.string.error_storage
    ErrorCode.FILE_MISSING -> R.string.error_file_missing
    ErrorCode.PROCESSING_FAILED -> R.string.error_processing
    ErrorCode.NOT_LOGGED_IN -> R.string.error_not_logged_in
    ErrorCode.SIGNATURE_REJECTED -> R.string.error_signature_rejected
    ErrorCode.SIGNATURE_TIMEOUT -> R.string.error_signature_timeout
    ErrorCode.SIGNER_UNAVAILABLE -> R.string.error_signer
    ErrorCode.NO_SERVER -> R.string.error_no_server
    ErrorCode.UNAUTHORIZED -> R.string.error_unauthorized
    ErrorCode.FORBIDDEN -> R.string.error_forbidden
    ErrorCode.PAYMENT_REQUIRED -> R.string.error_payment
    ErrorCode.TOO_LARGE -> R.string.error_too_large
    ErrorCode.MIME_UNSUPPORTED -> R.string.error_mime
    ErrorCode.QUOTA_EXCEEDED -> R.string.error_quota
    ErrorCode.RATE_LIMITED -> R.string.error_rate_limited
    ErrorCode.HASH_MISMATCH -> R.string.error_hash
    ErrorCode.SERVER_UNAVAILABLE -> R.string.error_server_unavailable
    ErrorCode.SERVER_INCOMPATIBLE -> R.string.error_server_incompatible
    ErrorCode.PUBLISH_REJECTED -> R.string.error_publish_rejected
    ErrorCode.CANCELLED -> R.string.error_cancelled
    ErrorCode.BUSY -> R.string.error_busy
    ErrorCode.UNKNOWN -> R.string.error_unknown
}

@StringRes
fun stateLabel(state: TaskState): Int = when (state) {
    TaskState.PENDING -> R.string.state_pending
    TaskState.EXTRACTING -> R.string.state_extracting
    TaskState.DOWNLOADING -> R.string.state_downloading
    TaskState.PAUSED -> R.string.state_paused
    TaskState.MERGING -> R.string.state_merging
    TaskState.TRANSCODING -> R.string.state_transcoding
    TaskState.HASHING -> R.string.state_hashing
    TaskState.AWAITING_SIGNATURE -> R.string.state_awaiting_signature
    TaskState.UPLOADING -> R.string.state_uploading
    TaskState.VERIFYING -> R.string.state_verifying
    TaskState.PUBLISHING -> R.string.state_publishing
    TaskState.COMPLETED -> R.string.state_completed
    TaskState.FAILED -> R.string.state_failed
    TaskState.CANCELLED -> R.string.state_cancelled
}

@StringRes
fun presetLabel(preset: QualityPreset): Int = when (preset) {
    QualityPreset.ORIGINAL -> R.string.preset_original
    QualityPreset.NOSTR_COMPATIBLE -> R.string.preset_nostr
    QualityPreset.MAX_COMPATIBILITY -> R.string.preset_max_compatibility
    QualityPreset.DATA_SAVER -> R.string.preset_data_saver
    QualityPreset.SMALL_FILE -> R.string.preset_small
    QualityPreset.AUDIO_ONLY -> R.string.preset_audio
    QualityPreset.CUSTOM -> R.string.preset_custom
}

@StringRes
fun modeLabel(mode: PipelineMode): Int = when (mode) {
    PipelineMode.DOWNLOAD_ONLY -> R.string.mode_download
    PipelineMode.DOWNLOAD_AND_BLOSSOM -> R.string.mode_blossom
    PipelineMode.DOWNLOAD_AND_PUBLISH -> R.string.mode_publish
    PipelineMode.BLOSSOM_ONLY -> R.string.mode_blossom_only
}

@StringRes
fun policyLabel(policy: UploadPolicy): Int = when (policy) {
    UploadPolicy.PRIMARY_ONLY -> R.string.policy_primary
    UploadPolicy.PRIMARY_AND_BACKUP -> R.string.policy_backup
    UploadPolicy.ALL_SERVERS -> R.string.policy_all
    UploadPolicy.MANUAL -> R.string.policy_manual
    UploadPolicy.FAILOVER -> R.string.policy_failover
}

/** Theme names are proper names; only the generic ones are translated. */
@Composable
fun themeName(theme: ThemeId): String = when (theme) {
    ThemeId.SYSTEM -> stringResource(R.string.theme_system)
    ThemeId.LIGHT -> stringResource(R.string.theme_light)
    ThemeId.SAKURA -> "Sakura"
    ThemeId.LATTE -> "Catppuccin Latte"
    ThemeId.SOLARIZED_LIGHT -> "Solarized Light"
    ThemeId.DARK -> stringResource(R.string.theme_dark)
    ThemeId.AMOLED -> "AMOLED"
    ThemeId.NOSTR_PURPLE -> "Nostr Purple"
    ThemeId.SYNTHWAVE -> "Synthwave '84"
    ThemeId.SUNSET -> "Sunset"
    ThemeId.OCEAN -> "Ocean"
    ThemeId.FOREST -> "Forest"
    ThemeId.ROSE_PINE -> "Rosé Pine"
    ThemeId.CATPPUCCIN -> "Catppuccin Mocha"
    ThemeId.TOKYO_NIGHT -> "Tokyo Night"
    ThemeId.DRACULA -> "Dracula"
    ThemeId.NORD -> "Nord"
    ThemeId.GRUVBOX -> "Gruvbox"
    ThemeId.GRAPHITE -> "Graphite"
    ThemeId.TERMINAL_GREEN -> "Terminal Green"
    ThemeId.AMBER -> "Amber"
}

@Composable
fun formatBytes(bytes: Long): String = Formatter.formatShortFileSize(LocalContext.current, bytes)

@Composable
fun formatSpeed(bytesPerSecond: Long): String = stringResource(R.string.per_second, formatBytes(bytesPerSecond))

fun formatDuration(seconds: Double): String = DateUtils.formatElapsedTime(seconds.toLong())

@Composable
fun formatDate(epochSeconds: Long): String = DateUtils.formatDateTime(
    LocalContext.current, epochSeconds * 1000, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_ABBREV_MONTH or DateUtils.FORMAT_SHOW_YEAR,
)

/** `abcdef12…89abcdef`, readable and still recognisable. */
fun shortHash(value: String): String = if (value.length <= 20) value else value.take(8) + "…" + value.takeLast(8)
