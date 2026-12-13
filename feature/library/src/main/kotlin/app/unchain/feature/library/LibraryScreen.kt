package app.unchain.feature.library

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Sort
import androidx.compose.material.icons.automirrored.outlined.ViewList
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.outlined.Checklist
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Deselect
import androidx.compose.material.icons.outlined.RadioButtonUnchecked
import androidx.compose.material.icons.outlined.SelectAll
import androidx.compose.material.icons.outlined.CloudDone
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.CreateNewFolder
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.FileDownload
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.GridView
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.Movie
import androidx.compose.material.icons.outlined.MusicNote
import androidx.compose.material.icons.outlined.VideoLibrary
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.LinearProgressIndicator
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.unchain.core.designsystem.extras
import app.unchain.core.model.LibraryQuery
import app.unchain.core.model.LibrarySort
import app.unchain.core.model.MediaItem
import app.unchain.core.model.MediaKind
import app.unchain.core.model.UploadFilter
import app.unchain.core.ui.ConfirmDialog
import app.unchain.core.ui.EmptyState
import app.unchain.core.ui.Hint
import app.unchain.core.ui.LocalServices
import app.unchain.core.ui.R
import app.unchain.core.ui.Screen
import app.unchain.core.ui.SearchField
import app.unchain.core.ui.SurfaceCard
import app.unchain.core.ui.Thumbnail
import app.unchain.core.ui.formatBytes
import app.unchain.core.ui.formatDuration
import app.unchain.core.ui.rememberActions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

private fun sortLabel(sort: LibrarySort) = when (sort) {
    LibrarySort.NEWEST -> R.string.sort_newest
    LibrarySort.OLDEST -> R.string.sort_oldest
    LibrarySort.LARGEST -> R.string.sort_largest
    LibrarySort.LONGEST -> R.string.sort_longest
    LibrarySort.TITLE -> R.string.sort_title
}

