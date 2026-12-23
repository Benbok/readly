package com.example.readly.feature.library

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.readly.R
import com.example.readly.data.library.CatalogItem
import com.example.readly.data.library.ShelfNameError
import com.example.readly.data.library.ShelfScope
import com.example.readly.data.library.ShelfValidationException
import com.example.readly.data.library.UserShelf
import com.example.readly.data.library.UserShelfState
import com.example.readly.data.library.searchCatalog

@Composable
internal fun LibrarySearchField(
    value: String,
    placeholderRes: Int,
    onValueChange: (String) -> Unit,
    onClear: () -> Unit,
    onSearch: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    TextField(
        value = value,
        onValueChange = onValueChange,
        placeholder = {
            Text(
                stringResource(placeholderRes),
                color = scheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        },
        modifier = modifier,
        shape = MaterialTheme.shapes.extraLarge,
        singleLine = true,
        leadingIcon = {
            Icon(
                painterResource(R.drawable.ic_search),
                contentDescription = null,
                tint = scheme.onSurfaceVariant,
            )
        },
        trailingIcon = {
            if (value.isNotEmpty()) {
                IconButton(onClick = onClear) {
                    Icon(
                        painterResource(R.drawable.ic_close),
                        stringResource(R.string.library_search_clear),
                        tint = scheme.onSurfaceVariant,
                    )
                }
            }
        },
        colors = TextFieldDefaults.colors(
            focusedContainerColor = scheme.surfaceContainerHigh,
            unfocusedContainerColor = scheme.surfaceContainerHigh,
            disabledContainerColor = scheme.surfaceContainerHigh,
            focusedIndicatorColor = Color.Transparent,
            unfocusedIndicatorColor = Color.Transparent,
            disabledIndicatorColor = Color.Transparent,
        ),
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { onSearch() }),
    )
}

@Composable
internal fun MyShelvesBlock(
    scope: ShelfScope,
    shelves: List<UserShelf>,
    shelfCounts: Map<String, Int>,
    unassignedCount: Int,
    modifier: Modifier = Modifier,
    onOpenShelf: (UserShelf) -> Unit,
    onOpenUnassigned: () -> Unit,
    onCreateShelf: () -> Unit,
    onRenameShelf: (UserShelf) -> Unit,
    onDeleteShelf: (UserShelf) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    Column(modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().padding(bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                stringResource(R.string.library_my_shelves),
                Modifier.semantics { heading() },
                style = MaterialTheme.typography.titleMedium,
                color = scheme.onBackground,
            )
            if (shelves.isNotEmpty()) {
                Text(
                    shelves.size.toString(),
                    style = MaterialTheme.typography.bodySmall,
                    color = scheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.weight(1f))
            if (shelves.isNotEmpty()) {
                TextButton(
                    onClick = onCreateShelf,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                ) {
                    Icon(
                        painterResource(R.drawable.ic_plus),
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(stringResource(R.string.library_shelf_new))
                }
            }
        }
        Column(
            Modifier.fillMaxWidth()
                .clip(MaterialTheme.shapes.large)
                .background(scheme.surfaceContainerLow),
        ) {
            if (shelves.isEmpty()) {
                val hintRes = if (scope == ShelfScope.COMICS_MANGA) {
                    R.string.library_shelf_create_hint_comics
                } else {
                    R.string.library_shelf_create_hint
                }
                Row(
                    Modifier.fillMaxWidth()
                        .heightIn(min = 64.dp)
                        .clickable(role = Role.Button, onClick = onCreateShelf)
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    ShelfIconBadge(R.drawable.ic_library_folder)
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            stringResource(R.string.library_shelf_new),
                            style = MaterialTheme.typography.titleMedium,
                            color = scheme.onSurface,
                        )
                        Text(
                            stringResource(hintRes),
                            style = MaterialTheme.typography.bodyMedium,
                            color = scheme.onSurfaceVariant,
                        )
                    }
                    Icon(
                        painterResource(R.drawable.ic_plus),
                        contentDescription = null,
                        tint = scheme.primary,
                    )
                }
            } else {
                shelves.forEachIndexed { index, shelf ->
                    if (index > 0) {
                        HorizontalDivider(
                            Modifier.padding(start = 68.dp, end = 16.dp),
                            color = scheme.outlineVariant.copy(alpha = 0.55f),
                        )
                    }
                    ShelfRowItem(
                        name = shelf.name,
                        count = shelfCounts[shelf.id] ?: 0,
                        onClick = { onOpenShelf(shelf) },
                        onRename = { onRenameShelf(shelf) },
                        onDelete = { onDeleteShelf(shelf) },
                    )
                }
                if (unassignedCount > 0) {
                    HorizontalDivider(
                        Modifier.padding(start = 68.dp, end = 16.dp),
                        color = scheme.outlineVariant.copy(alpha = 0.55f),
                    )
                    UnassignedShelfRow(
                        count = unassignedCount,
                        onClick = onOpenUnassigned,
                    )
                }
            }
        }
    }
}

