package com.example.readly.feature.reader

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.readly.R
import com.example.readly.domain.bookchat.TextPosition
import com.example.readly.domain.infotheque.InfothequeCard
import com.example.readly.domain.infotheque.Origin
import com.example.readly.ui.theme.ReaderPalette

@Composable
internal fun InfothequeSheet(
    vm: InfothequeViewModel,
    palette: ReaderPalette,
    paragraph: (TextPosition) -> Int,
    retry: () -> Unit,
    close: () -> Unit,
) {
    val ui = vm.ui
    val list = rememberLazyListState()
    val detail = ui.detail
    BackHandler(detail != null) { vm.select(null) }
    CompositionLocalProvider(LocalContentColor provides palette.ink) {
        Column(Modifier.fillMaxWidth().fillMaxHeight(.9f)) {
            Row(
                Modifier.fillMaxWidth().padding(start = if (detail != null) 8.dp else 20.dp, end = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (detail != null) HeaderIcon(R.drawable.ic_arrow_back, R.string.back, palette) { vm.select(null) }
                Text(
                    stringResource(R.string.info_title),
                    Modifier.weight(1f).padding(start = if (detail != null) 4.dp else 0.dp, end = 4.dp),
                    style = MaterialTheme.typography.titleLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                HeaderIcon(R.drawable.ic_close, R.string.info_close, palette, close)
            }
            if (detail != null) {
                Detail(detail, palette, paragraph)
            } else {
                LazyColumn(
                    state = list,
                    contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = 28.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    when (ui.status) {
                        InfoStatus.Loading -> item { Text(stringResource(R.string.info_loading)) }
                        InfoStatus.Error, InfoStatus.Unavailable -> item {
                            Text(stringResource(if (ui.status == InfoStatus.Error) R.string.info_error else R.string.info_unavailable))
                            TextButton(onClick = retry) { Text(stringResource(R.string.info_retry), color = palette.accent) }
                        }
                        InfoStatus.Ready -> {
                            item { Text(stringResource(R.string.info_limit), style = MaterialTheme.typography.bodySmall) }
                            if (ui.cards.isEmpty()) item { Text(stringResource(R.string.info_empty)) }
                            else {
                                item {
                                    OutlinedTextField(ui.query, vm::search, Modifier.fillMaxWidth(), singleLine = true,
                                        placeholder = { Text(stringResource(R.string.info_search), color = palette.ink.copy(alpha = .65f)) },
                                        colors = OutlinedTextFieldDefaults.colors(focusedTextColor = palette.ink,
                                            unfocusedTextColor = palette.ink, cursorColor = palette.accent,
                                            focusedBorderColor = palette.accent, unfocusedBorderColor = palette.ink.copy(alpha = .5f)))
                                }
                                if (ui.results.isEmpty()) item { Text(stringResource(R.string.info_no_results)) }
                                for ((kind, label) in listOf("person" to R.string.info_people, "place" to R.string.info_places)) {
                                    val rows = ui.results.filter { it.kind == kind }
                                    if (rows.isEmpty()) continue
                                    item { Text(stringResource(label), color = palette.accent, style = MaterialTheme.typography.titleMedium) }
                                    items(rows, key = { it.id }) { card ->
                                        Column(Modifier.fillMaxWidth().clickable { vm.select(card.id) }.padding(vertical = 8.dp)) {
                                            Heading(card, palette)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun HeaderIcon(icon: Int, label: Int, palette: ReaderPalette, click: () -> Unit) {
    IconButton(onClick = click) {
        Icon(painterResource(icon), stringResource(label), tint = palette.ink)
    }
}


@Composable
private fun Heading(card: InfothequeCard, palette: ReaderPalette) {
    Text(card.name, style = MaterialTheme.typography.titleMedium)
    if (card.identity.isNotBlank()) Text(card.identity, color = palette.ink.copy(alpha = .72f))
}

@Composable
private fun Detail(card: InfothequeCard, palette: ReaderPalette, paragraph: (TextPosition) -> Int) {
    val sections = card.entries.sortedBy { it.through }.groupBy {
        when {
            it.origin == Origin.Manual -> R.string.info_saved
            it.section == "events" -> R.string.info_events
            it.section == "aliases" -> R.string.info_aliases
            it.section == "relations" -> R.string.info_relations
            else -> R.string.info_profile
        }
    }
    LazyColumn(
        contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item { Heading(card, palette) }
        sections.forEach { (title, entries) ->
            item { Text(stringResource(title), style = MaterialTheme.typography.titleMedium, color = palette.accent) }
            items(entries, key = { it.id }) { entry ->
                val moment = stringResource(R.string.info_moment, paragraph(entry.through), entry.through.offset)
                if (entry.status == "suspicion") Text(stringResource(R.string.info_suspicion, moment),
                    color = palette.accent, fontWeight = FontWeight.Bold)
                else Text(moment, style = MaterialTheme.typography.bodySmall)
                (entry.alias ?: entry.related)?.let { Text(it, fontWeight = FontWeight.Medium) }
                Text(entry.text)
            }
        }
    }
}
