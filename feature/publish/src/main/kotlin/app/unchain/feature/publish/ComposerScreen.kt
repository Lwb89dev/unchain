package app.unchain.feature.publish

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Hub
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.Publish
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.unchain.core.common.UrlPolicy
import app.unchain.core.model.MediaItem
import app.unchain.core.model.PublicationResult
import app.unchain.core.ui.ConfirmDialog
import app.unchain.core.ui.EmptyState
import app.unchain.core.ui.Hint
import app.unchain.core.ui.LabeledValue
import app.unchain.core.ui.LocalServices
import app.unchain.core.ui.Notice
import app.unchain.core.ui.Picker
import app.unchain.core.ui.R
import app.unchain.core.ui.Screen
import app.unchain.core.ui.ScrollColumn
import app.unchain.core.ui.SectionHeader
import app.unchain.core.ui.SurfaceCard
import app.unchain.core.ui.SwitchRow
import app.unchain.core.ui.copyToClipboard
import app.unchain.core.ui.formatDate
import app.unchain.core.ui.rememberActions
import app.unchain.core.ui.shareText
import app.unchain.protocol.nostr.DefaultRelays
import app.unchain.protocol.nostr.NostrEvent
import app.unchain.protocol.nostr.PublicationBuilder
import app.unchain.protocol.nostr.PublicationDraft
import app.unchain.protocol.nostr.PublicationType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

private fun typeLabel(type: PublicationType) = when (type) {
    PublicationType.NOTE -> R.string.type_note
    PublicationType.VIDEO -> R.string.type_video
    PublicationType.SHORT_VIDEO -> R.string.type_short
    PublicationType.ADDRESSABLE_VIDEO -> R.string.type_addressable
    PublicationType.ADDRESSABLE_SHORT_VIDEO -> R.string.type_addressable_short
    PublicationType.FILE_METADATA -> R.string.type_file
}

/** Writes a Nostr publication about an uploaded file. Nothing is sent without the final confirmation. */
@Composable
fun ComposerScreen(sha256: String, onBack: () -> Unit) {
    val services = LocalServices.current
    val account by services.accounts.active.collectAsStateWithLifecycle()
    val owner = account?.pubkey
    val allCopies by services.blobs.observeAll().collectAsStateWithLifecycle(initialValue = null)
    var item by remember(sha256) { mutableStateOf<MediaItem?>(null) }
    var loaded by remember(sha256) { mutableStateOf(false) }
    LaunchedEffect(sha256) {
        item = services.library.findByHash(sha256)
        loaded = true
    }

    Screen(title = stringResource(R.string.compose_publication), onBack = onBack) { modifier ->
        val copies = allCopies?.filter { it.sha256 == sha256 && it.ownerPubkey == owner }
        if (!loaded || copies == null) return@Screen
        if (owner == null || copies.isEmpty()) {
            // Only the identity that uploaded a file publishes it from here.
            EmptyState(Icons.Outlined.CloudOff, stringResource(R.string.not_uploaded_by_account), modifier)
            return@Screen
        }
        Composer(modifier, sha256, owner, item, copies)
    }
}

