package com.example.readly.feature.reader

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource

import androidx.compose.ui.unit.dp
import com.example.readly.R
import com.example.readly.ui.theme.ReaderPalette

internal enum class BookChatPhase { Idle, Searching, Waiting }

internal data class BookChatUi(
    val boundary: String? = null,
    val question: String = "",
    val quote: String? = null,
    val previewExpanded: Boolean = false,
    val preview: BookChatPreview? = null,
    val phase: BookChatPhase = BookChatPhase.Idle,
    val message: Int? = null,
    val needsKey: Boolean = false,
    val indexPreparing: Boolean = false,
    val exchange: BookChatExchange? = null,
)

internal data class BookChatPreview(val question: String, val fragments: List<String>)

/** Один самостоятельный ответ на один вопрос. Предыдущий ответ не показывается как контекст. */
internal data class BookChatExchange(val question: String, val answer: String)

/**
 * Содержимое шторки «Вопрос по книге» в палитре читалки.
 *
 * Компонент только отображает [BookChatUi] и передаёт действия наверх: сеть здесь не используется.
 * Основное действие — одна кнопка «Отправить». Предпросмотр необязателен и раскрывается локально.
 * Формат — вопрос и самостоятельный развёрнутый ответ; история чата и ссылки на источники не выводятся.
 */
@Composable
internal fun BookChatSheet(
    state: BookChatUi,
    palette: ReaderPalette,
    onQuestion: (String) -> Unit,
    onTogglePreview: () -> Unit,
    onSend: () -> Unit,
    onCancel: () -> Unit,
    onProfile: () -> Unit,
    session: BookChatController? = null,
) {
    val ink = palette.ink
    val preview = state.preview
    val busy = state.phase != BookChatPhase.Idle
    val canSend = state.boundary != null && !busy && !state.indexPreparing &&
        state.quote != null

    Column(
        Modifier.fillMaxWidth()
            .padding(start = 20.dp, end = 20.dp, top = 2.dp, bottom = 24.dp),
    ) {
        Text(
            stringResource(R.string.chat_title),
            style = MaterialTheme.typography.titleLarge,
            color = ink,
        )
        Spacer(Modifier.height(4.dp))
        Text(stringResource(R.string.chat_spoiler_free), style = MaterialTheme.typography.labelMedium, color = ink)
        state.boundary?.let {
            Text(stringResource(R.string.chat_boundary, it), style = MaterialTheme.typography.bodySmall,
                color = ink.copy(alpha = 0.66f))
        }
        Spacer(Modifier.height(12.dp))

        Column(
            Modifier.fillMaxWidth()
                .weight(1f, fill = false)
                .verticalScroll(rememberScrollState()),
        ) {
            OutlinedTextField(
                value = state.question,
                onValueChange = onQuestion,
                modifier = Modifier.fillMaxWidth(),
                enabled = !busy,
                label = { Text(stringResource(R.string.chat_question_hint)) },
                minLines = 2,
                maxLines = 5,
                shape = MaterialTheme.shapes.small,
                colors = OutlinedTextFieldDefaults.colors(
                    focusedTextColor = ink,
                    unfocusedTextColor = ink,
                    disabledTextColor = ink.copy(alpha = 0.62f),
                    focusedContainerColor = Color.Transparent,
                    unfocusedContainerColor = Color.Transparent,
                    disabledContainerColor = Color.Transparent,
                    cursorColor = ink,
                    focusedBorderColor = palette.accent,
                    unfocusedBorderColor = ink.copy(alpha = 0.40f),
                    disabledBorderColor = ink.copy(alpha = 0.20f),
                    focusedLabelColor = palette.accent,
                    unfocusedLabelColor = ink.copy(alpha = 0.62f),
                    disabledLabelColor = ink.copy(alpha = 0.38f),
                ),
            )

            val quote = state.quote
            if (quote != null) {
                Spacer(Modifier.height(12.dp))
                ChatQuoteDraft(quote, palette)
            }

            if (state.previewExpanded && preview != null) {
                Spacer(Modifier.height(16.dp))
                ChatPreview(preview, palette)
            }

            state.message?.let { message ->
                Spacer(Modifier.height(12.dp))
                ChatNotice(stringResource(message), palette)
            }

            if (state.indexPreparing) {
                Spacer(Modifier.height(12.dp))
                ChatNotice(stringResource(R.string.chat_index_preparing), palette)
            }

            if (state.needsKey) {
                Spacer(Modifier.height(12.dp))
                ChatKeyNotice(palette, onProfile)
            }

            Spacer(Modifier.height(16.dp))

            if (busy) {
                Row(
                    Modifier.padding(bottom = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        color = palette.accent,
                        strokeWidth = 2.dp,
                    )
                    Text(
                        stringResource(if (state.phase == BookChatPhase.Searching) R.string.chat_searching else R.string.chat_sending),
                        style = MaterialTheme.typography.bodySmall,
                        color = ink.copy(alpha = 0.68f),
                    )
                }
            }

            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Button(
                    onClick = onSend,
                    enabled = canSend && session?.notebook?.busy != true,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = palette.accent,
                        contentColor = palette.background,
                        disabledContainerColor = ink.copy(alpha = 0.12f),
                        disabledContentColor = ink.copy(alpha = 0.38f),
                    ),
                ) {
                    Text(stringResource(R.string.chat_send))
                }
                TextButton(onClick = onTogglePreview, enabled = !busy && state.boundary != null) {
                    Text(
                        stringResource(R.string.chat_preview_toggle),
                        color = if (busy) ink.copy(alpha = 0.38f) else ink,
                        style = MaterialTheme.typography.labelMedium,
                    )
                }
                if (busy) {
                    TextButton(onClick = onCancel) {
                        Text(stringResource(R.string.chat_cancel), color = ink)
                    }
                }
            }
            Spacer(Modifier.height(4.dp))
            Text(
                stringResource(R.string.chat_send_note),
                style = MaterialTheme.typography.bodySmall,
                color = ink.copy(alpha = 0.68f),
            )
            state.exchange?.let { exchange ->
                Spacer(Modifier.height(20.dp))
                ChatExchangeBlock(exchange, palette)
                if (state.quote != null) session?.notebook?.let { NotebookActions(it, palette) }
            }
        }
    }
}