@Composable
fun LibraryScreen(onOpenItem: (Long) -> Unit) {
    val services = LocalServices.current
    val actions = rememberActions()
    val context = LocalContext.current

    var text by rememberSaveable { mutableStateOf("") }
    var kind by rememberSaveable { mutableStateOf<MediaKind?>(null) }
    var favorites by rememberSaveable { mutableStateOf(false) }
    var platform by rememberSaveable { mutableStateOf<String?>(null) }
    var tag by rememberSaveable { mutableStateOf<String?>(null) }
    var collection by rememberSaveable { mutableStateOf<Long?>(null) }
    var upload by rememberSaveable { mutableStateOf(UploadFilter.ANY) }
    var sort by rememberSaveable { mutableStateOf(LibrarySort.NEWEST) }
    var grid by rememberSaveable { mutableStateOf(true) }
    var newCollection by remember { mutableStateOf(false) }
    var selecting by rememberSaveable { mutableStateOf(false) }
    var selected by rememberSaveable { mutableStateOf(emptySet<Long>()) }
    var pendingDelete by remember { mutableStateOf<List<MediaItem>?>(null) }
    var deleting by remember { mutableStateOf(false) }

    val query = LibraryQuery(text, kind, favorites, platform, collection, tag, upload, sort)
    val items by remember(query) { services.library.observe(query) }.collectAsStateWithLifecycle(initialValue = emptyList())
    val platforms by services.library.observePlatforms().collectAsStateWithLifecycle(initialValue = emptyList())
    val tags by services.library.observeTags().collectAsStateWithLifecycle(initialValue = emptyList())
    val collections by services.library.observeCollections().collectAsStateWithLifecycle(initialValue = emptyList())

    val exported = stringResource(R.string.exported)
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) {
            actions.run {
                val catalog = services.library.exportCatalog()
                withContext(Dispatchers.IO) {
                    context.contentResolver.openOutputStream(uri, "wt")?.use { it.write(catalog.toByteArray()) }
                }
                actions.message(exported)
            }
        }
    }

    // Only what is on screen counts: a filter must never hide files that are about to be deleted.
    val chosen = items.filter { it.id in selected }

    fun stopSelecting() {
        if (deleting) return
        selecting = false
        selected = emptySet()
    }

    fun toggle(id: Long) {
        if (deleting) return
        selected = if (id in selected) selected - id else selected + id
    }

    fun startSelecting(id: Long) {
        if (deleting) return
        selecting = true
        selected = selected + id
    }

    BackHandler(enabled = selecting, onBack = ::stopSelecting)

    Screen(
        title = if (selecting) {
            pluralStringResource(R.plurals.items_selected, chosen.size, chosen.size)
        } else {
            stringResource(R.string.nav_library)
        },
        onBack = if (selecting) ::stopSelecting else null,
        actions = {
            if (selecting) {
                val all = chosen.size == items.size
                IconButton(onClick = { selected = if (all) emptySet() else items.map { it.id }.toSet() }, enabled = !deleting) {
                    Icon(
                        if (all) Icons.Outlined.Deselect else Icons.Outlined.SelectAll,
                        contentDescription = stringResource(if (all) R.string.select_none else R.string.select_all),
                    )
                }
                IconButton(onClick = { pendingDelete = chosen.toList() }, enabled = chosen.isNotEmpty() && !deleting) {
                    Icon(Icons.Outlined.Delete, contentDescription = stringResource(R.string.delete))
                }
                return@Screen
            }
            IconButton(onClick = { grid = !grid }) {
                Icon(
                    if (grid) Icons.AutoMirrored.Outlined.ViewList else Icons.Outlined.GridView,
                    contentDescription = stringResource(if (grid) R.string.view_list else R.string.view_grid),
                )
            }
            Box {
                var sorting by remember { mutableStateOf(false) }
                IconButton(onClick = { sorting = true }) {
                    Icon(Icons.AutoMirrored.Outlined.Sort, contentDescription = stringResource(R.string.sort))
                }
                DropdownMenu(expanded = sorting, onDismissRequest = { sorting = false }) {
                    LibrarySort.entries.forEach {
                        DropdownMenuItem(
                            text = {
                                Text(
                                    stringResource(sortLabel(it)),
                                    fontWeight = if (it == sort) FontWeight.SemiBold else FontWeight.Normal,
                                    color = if (it == sort) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                                )
                            },
                            onClick = { sort = it; sorting = false },
                        )
                    }
                }
            }
            Box {
                var menu by remember { mutableStateOf(false) }
                IconButton(onClick = { menu = true }) {
                    Icon(Icons.Outlined.MoreVert, contentDescription = stringResource(R.string.more))
                }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    if (items.isNotEmpty()) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.select_items)) },
                            leadingIcon = { Icon(Icons.Outlined.Checklist, contentDescription = null) },
                            onClick = { menu = false; selecting = true },
                        )
                    }
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.new_collection)) },
                        leadingIcon = { Icon(Icons.Outlined.CreateNewFolder, contentDescription = null) },
                        onClick = { menu = false; newCollection = true },
                    )
                    collection?.let { id ->
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.delete_collection)) },
                            onClick = {
                                menu = false
                                collection = null
                                actions.run { services.library.deleteCollection(id) }
                            },
                        )
                    }
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.export_catalog)) },
                        leadingIcon = { Icon(Icons.Outlined.FileDownload, contentDescription = null) },
                        onClick = { menu = false; export.launch("unchain-library.json") },
                    )
                }
            }
        },
        bottomBar = { if (deleting) LinearProgressIndicator(Modifier.fillMaxWidth()) },
    ) { modifier ->
        Column(modifier) {
            SearchField(
                value = text,
                onValueChange = { text = it },
                placeholder = stringResource(R.string.search),
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            )
            Row(
                Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (items.isNotEmpty()) {
                    FilterChip(
                        selected = selecting,
                        onClick = { if (selecting) stopSelecting() else selecting = true },
                        enabled = !deleting,
                        leadingIcon = { Icon(Icons.Outlined.Checklist, contentDescription = null, modifier = Modifier.size(16.dp)) },
                        label = { Text(stringResource(R.string.select_items)) },
                    )
                }
                FilterChip(
                    selected = kind == MediaKind.VIDEO,
                    onClick = { kind = MediaKind.VIDEO.takeIf { kind != it } },
                    leadingIcon = { Icon(Icons.Outlined.Movie, contentDescription = null, modifier = Modifier.size(16.dp)) },
                    label = { Text(stringResource(R.string.videos)) },
                )
                FilterChip(
                    selected = kind == MediaKind.AUDIO,
                    onClick = { kind = MediaKind.AUDIO.takeIf { kind != it } },
                    leadingIcon = { Icon(Icons.Outlined.MusicNote, contentDescription = null, modifier = Modifier.size(16.dp)) },
                    label = { Text(stringResource(R.string.audio)) },
                )
                FilterChip(
                    selected = favorites,
                    onClick = { favorites = !favorites },
                    leadingIcon = {
                        Icon(
                            if (favorites) Icons.Filled.Favorite else Icons.Outlined.FavoriteBorder,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                    },
                    label = { Text(stringResource(R.string.favorites)) },
                )
                FilterChip(
                    selected = upload == UploadFilter.UPLOADED,
                    onClick = { upload = if (upload == UploadFilter.UPLOADED) UploadFilter.ANY else UploadFilter.UPLOADED },
                    leadingIcon = { Icon(Icons.Outlined.CloudDone, contentDescription = null, modifier = Modifier.size(16.dp)) },
                    label = { Text(stringResource(R.string.uploaded)) },
                )
                FilterChip(
                    selected = upload == UploadFilter.NOT_UPLOADED,
                    onClick = { upload = if (upload == UploadFilter.NOT_UPLOADED) UploadFilter.ANY else UploadFilter.NOT_UPLOADED },
                    leadingIcon = { Icon(Icons.Outlined.CloudOff, contentDescription = null, modifier = Modifier.size(16.dp)) },
                    label = { Text(stringResource(R.string.not_uploaded)) },
                )
                collections.forEach { entry ->
                    FilterChip(
                        selected = collection == entry.id,
                        onClick = { collection = entry.id.takeIf { collection != entry.id } },
                        leadingIcon = { Icon(Icons.Outlined.Folder, contentDescription = null, modifier = Modifier.size(16.dp)) },
                        label = { Text("${entry.name} (${entry.itemCount})") },
                    )
                }
                platforms.forEach { name ->
                    FilterChip(platform == name, { platform = name.takeIf { platform != name } }, { Text(name) })
                }
                tags.forEach { name ->
                    FilterChip(tag == name, { tag = name.takeIf { tag != name } }, { Text("#$name") })
                }
            }
            if (items.isEmpty()) {
                EmptyState(Icons.Outlined.VideoLibrary, stringResource(R.string.library_empty))
            } else {
                LazyVerticalGrid(
                    columns = if (grid) GridCells.Adaptive(164.dp) else GridCells.Fixed(1),
                    contentPadding = PaddingValues(16.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    items(items, key = { it.id }) { item ->
                        val mark = (item.id in selected).takeIf { selecting }
                        val onClick = { if (selecting) toggle(item.id) else onOpenItem(item.id) }
                        val onLongClick = { if (selecting) toggle(item.id) else startSelecting(item.id) }
                        if (grid) {
                            GridEntry(item, mark, onClick, onLongClick, !deleting)
                        } else {
                            ListEntry(item, mark, onClick, onLongClick, !deleting)
                        }
                    }
                }
            }
        }
    }

    pendingDelete?.let { doomed ->
        ConfirmDialog(
            title = stringResource(R.string.delete_item_title),
            text = stringResource(if (doomed.size == 1) R.string.delete_item_text else R.string.delete_selected_text),
            confirm = stringResource(R.string.delete),
            onConfirm = {
                deleting = true
                actions.run {
                    // Once confirmed, leaving the screen does not stop halfway.
                    withContext(NonCancellable) {
                        val failed = mutableSetOf<Long>()
                        var failure: Exception? = null
                        try {
                            doomed.forEach { item ->
                                try {
                                    services.deleteFromDevice(item)
                                } catch (error: Exception) {
                                    failed += item.id
                                    if (failure == null) failure = error
                                }
                            }
                            selected = failed
                            selecting = failed.isNotEmpty()
                            failure?.let { throw it }
                        } finally {
                            deleting = false
                        }
                    }
                }
            },
            onDismiss = { pendingDelete = null },
        ) {
            Text(
                pluralStringResource(R.plurals.items_selected, doomed.size, doomed.size),
                style = MaterialTheme.typography.titleSmall,
            )
        }
    }

    if (newCollection) {
        var name by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { newCollection = false },
            shape = MaterialTheme.shapes.extraLarge,
            title = { Text(stringResource(R.string.new_collection)) },
            text = {
                OutlinedTextField(
                    name,
                    { name = it.take(60) },
                    label = { Text(stringResource(R.string.name)) },
                    singleLine = true,
                    shape = MaterialTheme.shapes.medium,
                )
            },
            confirmButton = {
                TextButton(
                    enabled = name.isNotBlank(),
                    onClick = {
                        newCollection = false
                        actions.run { services.library.createCollection(name.trim()) }
                    },
                ) { Text(stringResource(R.string.save)) }
            },
            dismissButton = { TextButton(onClick = { newCollection = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

@Composable
private fun details(item: MediaItem): String = listOfNotNull(
    formatBytes(item.size),
    item.platform,
).joinToString(" · ")

/** Border of a card: highlighted while it is part of the selection. */
@Composable
private fun entryBorder(mark: Boolean?) =
    if (mark == true) MaterialTheme.colorScheme.primary else MaterialTheme.extras.cardBorder

@Composable
private fun SelectionMark(checked: Boolean, onClick: () -> Unit, enabled: Boolean, modifier: Modifier = Modifier) {
    IconToggleButton(checked = checked, onCheckedChange = { onClick() }, enabled = enabled, modifier = modifier) {
        Icon(
            if (checked) Icons.Filled.CheckCircle else Icons.Outlined.RadioButtonUnchecked,
            contentDescription = stringResource(R.string.select_items),
            tint = if (checked) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(26.dp).background(MaterialTheme.colorScheme.surface, CircleShape),
        )
    }
}

/** [mark] is null outside selection, otherwise whether this entry is selected. */
@Composable
private fun GridEntry(item: MediaItem, mark: Boolean?, onClick: () -> Unit, onSelect: () -> Unit, enabled: Boolean) {
    SurfaceCard(
        modifier = Modifier.semantics { if (mark != null) selected = mark },
        shape = MaterialTheme.shapes.medium,
        borderColor = entryBorder(mark),
        contentPadding = PaddingValues(0.dp),
        onClick = onClick,
        onLongClick = onSelect,
    ) {
        Thumbnail(
            model = item.thumbnailPath,
            modifier = Modifier.fillMaxWidth().aspectRatio(16f / 9f),
            kind = item.kind,
            shape = RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp),
            duration = item.durationSeconds?.let(::formatDuration),
            scrim = true,
            overlay = {
                SelectionMark(mark == true, onSelect, enabled, Modifier.align(Alignment.TopStart))
                if (item.favorite) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(6.dp)
                            .size(26.dp)
                            .clip(CircleShape)
                            .background(Color.Black.copy(alpha = 0.6f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            Icons.Filled.Favorite,
                            contentDescription = stringResource(R.string.favorite),
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(15.dp),
                        )
                    }
                }
            },
        )
        Column(
            modifier = Modifier.padding(start = 10.dp, end = 10.dp, bottom = 10.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Text(
                item.title,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
            )
            Hint(details(item))
        }
    }
}

@Composable
private fun ListEntry(item: MediaItem, mark: Boolean?, onClick: () -> Unit, onSelect: () -> Unit, enabled: Boolean) {
    SurfaceCard(
        modifier = Modifier.semantics { if (mark != null) selected = mark },
        shape = MaterialTheme.shapes.medium,
        borderColor = entryBorder(mark),
        contentPadding = PaddingValues(10.dp),
        onClick = onClick,
        onLongClick = onSelect,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Thumbnail(
                model = item.thumbnailPath,
                modifier = Modifier.size(width = 120.dp, height = 68.dp),
                kind = item.kind,
                duration = item.durationSeconds?.let(::formatDuration),
                scrim = true,
            )
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    item.title,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                Hint(details(item))
            }
            if (item.favorite) {
                Icon(
                    Icons.Filled.Favorite,
                    contentDescription = stringResource(R.string.favorite),
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(18.dp),
                )
            }
            SelectionMark(mark == true, onSelect, enabled)
        }
    }
}
