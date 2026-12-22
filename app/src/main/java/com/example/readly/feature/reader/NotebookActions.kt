package com.example.readly.feature.reader

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.example.readly.R
import com.example.readly.domain.infotheque.*
import com.example.readly.ui.theme.ReaderPalette


@Composable
internal fun NotebookActions(model: AnswerNotebook, palette: ReaderPalette) {
    val ink = palette.ink
    val result = model.saved
    val choices = model.choices
    var name by remember(model.choices) { mutableStateOf("") }
    var person by remember(model.choices) { mutableStateOf(true) }
    Column(Modifier.fillMaxWidth().padding(top = 8.dp)) {
        if (model.error) Text(stringResource(R.string.chat_info_error), color = ink)
        when {
            model.busy -> LinearProgressIndicator(color = palette.accent, trackColor = ink.copy(alpha = .12f))
            result != null -> {
                val label = when (result.change) {
                    Change.Create -> stringResource(R.string.chat_info_added, model.title)
                    Change.Append -> stringResource(R.string.chat_info_appended, model.title)
                    else -> stringResource(R.string.chat_info_duplicate)
                }
                Text(label, color = ink, style = MaterialTheme.typography.bodyMedium)
                if (result.entryId != null) TextButton(model::undo) {
                    Text(stringResource(R.string.chat_info_undo), color = palette.accent)
                }
            }
            choices != null -> {
                Row {
                    val colors = FilterChipDefaults.filterChipColors(labelColor = ink, selectedLabelColor = ink,
                        selectedContainerColor = palette.accent.copy(alpha = .18f))
                    FilterChip(person, { person = true }, { Text(stringResource(R.string.chat_info_person)) }, colors = colors)
                    Spacer(Modifier.width(8.dp))
                    FilterChip(!person, { person = false }, { Text(stringResource(R.string.chat_info_place)) }, colors = colors)
                }
                OutlinedTextField(name, { name = it.take(100) }, Modifier.fillMaxWidth(), singleLine = true,
                    label = { Text(stringResource(R.string.chat_info_name), color = ink) },
                    colors = OutlinedTextFieldDefaults.colors(focusedTextColor = ink, unfocusedTextColor = ink,
                        cursorColor = palette.accent, focusedBorderColor = palette.accent, unfocusedBorderColor = ink.copy(alpha = .5f)))
                Row {
                    TextButton({ model.save(ManualTarget.New(if (person) "person" else "place", name)) }, enabled = name.isNotBlank()) {
                        Text(stringResource(R.string.chat_info_save), color = if (name.isBlank()) ink.copy(alpha = .4f) else palette.accent)
                    }
                    TextButton(model::dismiss) { Text(stringResource(R.string.info_cancel), color = ink) }
                }
                if (choices.isNotEmpty()) Text(stringResource(R.string.chat_info_existing), color = ink)
                choices.forEach { card ->
                    val type = stringResource(if (card.kind == "person") R.string.chat_info_person else R.string.chat_info_place)
                    TextButton({ model.save(ManualTarget.Existing(card.id)) }) {
                        Text(listOf(card.name, type, card.identity).filter(String::isNotBlank).joinToString(" · "), color = ink)
                    }
                }
            }
            model.canSave -> TextButton(model::choose) { Text(stringResource(R.string.chat_info_save), color = palette.accent) }
        }
    }
}
