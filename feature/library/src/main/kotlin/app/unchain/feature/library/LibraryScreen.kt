package app.unchain.feature.library

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Sort
import androidx.compose.material.icons.automirrored.outlined.ViewList
import androidx.compose.material.icons.outlined.CreateNewFolder
import androidx.compose.material.icons.outlined.FileDownload
import androidx.compose.material.icons.outlined.Favorite
import androidx.compose.material.icons.outlined.GridView
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.VideoLibrary
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.unchain.core.model.LibraryQuery
import app.unchain.core.model.LibrarySort
import app.unchain.core.model.MediaItem
import app.unchain.core.model.MediaKind
import app.unchain.core.model.UploadFilter
import app.unchain.core.ui.EmptyState
import app.unchain.core.ui.Hint
import app.unchain.core.ui.LocalServices
import app.unchain.core.ui.R
import app.unchain.core.ui.Screen
import app.unchain.core.ui.Thumbnail
import app.unchain.core.ui.formatBytes
import app.unchain.core.ui.formatDuration
import app.unchain.core.ui.rememberActions
import kotlinx.coroutines.Dispatchers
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

    Screen(
        title = stringResource(R.string.nav_library),
        actions = {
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
                        DropdownMenuItem(text = { Text(stringResource(sortLabel(it))) }, onClick = { sort = it; sorting = false })
                    }
                }
            }
            Box {
                var menu by remember { mutableStateOf(false) }
                IconButton(onClick = { menu = true }) {
                    Icon(Icons.Outlined.MoreVert, contentDescription = stringResource(R.string.more))
                }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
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
    ) { modifier ->
        Column(modifier) {
            OutlinedTextField(
                value = text,
                onValueChange = { text = it },
                label = { Text(stringResource(R.string.search)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            )
            Row(
                Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                FilterChip(kind == MediaKind.VIDEO, { kind = MediaKind.VIDEO.takeIf { kind != it } }, { Text(stringResource(R.string.videos)) })
                FilterChip(kind == MediaKind.AUDIO, { kind = MediaKind.AUDIO.takeIf { kind != it } }, { Text(stringResource(R.string.audio)) })
                FilterChip(favorites, { favorites = !favorites }, { Text(stringResource(R.string.favorites)) })
                FilterChip(
                    upload == UploadFilter.UPLOADED,
                    { upload = if (upload == UploadFilter.UPLOADED) UploadFilter.ANY else UploadFilter.UPLOADED },
                    { Text(stringResource(R.string.uploaded)) },
                )
                FilterChip(
                    upload == UploadFilter.NOT_UPLOADED,
                    { upload = if (upload == UploadFilter.NOT_UPLOADED) UploadFilter.ANY else UploadFilter.NOT_UPLOADED },
                    { Text(stringResource(R.string.not_uploaded)) },
                )
                collections.forEach { entry ->
                    FilterChip(
                        collection == entry.id,
                        { collection = entry.id.takeIf { collection != entry.id } },
                        { Text("${entry.name} (${entry.itemCount})") },
                    )
                }
                platforms.forEach { name -> FilterChip(platform == name, { platform = name.takeIf { platform != name } }, { Text(name) }) }
                tags.forEach { name -> FilterChip(tag == name, { tag = name.takeIf { tag != name } }, { Text("#$name") }) }
            }
            if (items.isEmpty()) {
                EmptyState(Icons.Outlined.VideoLibrary, stringResource(R.string.library_empty))
            } else {
                LazyVerticalGrid(
                    columns = if (grid) GridCells.Adaptive(160.dp) else GridCells.Fixed(1),
                    contentPadding = PaddingValues(16.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    items(items, key = { it.id }) { item ->
                        if (grid) GridEntry(item) { onOpenItem(item.id) } else ListEntry(item) { onOpenItem(item.id) }
                    }
                }
            }
        }
    }

    if (newCollection) {
        var name by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { newCollection = false },
            title = { Text(stringResource(R.string.new_collection)) },
            text = { OutlinedTextField(name, { name = it.take(60) }, label = { Text(stringResource(R.string.name)) }, singleLine = true) },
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
    item.durationSeconds?.let { formatDuration(it) },
    formatBytes(item.size),
    item.platform,
).joinToString(" · ")

@Composable
private fun GridEntry(item: MediaItem, onClick: () -> Unit) {
    Column(Modifier.clickable(onClick = onClick), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Box {
            Thumbnail(item.thumbnailPath, Modifier.fillMaxWidth().aspectRatio(16f / 9f), item.kind)
            if (item.favorite) {
                Icon(
                    Icons.Outlined.Favorite,
                    contentDescription = stringResource(R.string.favorite),
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.align(Alignment.TopEnd).padding(6.dp).size(18.dp),
                )
            }
        }
        Text(item.title, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
        Hint(details(item))
    }
}

@Composable
private fun ListEntry(item: MediaItem, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Thumbnail(item.thumbnailPath, Modifier.size(width = 112.dp, height = 63.dp), item.kind)
        Column(Modifier.weight(1f)) {
            Text(item.title, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Hint(details(item))
        }
    }
}