@Composable
private fun ChatExchangeBlock(
    exchange: BookChatExchange,
    palette: ReaderPalette,
) {
    val ink = palette.ink
    Column(
        Modifier.fillMaxWidth()
            .clip(MaterialTheme.shapes.large)
            .background(ink.copy(alpha = 0.05f))
            .padding(14.dp),
    ) {
        Text(
            stringResource(R.string.chat_question_caption),
            style = MaterialTheme.typography.labelMedium,
            color = ink.copy(alpha = 0.62f),
        )
        Spacer(Modifier.height(4.dp))
        Text(exchange.question, style = MaterialTheme.typography.bodyMedium, color = ink)
        Spacer(Modifier.height(14.dp))
        Text(
            stringResource(R.string.chat_answer_caption),
            style = MaterialTheme.typography.labelMedium,
            color = ink.copy(alpha = 0.62f),
        )
        Spacer(Modifier.height(4.dp))
        Text(exchange.answer, style = MaterialTheme.typography.bodyLarge, color = ink)
    }
}

@Composable
private fun ChatQuoteDraft(
    quote: String,
    palette: ReaderPalette,
) {
    val ink = palette.ink
    val accent = palette.accent
    Column(Modifier.fillMaxWidth()) {
        Text(
            stringResource(R.string.chat_quote_title),
            style = MaterialTheme.typography.labelMedium,
            color = ink.copy(alpha = 0.62f),
        )
        Spacer(Modifier.height(4.dp))
        Text(
            quote,
            Modifier.fillMaxWidth()
                .clip(MaterialTheme.shapes.medium)
                .background(accent.copy(alpha = 0.12f))
                .padding(12.dp),
            style = MaterialTheme.typography.bodyLarge,
            color = ink,
        )

    }
}

@Composable
private fun ChatPreview(preview: BookChatPreview, palette: ReaderPalette) {
    val ink = palette.ink
    Column(Modifier.fillMaxWidth()) {
        Text(
            stringResource(R.string.chat_preview_title),
            style = MaterialTheme.typography.labelLarge,
            color = ink,
        )
        Spacer(Modifier.height(6.dp))
        Column(
            Modifier.fillMaxWidth()
                .clip(MaterialTheme.shapes.large)
                .background(ink.copy(alpha = 0.05f))
                .padding(12.dp),
        ) {
            Text(
                stringResource(R.string.chat_preview_question),
                style = MaterialTheme.typography.labelMedium,
                color = ink.copy(alpha = 0.62f),
            )
            Spacer(Modifier.height(2.dp))
            Text(
                preview.question,
                style = MaterialTheme.typography.bodyLarge,
                color = ink,
            )
            if (preview.fragments.isEmpty()) {
                Spacer(Modifier.height(10.dp))
                Text(
                    stringResource(R.string.chat_no_context),
                    style = MaterialTheme.typography.bodyMedium,
                    color = ink,
                )
            } else {
                Spacer(Modifier.height(10.dp))
                Text(
                    stringResource(R.string.chat_preview_fragments),
                    style = MaterialTheme.typography.labelMedium,
                    color = ink.copy(alpha = 0.62f),
                )
                Spacer(Modifier.height(4.dp))
                LazyColumn(Modifier.heightIn(max = 220.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(preview.fragments) { fragment ->
                        Text(fragment, style = MaterialTheme.typography.bodyMedium, color = ink)
                    }
                }
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(
            stringResource(R.string.chat_preview_note),
            style = MaterialTheme.typography.bodySmall,
            color = ink.copy(alpha = 0.68f),
        )
    }
}

@Composable
private fun ChatNotice(text: String, palette: ReaderPalette) {
    Text(
        text,
        Modifier.fillMaxWidth()
            .clip(MaterialTheme.shapes.medium)
            .background(palette.ink.copy(alpha = 0.06f))
            .padding(12.dp),
        style = MaterialTheme.typography.bodyMedium,
        color = palette.ink,
    )
}

@Composable
private fun ChatKeyNotice(palette: ReaderPalette, onProfile: () -> Unit) {
    val ink = palette.ink
    val accent = palette.accent
    Column(
        Modifier.fillMaxWidth()
            .clip(MaterialTheme.shapes.large)
            .background(ink.copy(alpha = 0.06f))
            .padding(12.dp),
    ) {
        Text(
            stringResource(R.string.chat_key_missing),
            style = MaterialTheme.typography.bodyMedium,
            color = ink,
        )
        Spacer(Modifier.height(8.dp))
        FilledTonalButton(
            onClick = onProfile,
            colors = ButtonDefaults.filledTonalButtonColors(
                containerColor = accent.copy(alpha = 0.16f),
                contentColor = accent,
            ),
        ) {
            Text(stringResource(R.string.chat_profile))
        }
    }
}
