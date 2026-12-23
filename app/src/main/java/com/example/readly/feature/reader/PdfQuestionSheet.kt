package com.example.readly.feature.reader

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf

import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.example.readly.R
import com.example.readly.domain.pdf.PdfDocumentText

private const val PREVIEW_CHUNK_CHARS = 4_096

@Composable
internal fun PdfQuestionScreen(
    controller: PdfQuestionController,
    documentTitle: String,
    role: String,
    roleName: String,
    roleReady: Boolean,
    roleError: Boolean,
    onSettings: () -> Unit,
    onDismiss: () -> Unit,
) {
    val document = controller.document
    val ready = document as? PdfDocumentText.Ready
    val state = controller.state
    val focus = LocalFocusManager.current
    var preview by rememberSaveable { mutableStateOf(false) }
    val answer = state.answer
    PdfAiPage(documentTitle, stringResource(if (answer == null) R.string.pdf_ask_title else R.string.chat_answer_caption),
        state.sending, onDismiss) {
        if (answer != null) {
            LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                item { Text(state.question, style = MaterialTheme.typography.titleMedium) }
                item { Text(answer, style = MaterialTheme.typography.bodyLarge) }
                item {
                    TextButton(onClick = { controller.edit("") }) { Text(stringResource(R.string.pdf_brief_free_question)) }
                }
            }
            return@PdfAiPage
        }
        Column(
            Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (ready == null) {
                if (document == PdfDocumentText.TooLarge) {
                    Text(stringResource(R.string.pdf_ask_too_large), style = MaterialTheme.typography.bodyMedium)
                }
                return@Column
            }
            LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                item {
                    val label = if (roleReady) stringResource(R.string.pdf_brief_active_role, roleName)
                    else stringResource(if (roleError) R.string.pdf_brief_disk_error else R.string.pdf_ask_loading_role)
                    Text(label, style = MaterialTheme.typography.bodySmall)
                }
                item {
                    Text(
                        stringResource(if (role.isBlank()) R.string.pdf_ask_send_note else R.string.pdf_ask_send_with_role),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (ready.pages.size != ready.pageCount) {
                    item {
                        Text(
                            stringResource(R.string.pdf_ask_text_pages, ready.pages.size, ready.pageCount),
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                item {
                    OutlinedTextField(
                        value = state.question,
                        onValueChange = controller::edit,
                        label = { Text(stringResource(R.string.chat_question_hint)) },
                        enabled = !state.sending,
                        minLines = 2,
                        maxLines = 5,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                state.message?.let { message ->
                    item {
                        Text(stringResource(message), style = MaterialTheme.typography.bodyMedium)
                        if (message in setOf(R.string.chat_key_missing, R.string.ai_rejected, R.string.ai_storage_error)) {
                            TextButton(onClick = onSettings) { Text(stringResource(R.string.ai_settings)) }
                        }
                    }
                }

                item {
                    TextButton(onClick = { preview = !preview }) {
                        Text(stringResource(if (preview) R.string.pdf_ask_preview_hide else R.string.chat_preview_toggle))
                    }
                }
                if (preview) {
                    if (role.isNotBlank()) item { Text(role, style = MaterialTheme.typography.bodyMedium) }
                    pdfTextPreview(ready)
                }
            }
            if (state.sending) LinearProgressIndicator(Modifier.fillMaxWidth())
            Row(Modifier.fillMaxWidth(), Arrangement.End, Alignment.CenterVertically) {
                if (state.sending) {
                    Text(stringResource(R.string.chat_sending), Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                    TextButton(onClick = controller::cancel) { Text(stringResource(R.string.chat_cancel)) }
                } else {
                    Button(onClick = {
                        focus.clearFocus()
                        preview = false
                        controller.send(role)
                    }, enabled = roleReady && state.question.isNotBlank()) { Text(stringResource(R.string.chat_send)) }
                }
            }
        }
    }
}

internal fun LazyListScope.pdfTextPreview(document: PdfDocumentText.Ready) {
    document.pages.forEach { page ->
        item { Text(stringResource(R.string.pdf_outline_page, page.number), style = MaterialTheme.typography.titleSmall) }
        items((page.text.length - 1) / PREVIEW_CHUNK_CHARS + 1) { chunk ->
            val offset = chunk * PREVIEW_CHUNK_CHARS
            val start = previewBoundary(page.text, offset)
            val end = previewBoundary(page.text, minOf(page.text.length, offset + PREVIEW_CHUNK_CHARS))
            Text(page.text.substring(start, end), style = MaterialTheme.typography.bodyMedium)
        }
    }
}

private fun previewBoundary(text: String, index: Int): Int =
    if (index in 1 until text.length && text[index].isLowSurrogate() && text[index - 1].isHighSurrogate()) index - 1 else index
