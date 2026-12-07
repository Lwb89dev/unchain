package app.unchain.feature.home

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Compress
import androidx.compose.material.icons.outlined.DataSaverOn
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Headphones
import androidx.compose.material.icons.outlined.HighQuality
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.Verified
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.unchain.core.designsystem.extras
import app.unchain.core.model.AppSettings
import app.unchain.core.model.AudioFormat
import app.unchain.core.model.Container
import app.unchain.core.model.DownloadOptions
import app.unchain.core.model.FormatInfo
import app.unchain.core.model.MediaInfo
import app.unchain.core.model.QualityPreset
import app.unchain.core.ui.Hint
import app.unchain.core.ui.LabeledValue
import app.unchain.core.ui.Notice
import app.unchain.core.ui.Picker
import app.unchain.core.ui.PillBadge
import app.unchain.core.ui.R
import app.unchain.core.ui.SectionHeader
import app.unchain.core.ui.SurfaceCard
import app.unchain.core.ui.SwitchRow
import app.unchain.core.ui.Thumbnail
import app.unchain.core.ui.formatBytes
import app.unchain.core.ui.formatDate
import app.unchain.core.ui.formatDuration
import app.unchain.core.ui.formatRichText
import app.unchain.core.ui.openWeb
import app.unchain.core.ui.presetLabel

private fun codecName(codec: String): String = when {
    codec.startsWith("avc") || codec == "h264" -> "H.264"
    codec.startsWith("hev") || codec.startsWith("hvc") || codec == "h265" -> "H.265"
    codec.startsWith("vp9") || codec.startsWith("vp09") -> "VP9"
    codec.startsWith("av01") -> "AV1"
    codec.startsWith("mp4a") -> "AAC"
    codec.startsWith("opus") -> "Opus"
    else -> codec.substringBefore('.').uppercase()
}

private fun presetIcon(preset: QualityPreset): ImageVector = when (preset) {
    QualityPreset.ORIGINAL -> Icons.Outlined.HighQuality
    QualityPreset.NOSTR_COMPATIBLE -> Icons.Outlined.AutoAwesome
    QualityPreset.MAX_COMPATIBILITY -> Icons.Outlined.Verified
    QualityPreset.DATA_SAVER -> Icons.Outlined.DataSaverOn
    QualityPreset.SMALL_FILE -> Icons.Outlined.Compress
    QualityPreset.AUDIO_ONLY -> Icons.Outlined.Headphones
    QualityPreset.CUSTOM -> Icons.Outlined.Tune
}

/** The largest size the source itself reported; nothing is guessed. */
private fun reportedSize(formats: List<FormatInfo>): Pair<Long, Boolean>? {
    val video = formats.filter { it.hasVideo }.maxByOrNull { (it.height ?: 0) }
    val audio = formats.filter { !it.hasVideo && it.hasAudio }.maxByOrNull { it.totalBitrateKbps ?: 0.0 }
    val parts = listOfNotNull(video, audio.takeIf { video == null || !video.hasAudio })
        .ifEmpty { formats.takeLast(1) }
    if (parts.isEmpty() || parts.any { it.size == null && it.approximateSize == null }) return null
    return parts.sumOf { it.size ?: it.approximateSize!! } to parts.any { it.size == null }
}

/** What was found: enough to recognize it before choosing how to save it. */
@Composable
fun MediaSummary(info: MediaInfo) {
    SurfaceCard(contentPadding = PaddingValues(0.dp)) {
        if (info.thumbnailUrl != null) {
            Thumbnail(
                model = info.thumbnailUrl,
                modifier = Modifier.fillMaxWidth().aspectRatio(16f / 9f),
                shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp),
                duration = info.durationSeconds?.let(::formatDuration),
                scrim = true,
                overlay = {
                    info.platform?.let { platform ->
                        PillBadge(
                            text = platform,
                            containerColor = Color.Black.copy(alpha = 0.68f),
                            contentColor = Color.White,
                            modifier = Modifier.align(Alignment.TopStart).padding(10.dp),
                        )
                    }
                },
            )
        }
        Column(
            modifier = Modifier.padding(
                start = 16.dp,
                end = 16.dp,
                top = if (info.thumbnailUrl != null) 4.dp else 16.dp,
                bottom = 16.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(info.title, style = MaterialTheme.typography.titleMedium)
            val facts = listOfNotNull(
                info.author,
                info.platform.takeIf { info.thumbnailUrl == null },
                info.durationSeconds?.takeIf { info.thumbnailUrl == null }?.let { formatDuration(it) },
                info.publishedAt?.let { formatDate(it) },
            )
            if (facts.isNotEmpty()) Hint(facts.joinToString(" · "))
        }
    }
}