@Composable
private fun ShelfIconBadge(iconRes: Int) {
    val scheme = MaterialTheme.colorScheme
    Box(
        Modifier.size(40.dp)
            .clip(MaterialTheme.shapes.medium)
            .background(scheme.surfaceContainerHigh),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            painterResource(iconRes),
            contentDescription = null,
            modifier = Modifier.size(20.dp),
            tint = scheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun ShelfRowItem(
    name: String,
    count: Int,
    onClick: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    var menuOpen by remember(name) { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth()
            .heightIn(min = 56.dp)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(start = 16.dp, top = 8.dp, bottom = 8.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        ShelfIconBadge(R.drawable.ic_library_folder)
        Text(
            name,
            Modifier.weight(1f),
            style = MaterialTheme.typography.titleMedium,
            color = scheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            count.toString(),
            style = MaterialTheme.typography.bodyMedium,
            color = scheme.onSurfaceVariant,
        )
        Box {
            IconButton(onClick = { menuOpen = true }) {
                Icon(
                    painterResource(R.drawable.ic_book_more),
                    contentDescription = stringResource(R.string.library_shelf_actions, name),
                    tint = scheme.onSurfaceVariant,
                )
            }
            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.library_shelf_rename)) },
                    onClick = { menuOpen = false; onRename() },
                )
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.library_shelf_delete)) },
                    onClick = { menuOpen = false; onDelete() },
                )
            }
        }
    }
}

@Composable
private fun UnassignedShelfRow(count: Int, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth()
            .heightIn(min = 56.dp)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        ShelfIconBadge(R.drawable.ic_library_file)
        Text(
            stringResource(R.string.library_shelf_unassigned),
            Modifier.weight(1f),
            style = MaterialTheme.typography.bodyLarge,
            color = scheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            count.toString(),
            style = MaterialTheme.typography.bodyMedium,
            color = scheme.onSurfaceVariant,
        )
        Icon(
            painterResource(R.drawable.ic_profile_chevron),
            contentDescription = null,
            tint = scheme.onSurfaceVariant,
        )
    }
}

private val ShelfNameError.messageRes: Int
    get() = when (this) {
        ShelfNameError.EMPTY -> R.string.library_shelf_error_empty
        ShelfNameError.TOO_LONG -> R.string.library_shelf_error_too_long
        ShelfNameError.DUPLICATE -> R.string.library_shelf_error_duplicate
    }

@Composable
internal fun ShelfNameDialog(
    scope: ShelfScope,
    shelfState: UserShelfState,
    initialName: String = "",
    excludeShelfId: String? = null,
    isRename: Boolean,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    var name by rememberSaveable(excludeShelfId, isRename) { mutableStateOf(initialName) }
    var errorRes by rememberSaveable(excludeShelfId, isRename) { mutableStateOf<Int?>(null) }

    val submit = {
        try {
            val valid = shelfState.validateName(scope, name, excludeShelfId)
            errorRes = null
            onConfirm(valid)
        } catch (ex: ShelfValidationException) {
            errorRes = ex.reason.messageRes
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(stringResource(if (isRename) R.string.library_shelf_rename_title else R.string.library_shelf_create_title))
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = {
                        name = it
                        if (errorRes != null) errorRes = null
                    },
                    label = { Text(stringResource(R.string.library_shelf_name_label)) },
                    singleLine = true,
                    isError = errorRes != null,
                    supportingText = errorRes?.let { res -> { Text(stringResource(res)) } },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { submit() }),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.book_delete_cancel))
            }
        },
        confirmButton = {
            TextButton(onClick = submit) {
                Text(stringResource(if (isRename) R.string.save else R.string.library_shelf_create_action))
            }
        },
    )
}