@Composable
private fun Composer(
    modifier: Modifier,
    sha256: String,
    owner: String,
    item: MediaItem?,
    copies: List<app.unchain.core.model.BlobCopy>,
) {
    val services = LocalServices.current
    val actions = rememberActions()
    val context = LocalContext.current
    val mime = item?.mime ?: copies.first().mime

    var type by rememberSaveable(sha256) { mutableStateOf(defaultType(mime, item?.width, item?.height)) }
    var primaryServer by rememberSaveable(sha256) { mutableStateOf(copies.first().server) }
    var title by rememberSaveable(sha256, item?.id) { mutableStateOf(item?.title ?: copies.first().fileName.orEmpty()) }
    var text by rememberSaveable(sha256) { mutableStateOf("") }
    var hashtags by rememberSaveable(sha256) { mutableStateOf("") }
    var warn by rememberSaveable(sha256) { mutableStateOf(false) }
    var warning by rememberSaveable(sha256) { mutableStateOf("") }
    var credit by rememberSaveable(sha256) { mutableStateOf(true) }
    val originalLabel = stringResource(R.string.attribution_source)
    var attribution by rememberSaveable(sha256, item?.id) {
        val source = provenance(item)
        val who = listOfNotNull(source.originalAuthor, source.platform).joinToString(" · ")
        mutableStateOf(
            listOfNotNull(who.takeIf { it.isNotEmpty() }?.let { "$originalLabel $it" }, source.originalUrl).joinToString("\n"),
        )
    }
    val thumbnail = item?.thumbnailPath?.let(::File)?.takeIf { it.isFile }
    var sendThumbnail by rememberSaveable(sha256) { mutableStateOf(true) }
    var thumbnailUrl by rememberSaveable(sha256) { mutableStateOf<String?>(null) }

    val ownRelays by remember(owner) { services.accounts.observeRelays(owner) }.collectAsStateWithLifecycle(initialValue = emptyList())
    val suggested = ownRelays.filter { it.write }.map { it.url }.ifEmpty { DefaultRelays.PUBLISH }
    var added by rememberSaveable(sha256) { mutableStateOf(listOf<String>()) }
    var excluded by rememberSaveable(sha256) { mutableStateOf(listOf<String>()) }
    val relays = (suggested + added).distinct()
    val selected = relays.filterNot { it in excluded }
    var newRelay by remember { mutableStateOf("") }

    var preview by rememberSaveable { mutableStateOf(false) }
    var confirm by remember { mutableStateOf(false) }
    var sending by remember { mutableStateOf(false) }
    var result by remember(sha256) { mutableStateOf<PublicationResult?>(null) }
    val history by remember(sha256) { services.publications.observe(sha256) }.collectAsStateWithLifecycle(initialValue = emptyList())

    val primary = copies.firstOrNull { it.server == primaryServer } ?: copies.first()

    fun draft(thumb: String?) = PublicationDraft(
        type = type,
        text = text,
        title = title.trim(),
        media = attachment(item, copies, primary, thumb),
        provenance = provenance(item),
        hashtags = PublicationBuilder.hashtags(hashtags),
        contentWarning = warning.trim().takeIf { warn },
        attribution = attribution.takeIf { credit && it.isNotBlank() },
        // Stable per file, so editing an addressable publication replaces it.
        identifier = sha256.take(32),
    )

    val exported = stringResource(R.string.exported)
    val copied = stringResource(R.string.copied)
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) {
            actions.run {
                val json = metadataJson(draft(thumbnailUrl))
                withContext(Dispatchers.IO) { context.contentResolver.openOutputStream(uri, "wt")?.use { it.write(json.toByteArray()) } }
                actions.message(exported)
            }
        }
    }

    ScrollColumn(modifier) {
        SurfaceCard {
            SectionHeader(stringResource(R.string.link), icon = Icons.Outlined.Link)
            LabeledValue(stringResource(R.string.link), primary.url, copyable = true)
            LabeledValue("SHA-256", sha256, copyable = true, monospace = true)
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilledTonalButton(
                    onClick = {
                        context.copyToClipboard(primary.url)
                        actions.message(copied)
                    },
                    shape = RoundedCornerShape(14.dp),
                ) {
                    Icon(Icons.Outlined.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.copy_link))
                }
                // Opens the system sheet: OUTKAST, Mialuna, Amethyst, Primal or any other app.
                FilledTonalButton(
                    onClick = { context.shareText(primary.url) },
                    shape = RoundedCornerShape(14.dp),
                ) {
                    Icon(Icons.Outlined.Share, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.share_link))
                }
                OutlinedButton(
                    onClick = { export.launch("${sha256.take(16)}.json") },
                    shape = RoundedCornerShape(14.dp),
                ) { Text(stringResource(R.string.export_metadata)) }
            }
        }

        SurfaceCard {
            SectionHeader(stringResource(R.string.publication), icon = Icons.Outlined.Edit)
            val labels = publicationTypes(mime)
            Picker(
                stringResource(R.string.publication_type), type, labels,
                { "${stringResource(typeLabel(it))} (kind ${it.kind})" }, { type = it }, Modifier.fillMaxWidth(),
            )
            if (copies.size > 1) {
                Picker(
                    stringResource(R.string.primary_server), primary, copies,
                    { UrlPolicy.hostOf(it.server) ?: it.server }, { primaryServer = it.server }, Modifier.fillMaxWidth(),
                )
            }
            if (type != PublicationType.NOTE) {
                OutlinedTextField(
                    title, { title = it.take(300) },
                    label = { Text(stringResource(R.string.title)) },
                    shape = MaterialTheme.shapes.medium,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            OutlinedTextField(
                text, { text = it.take(10_000) },
                label = { Text(stringResource(R.string.text)) },
                minLines = 3,
                shape = MaterialTheme.shapes.medium,
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                hashtags, { hashtags = it.take(500) },
                label = { Text(stringResource(R.string.hashtags)) },
                shape = MaterialTheme.shapes.medium,
                modifier = Modifier.fillMaxWidth(),
            )
            SwitchRow(stringResource(R.string.content_warning), warn, { warn = it })
            AnimatedVisibility(visible = warn) {
                OutlinedTextField(
                    warning, { warning = it.take(200) },
                    label = { Text(stringResource(R.string.content_warning_reason)) },
                    shape = MaterialTheme.shapes.medium,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            SwitchRow(stringResource(R.string.credit_source), credit, { credit = it }, stringResource(R.string.credit_source_hint))
            AnimatedVisibility(visible = credit) {
                OutlinedTextField(
                    attribution, { attribution = it.take(1_000) },
                    label = { Text(stringResource(R.string.attribution)) },
                    shape = MaterialTheme.shapes.medium,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            if (thumbnail != null && thumbnailUrl == null) {
                SwitchRow(stringResource(R.string.upload_thumbnail), sendThumbnail, { sendThumbnail = it }, stringResource(R.string.upload_thumbnail_hint))
            }
        }

        SurfaceCard {
            SectionHeader(stringResource(R.string.relays), icon = Icons.Outlined.Hub, badge = "${selected.size}/${relays.size}")
            relays.forEach { relay ->
                val checked = relay !in excluded
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clip(MaterialTheme.shapes.small)
                        .heightIn(min = 48.dp)
                        .clickable { excluded = if (checked) excluded + relay else excluded - relay },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(checked = checked, onCheckedChange = null)
                    Text(relay, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(start = 8.dp))
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    newRelay, { newRelay = it },
                    label = { Text(stringResource(R.string.add_relay)) },
                    placeholder = { Text("wss://") },
                    singleLine = true,
                    shape = MaterialTheme.shapes.medium,
                    modifier = Modifier.weight(1f),
                )
                TextButton(
                    enabled = UrlPolicy.normalizeRelay(newRelay) != null,
                    onClick = {
                        added = added + UrlPolicy.normalizeRelay(newRelay)!!
                        newRelay = ""
                    },
                ) { Text(stringResource(R.string.add)) }
            }
        }

        SurfaceCard {
            TextButton(onClick = { preview = !preview }) {
                Icon(Icons.Outlined.Code, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.preview))
            }
            AnimatedVisibility(visible = preview) {
                Text(
                    previewJson(PublicationBuilder.build(draft(thumbnailUrl))),
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                    modifier = Modifier.fillMaxWidth().clip(MaterialTheme.shapes.small)
                        .background(MaterialTheme.colorScheme.surfaceVariant).padding(12.dp),
                )
            }
            Notice(stringResource(R.string.publish_public_notice))
            Button(
                onClick = { confirm = true },
                enabled = !sending && selected.isNotEmpty(),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                if (sending) {
                    CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                } else {
                    Icon(Icons.Outlined.Publish, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.publish))
                }
            }
        }

        result?.let { outcome ->
            SurfaceCard {
                SectionHeader(stringResource(if (outcome.accepted) R.string.published_ok else R.string.error_publish_rejected))
                outcome.acks.forEach { ack ->
                    Hint((if (ack.accepted) "✓ " else "✗ ") + ack.relay + ack.message.takeIf { it.isNotBlank() }?.let { " — $it" }.orEmpty())
                }
            }
        }

        if (history.isNotEmpty()) {
            SurfaceCard {
                SectionHeader(stringResource(R.string.past_publications), icon = Icons.Outlined.History, badge = history.size.toString())
                history.forEach { record ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Hint(
                            "kind ${record.kind} · ${formatDate(record.createdAt)} · ${record.accepted.size}✓ ${record.rejected.size}✗",
                            Modifier.weight(1f),
                        )
                        TextButton(
                            enabled = !sending && selected.isNotEmpty() && record.pubkey == owner,
                            onClick = {
                                actions.run {
                                    val event = NostrEvent.fromJson(record.eventJson) ?: return@run
                                    result = services.publisher.republish(event, selected)
                                }
                            },
                        ) { Text(stringResource(R.string.send_again)) }
                    }
                }
            }
        }
    }

    val publishedMessage = stringResource(R.string.published_ok)
    val rejectedMessage = stringResource(R.string.error_publish_rejected)
    if (confirm) {
        ConfirmDialog(
            title = stringResource(R.string.publish),
            text = stringResource(R.string.publish_confirm, selected.size),
            confirm = stringResource(R.string.publish),
            onConfirm = {
                actions.run {
                    sending = true
                    try {
                        var picture = thumbnailUrl
                        if (picture == null && sendThumbnail && thumbnail != null) {
                            picture = services.blossom.uploadImage(thumbnail, owner, primary.server)
                            thumbnailUrl = picture
                        }
                        val outcome = services.publisher.publish(draft(picture), owner, selected)
                        result = outcome
                        // The details appear below the button, possibly off screen: say it right away.
                        actions.message(if (outcome.accepted) publishedMessage else rejectedMessage)
                    } finally {
                        sending = false
                    }
                }
            },
            onDismiss = { confirm = false },
        )
    }
}