/** Everything the source reported about the media. */
@Composable
fun MediaDetails(info: MediaInfo) {
    val context = LocalContext.current
    var expanded by rememberSaveable(info.sourceUrl) { mutableStateOf(false) }
    val heights = info.formats.mapNotNull { format -> format.height?.let { minOf(it, format.width ?: it) } }
        .distinct().sortedDescending()
    val videoCodecs = info.formats.mapNotNull { it.videoCodec?.let(::codecName) }.distinct()
    val audioCodecs = info.formats.mapNotNull { it.audioCodec?.let(::codecName) }.distinct()
    val maxFps = info.formats.mapNotNull { it.fps }.maxOrNull()
    val size = reportedSize(info.formats)

    SurfaceCard {
        SectionHeader(stringResource(R.string.details), icon = Icons.Outlined.Info)

        // Quick at-a-glance spec pills
        Row(
            Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            heights.firstOrNull()?.let { PillBadge("${it}p") }
            maxFps?.takeIf { it > 30 }?.let { PillBadge("${it.toInt()} fps") }
            videoCodecs.firstOrNull()?.let { PillBadge(it) }
            audioCodecs.firstOrNull()?.let { PillBadge(it) }
            size?.let { (bytes, approx) ->
                PillBadge(if (approx) stringResource(R.string.size_approximate, formatBytes(bytes)) else formatBytes(bytes))
            }
        }

        if (heights.isNotEmpty()) LabeledValue(stringResource(R.string.resolutions), heights.joinToString { "${it}p" })
        if (videoCodecs.isNotEmpty() || audioCodecs.isNotEmpty()) {
            LabeledValue(stringResource(R.string.codecs), (videoCodecs + audioCodecs).joinToString())
        }
        maxFps?.let { LabeledValue(stringResource(R.string.frame_rate), "${it.toInt()} fps") }
        val containers = info.formats.map { it.extension.uppercase() }.distinct()
        if (containers.isNotEmpty()) LabeledValue(stringResource(R.string.formats), containers.joinToString())
        LabeledValue(
            stringResource(R.string.size),
            when {
                size == null -> stringResource(R.string.size_unknown)
                size.second -> stringResource(R.string.size_approximate, formatBytes(size.first))
                else -> formatBytes(size.first)
            },
        )
        if (info.subtitles.isNotEmpty()) {
            LabeledValue(stringResource(R.string.subtitles), info.subtitles.map { it.language }.distinct().take(20).joinToString())
        }
        info.playlistTitle?.let { LabeledValue(stringResource(R.string.playlist), it) }
        info.license?.let { LabeledValue(stringResource(R.string.license), it) }
        info.description?.takeIf { it.isNotBlank() }?.let { description ->
            HorizontalDivider(color = MaterialTheme.extras.cardBorder)
            Text(
                formatRichText(description),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = if (expanded) Int.MAX_VALUE else 3,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.clickable { expanded = !expanded },
            )
        }
        val page = info.webpageUrl ?: info.sourceUrl
        if (page.startsWith("http")) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { context.openWeb(page) }
                    .padding(vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(
                    Icons.AutoMirrored.Outlined.OpenInNew,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(16.dp),
                )
                Text(
                    page,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

private val RESOLUTIONS = listOf(null, 4320, 2160, 1440, 1080, 720, 480, 360, 240)

private fun clock(text: String): Double? {
    if (text.isBlank()) return null
    val parts = text.trim().split(':')
    if (parts.size > 3) return null
    return parts.fold(0.0) { total, part -> total * 60 + (part.toDoubleOrNull() ?: return null) }
}

@Composable
fun QualityControls(options: DownloadOptions, info: MediaInfo?, settings: AppSettings, onChange: (DownloadOptions) -> Unit) {
    var advanced by rememberSaveable { mutableStateOf(false) }
    val chevronAngle by animateFloatAsState(if (advanced) 180f else 0f, label = "advancedChevron")

    SurfaceCard {
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            QualityPreset.entries.forEach { preset ->
                val selected = options.preset == preset
                FilterChip(
                    selected = selected,
                    onClick = {
                        onChange(
                            options.copy(
                                preset = preset,
                                maxHeight = settings.compatibleMaxHeight.takeIf { preset == QualityPreset.NOSTR_COMPATIBLE },
                                audioFormat = if (preset == QualityPreset.AUDIO_ONLY) settings.defaultAudioFormat else options.audioFormat,
                            ),
                        )
                    },
                    leadingIcon = {
                        Icon(presetIcon(preset), contentDescription = null, modifier = Modifier.size(16.dp))
                    },
                    label = { Text(stringResource(presetLabel(preset))) },
                )
            }
        }
        val audioOnly = options.wantsAudioOnly
        val converts = options.preset in setOf(
            QualityPreset.NOSTR_COMPATIBLE, QualityPreset.MAX_COMPATIBILITY, QualityPreset.DATA_SAVER, QualityPreset.SMALL_FILE,
        )
        if (converts) Hint(stringResource(R.string.preset_conversion_notice))
        if (audioOnly && options.audioFormat.lossy) Notice(stringResource(R.string.audio_lossy_notice))

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (!audioOnly) {
                val best = stringResource(R.string.best)
                val choices = if (options.maxHeight in RESOLUTIONS) RESOLUTIONS else RESOLUTIONS + options.maxHeight
                Picker(
                    stringResource(R.string.max_resolution), options.maxHeight, choices,
                    { it?.let { height -> "${height}p" } ?: best },
                    { onChange(options.copy(maxHeight = it)) },
                    Modifier.weight(1f),
                )
                if (options.preset == QualityPreset.ORIGINAL || options.preset == QualityPreset.CUSTOM) {
                    val auto = stringResource(R.string.automatic)
                    Picker(
                        stringResource(R.string.container), options.container, Container.entries,
                        { if (it == Container.AUTO) auto else it.name },
                        { onChange(options.copy(container = it)) },
                        Modifier.weight(1f),
                    )
                }
            } else {
                val original = stringResource(R.string.preset_original)
                Picker(
                    stringResource(R.string.audio_format), options.audioFormat, AudioFormat.entries,
                    { if (it == AudioFormat.ORIGINAL) original else it.name },
                    { onChange(options.copy(audioFormat = it)) },
                    Modifier.weight(1f),
                )
            }
        }

        TextButton(onClick = { advanced = !advanced }) {
            Text(stringResource(if (advanced) R.string.hide_advanced else R.string.advanced))
            Spacer(Modifier.width(4.dp))
            Icon(
                Icons.Outlined.ExpandMore,
                contentDescription = null,
                modifier = Modifier.size(18.dp).rotate(chevronAngle),
            )
        }

        AnimatedVisibility(
            visible = advanced,
            enter = expandVertically() + fadeIn(),
            exit = shrinkVertically() + fadeOut(),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                HorizontalDivider(color = MaterialTheme.extras.cardBorder)
                if (!audioOnly && options.preset == QualityPreset.CUSTOM) {
                    var custom by remember { mutableStateOf(options.maxHeight?.toString().orEmpty()) }
                    OutlinedTextField(
                        custom,
                        {
                            custom = it.filter(Char::isDigit).take(4)
                            onChange(options.copy(maxHeight = custom.toIntOrNull()?.takeIf { value -> value >= 100 }))
                        },
                        label = { Text(stringResource(R.string.custom_resolution)) },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        shape = MaterialTheme.shapes.medium,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                if (info != null) TrackPickers(options, info, onChange)

                info?.subtitles?.map { it.language }?.distinct()?.takeIf { it.isNotEmpty() }?.let { languages ->
                    Hint(stringResource(R.string.subtitles))
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        languages.take(30).forEach { language ->
                            val selected = language in options.subtitleLanguages
                            FilterChip(
                                selected = selected,
                                onClick = {
                                    onChange(
                                        options.copy(
                                            subtitleLanguages = if (selected) options.subtitleLanguages - language else options.subtitleLanguages + language,
                                        ),
                                    )
                                },
                                label = { Text(language) },
                            )
                        }
                    }
                    if (!audioOnly) {
                        SwitchRow(stringResource(R.string.embed_subtitles), options.embedSubtitles, { onChange(options.copy(embedSubtitles = it)) })
                    }
                }
                SwitchRow(stringResource(R.string.save_thumbnail), options.saveThumbnail, { onChange(options.copy(saveThumbnail = it)) })
                SwitchRow(stringResource(R.string.embed_metadata), options.embedMetadata, { onChange(options.copy(embedMetadata = it)) })

                var from by remember(info?.sourceUrl) { mutableStateOf("") }
                var to by remember(info?.sourceUrl) { mutableStateOf("") }
                fun trim(start: String, end: String) {
                    val begin = clock(start)
                    val finish = clock(end)?.takeIf { it > (begin ?: 0.0) }
                    onChange(options.copy(startSeconds = begin?.takeIf { it > 0 }, endSeconds = finish))
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        from, { from = it; trim(it, to) },
                        label = { Text(stringResource(R.string.trim_start)) },
                        placeholder = { Text("0:00") },
                        singleLine = true,
                        shape = MaterialTheme.shapes.medium,
                        modifier = Modifier.weight(1f),
                    )
                    OutlinedTextField(
                        to, { to = it; trim(from, it) },
                        label = { Text(stringResource(R.string.trim_end)) },
                        placeholder = { Text("1:30") },
                        singleLine = true,
                        shape = MaterialTheme.shapes.medium,
                        modifier = Modifier.weight(1f),
                    )
                }
                if (options.startSeconds != null || options.endSeconds != null) Hint(stringResource(R.string.trim_notice))
            }
        }
    }
}

@Composable
private fun TrackPickers(options: DownloadOptions, info: MediaInfo, onChange: (DownloadOptions) -> Unit) {
    val auto = stringResource(R.string.automatic)

    @Composable
    fun label(format: FormatInfo?): String {
        if (format == null) return auto
        val size = (format.size ?: format.approximateSize)?.let { formatBytes(it) }
        return listOfNotNull(
            format.height?.let { "${it}p" },
            format.fps?.takeIf { it > 30 }?.let { "${it.toInt()}fps" },
            (format.videoCodec ?: format.audioCodec)?.let(::codecName),
            format.language,
            format.totalBitrateKbps?.let { "${it.toInt()}k" },
            format.extension,
            size,
        ).joinToString(" · ")
    }

    val video = info.formats.filter { it.hasVideo }.asReversed()
    val audio = info.formats.filter { !it.hasVideo && it.hasAudio }.asReversed()
    if (!options.wantsAudioOnly && video.size > 1) {
        Picker(
            stringResource(R.string.video_track), video.firstOrNull { it.id == options.videoFormatId },
            listOf(null) + video, { label(it) }, { onChange(options.copy(videoFormatId = it?.id)) }, Modifier.fillMaxWidth(),
        )
    }
    if (audio.size > 1) {
        Picker(
            stringResource(R.string.audio_track), audio.firstOrNull { it.id == options.audioFormatId },
            listOf(null) + audio, { label(it) }, { onChange(options.copy(audioFormatId = it?.id)) }, Modifier.fillMaxWidth(),
        )
        val languages = audio.mapNotNull { it.language }.distinct()
        if (languages.size > 1) {
            Picker(
                stringResource(R.string.audio_language), options.audioLanguage, listOf(null) + languages,
                { it ?: auto }, { onChange(options.copy(audioLanguage = it)) }, Modifier.fillMaxWidth(),
            )
        }
    }
}