@Composable
internal fun DeleteShelfDialog(
    shelf: UserShelf,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.library_shelf_delete_title)) },
        text = { Text(stringResource(R.string.library_shelf_delete_details, shelf.name)) },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.book_delete_cancel))
            }
        },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text(stringResource(R.string.book_delete), color = scheme.error)
            }
        },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AssignShelfSheet(
    itemTitle: String,
    currentShelfId: String?,
    shelves: List<UserShelf>,
    shelfCounts: Map<String, Int>,
    onDismiss: () -> Unit,
    onSelectShelf: (String?) -> Unit,
    onCreateAndAssign: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = scheme.surfaceContainerLow,
        contentColor = scheme.onSurface,
    ) {
        Column(Modifier.fillMaxWidth().padding(bottom = 24.dp)) {
            Column(Modifier.padding(horizontal = 20.dp).padding(bottom = 12.dp)) {
                Text(
                    stringResource(R.string.library_shelf_assign),
                    style = MaterialTheme.typography.titleLarge,
                )
                Text(
                    itemTitle,
                    style = MaterialTheme.typography.bodyMedium,
                    color = scheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            RadioShelfOptionRow(
                label = stringResource(R.string.library_shelf_unassigned),
                count = null,
                selected = currentShelfId == null,
                onClick = { onSelectShelf(null) },
            )
            shelves.forEach { shelf ->
                RadioShelfOptionRow(
                    label = shelf.name,
                    count = shelfCounts[shelf.id] ?: 0,
                    selected = currentShelfId == shelf.id,
                    onClick = { onSelectShelf(shelf.id) },
                )
            }
            HorizontalDivider(
                Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
                color = scheme.outlineVariant.copy(alpha = 0.55f),
            )
            Row(
                Modifier.fillMaxWidth()
                    .heightIn(min = 56.dp)
                    .clickable(role = Role.Button, onClick = onCreateAndAssign)
                    .padding(horizontal = 20.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Icon(
                    painterResource(R.drawable.ic_plus),
                    contentDescription = null,
                    tint = scheme.primary,
                )
                Text(
                    stringResource(R.string.library_shelf_new),
                    style = MaterialTheme.typography.titleMedium,
                    color = scheme.primary,
                )
            }
        }
    }
}

@Composable
private fun RadioShelfOptionRow(
    label: String,
    count: Int?,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth()
            .heightIn(min = 52.dp)
            .clickable(role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        RadioButton(selected = selected, onClick = onClick)
        Text(
            label,
            Modifier.weight(1f),
            style = MaterialTheme.typography.bodyLarge,
            color = scheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (count != null) {
            Text(
                count.toString(),
                style = MaterialTheme.typography.bodySmall,
                color = scheme.onSurfaceVariant,
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AddItemsToShelfSheet(
    targetShelf: UserShelf,
    allSectionItems: List<CatalogItem>,
    shelfState: UserShelfState,
    onDismiss: () -> Unit,
    onAddSelected: (List<String>) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val focus = LocalFocusManager.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var query by rememberSaveable(targetShelf.id) { mutableStateOf("") }
    var selected by remember(targetShelf.id) { mutableStateOf(emptySet<String>()) }

    val candidates = remember(allSectionItems, shelfState, targetShelf.id) {
        allSectionItems.filter { shelfState.shelfFor(it.itemKey, targetShelf.scope)?.id != targetShelf.id }
    }
    val filtered = remember(candidates, query) {
        if (query.isBlank()) candidates else candidates.searchCatalog(query)
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = scheme.surfaceContainerLow,
        contentColor = scheme.onSurface,
    ) {
        Column(
            Modifier.fillMaxWidth().heightIn(max = 560.dp).padding(bottom = 16.dp),
        ) {
            Text(
                stringResource(R.string.library_shelf_add_title, targetShelf.name),
                Modifier.padding(horizontal = 20.dp).padding(bottom = 12.dp),
                style = MaterialTheme.typography.titleLarge,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (candidates.isEmpty()) {
                Text(
                    stringResource(R.string.library_shelf_add_empty),
                    Modifier.padding(horizontal = 20.dp, vertical = 24.dp),
                    style = MaterialTheme.typography.bodyMedium,
                    color = scheme.onSurfaceVariant,
                )
            } else {
                LibrarySearchField(
                    value = query,
                    placeholderRes = R.string.library_shelf_search,
                    onValueChange = { query = it },
                    onClear = { query = ""; focus.clearFocus() },
                    onSearch = { focus.clearFocus() },
                    modifier = Modifier.fillMaxWidth()
                        .padding(horizontal = 20.dp)
                        .padding(bottom = 8.dp),
                )
                if (filtered.isEmpty()) {
                    Text(
                        stringResource(R.string.library_search_empty),
                        Modifier.padding(horizontal = 20.dp, vertical = 20.dp),
                        style = MaterialTheme.typography.bodyMedium,
                        color = scheme.onSurfaceVariant,
                    )
                } else {
                    LazyColumn(Modifier.weight(1f, fill = false)) {
                        items(filtered, key = { it.itemKey }) { item ->
                            val isChecked = item.itemKey in selected
                            val currentShelf = shelfState.shelfFor(item.itemKey, targetShelf.scope)
                            val toggle = {
                                selected = if (isChecked) selected - item.itemKey else selected + item.itemKey
                            }
                            Row(
                                Modifier.fillMaxWidth()
                                    .heightIn(min = 56.dp)
                                    .clickable(role = Role.Checkbox, onClick = toggle)
                                    .padding(horizontal = 16.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Checkbox(checked = isChecked, onCheckedChange = { toggle() })
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text(
                                        item.title,
                                        style = MaterialTheme.typography.bodyLarge,
                                        color = scheme.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    val subtitle = buildList {
                                        if (item.author.isNotBlank()) add(item.author)
                                        if (currentShelf != null) {
                                            add(stringResource(R.string.library_shelf_on_shelf, currentShelf.name))
                                        }
                                    }.joinToString(" · ")
                                    if (subtitle.isNotEmpty()) {
                                        Text(
                                            subtitle,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = scheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(top = 12.dp),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(onClick = onDismiss) {
                        Text(stringResource(R.string.book_delete_cancel))
                    }
                    Spacer(Modifier.width(8.dp))
                    Button(
                        onClick = { onAddSelected(selected.toList()) },
                        enabled = selected.isNotEmpty(),
                    ) {
                        Text(
                            if (selected.isEmpty()) stringResource(R.string.library_shelf_add_items)
                            else stringResource(R.string.library_shelf_add_items_count, selected.size),
                        )
                    }
                }
            }
        }
    }
}
