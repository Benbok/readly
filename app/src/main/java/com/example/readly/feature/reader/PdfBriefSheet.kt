package com.example.readly.feature.reader

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.readly.R
import com.example.readly.domain.pdf.*
import java.text.DateFormat
import java.util.Date

private sealed interface BriefScreen {
    data object Home : BriefScreen
    data object Roles : BriefScreen
    data class Prepare(val template: PdfBriefTemplate) : BriefScreen
    data class Read(val brief: SavedPdfBrief) : BriefScreen
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PdfBriefSheet(
    controller: PdfBriefController,
    document: PdfDocumentText?,
    onQuestion: () -> Unit,
    onPage: (Int) -> Unit,
    onSettings: () -> Unit,
    onDismiss: () -> Unit,
) {
    var screen by remember { mutableStateOf<BriefScreen>(BriefScreen.Home) }
    var savedTab by remember { mutableStateOf(controller.saved.isNotEmpty()) }
    var explicitTab by remember { mutableStateOf(false) }
    var roleEditor by remember { mutableStateOf(false) }
    var editingRole by remember { mutableStateOf<PdfBriefRole?>(null) }
    var editingLocalRole by remember { mutableStateOf(false) }
    var templateEditor by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<PdfBriefTemplate?>(null) }
    val ready = document as? PdfDocumentText.Ready
    val current = screen
    fun prepare(template: PdfBriefTemplate) {
        controller.prepare()
        screen = BriefScreen.Prepare(template)
    }
    fun back() {
        controller.close()
        screen = BriefScreen.Home
    }
    LaunchedEffect(controller.saved.isNotEmpty()) {
        if (!explicitTab) savedTab = controller.saved.isNotEmpty()
    }
    LaunchedEffect(controller.latest) {
        controller.latest?.let {
            savedTab = true
            explicitTab = true
            screen = BriefScreen.Read(it)
        }
    }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Column(
            Modifier.fillMaxWidth().fillMaxHeight(0.88f).imePadding().padding(horizontal = 20.dp).padding(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (current != BriefScreen.Home) {
                    IconButton(onClick = ::back) {
                        Icon(painterResource(R.drawable.ic_arrow_back), stringResource(R.string.back))
                    }
                }
                Text(
                    when (current) {
                        BriefScreen.Home -> stringResource(R.string.pdf_briefs_title)
                        BriefScreen.Roles -> stringResource(R.string.pdf_brief_role)
                        is BriefScreen.Prepare -> current.template.title
                        is BriefScreen.Read -> current.brief.template.title
                    }, style = MaterialTheme.typography.titleLarge, maxLines = 2, overflow = TextOverflow.Ellipsis,
                )
            }
            when (current) {
                BriefScreen.Home -> {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(savedTab, { explicitTab = true; savedTab = true }, { Text(stringResource(R.string.pdf_brief_saved)) })
                        FilterChip(!savedTab, { explicitTab = true; savedTab = false }, { Text(stringResource(R.string.pdf_brief_templates)) })
                    }
                    LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (controller.loadError) item { BriefNote(stringResource(R.string.pdf_brief_disk_error)) }
                        if (savedTab) {
                            if (controller.saved.isEmpty()) item { BriefNote(stringResource(R.string.pdf_brief_empty)) }
                            items(controller.saved, key = { it.template.id }) { brief ->
                                OutlinedCard(onClick = { screen = BriefScreen.Read(brief) }, modifier = Modifier.fillMaxWidth()) {
                                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                        Text(brief.template.title, style = MaterialTheme.typography.titleMedium)
                                        BriefNote(briefDate(brief.createdAt))
                                    }
                                }
                            }
                        } else {
                            item {
                                OutlinedCard(onClick = { controller.prepare(); screen = BriefScreen.Roles }, enabled = controller.canGenerate,
                                    modifier = Modifier.fillMaxWidth()) {
                                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                        Text(stringResource(R.string.pdf_brief_role), style = MaterialTheme.typography.titleMedium)
                                        Text(controller.selectedRole?.title ?: controller.role.ifEmpty { stringResource(R.string.pdf_brief_role_default) },
                                            style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                    }
                                }
                            }
                            item {
                                OutlinedButton(onClick = { controller.prepare(); editing = null; templateEditor = true }, enabled = controller.canGenerate) {
                                    Icon(painterResource(R.drawable.ic_plus), null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(8.dp))
                                    Text(stringResource(R.string.pdf_brief_new_template))
                                }
                            }
                            items(controller.templates, key = { it.id }) { template ->
                                val previous = controller.saved.firstOrNull { it.template.id == template.id }
                                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                    OutlinedCard(onClick = {
                                        if (previous == null) prepare(template) else screen = BriefScreen.Read(previous)
                                    }, modifier = Modifier.weight(1f)) {
                                        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                            Text(template.title, style = MaterialTheme.typography.titleMedium)
                                            if (previous != null) BriefNote(briefDate(previous.createdAt))
                                        }
                                    }
                                    TextButton(onClick = {
                                        controller.prepare(); editing = template; templateEditor = true
                                    }, enabled = controller.canGenerate) {
                                        Text(stringResource(R.string.pdf_brief_edit))
                                    }
                                }
                            }
                        }
                    }
                    TextButton(onClick = onQuestion, enabled = ready != null) { Text(stringResource(R.string.pdf_brief_free_question)) }
                }
                BriefScreen.Roles -> {
                    val localRole = controller.selectedRole == null && controller.role.isNotBlank()
                    val enabled = controller.canGenerate && !controller.busy
                    BriefNote(stringResource(R.string.pdf_brief_roles_scope))
                    OutlinedButton(onClick = {
                        controller.prepare(); editingRole = null; editingLocalRole = false; roleEditor = true
                    }, enabled = enabled) {
                        Icon(painterResource(R.drawable.ic_plus), null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.pdf_brief_role_new))
                    }
                    LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        controller.message?.let { message ->
                            if (!roleEditor) item { Text(stringResource(message), color = MaterialTheme.colorScheme.error) }
                        }
                        if (localRole) item {
                            RoleRow(stringResource(R.string.pdf_brief_role_local), controller.role, true, enabled, {}, {
                                controller.prepare(); editingRole = null; editingLocalRole = true; roleEditor = true
                            })
                        }
                        item {
                            RoleRow(stringResource(R.string.pdf_brief_role_none), "", !localRole && controller.selectedRoleId == null,
                                enabled, { controller.selectRole(null) { screen = BriefScreen.Home } })
                        }
                        items(controller.roles, key = { it.id }) { role ->
                            RoleRow(role.title, role.instruction, controller.selectedRoleId == role.id, enabled,
                                { controller.selectRole(role.id) { screen = BriefScreen.Home } }, {
                                    controller.prepare(); editingRole = role; editingLocalRole = false; roleEditor = true
                                })
                        }
                    }
                }
                is BriefScreen.Prepare -> {
                    var preview by remember(current.template) { mutableStateOf(false) }
                    LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        controller.selectedRole?.let { role -> item { BriefNote(stringResource(R.string.pdf_brief_active_role, role.title)) } }
                        item { BriefNote(stringResource(R.string.pdf_brief_send_note)) }
                        item { BriefNote(stringResource(R.string.pdf_brief_visual_note)) }
                        if (ready == null) item { BriefNote(stringResource(if (document == PdfDocumentText.TooLarge)
                            R.string.pdf_ask_too_large else R.string.pdf_brief_not_ready)) }
                        if (ready != null && ready.pages.size != ready.pageCount) item {
                            BriefNote(stringResource(R.string.pdf_ask_text_pages, ready.pages.size, ready.pageCount))
                        }
                        controller.message?.let { message -> item {
                            Text(stringResource(message), color = MaterialTheme.colorScheme.error)
                            if (message in listOf(R.string.chat_key_missing, R.string.ai_rejected, R.string.ai_storage_error)) {
                                TextButton(onClick = onSettings) { Text(stringResource(R.string.ai_settings)) }
                            }
                        } }
                        item { TextButton(onClick = { preview = !preview }) {
                            Text(stringResource(if (preview) R.string.pdf_ask_preview_hide else R.string.chat_preview_toggle))
                        } }
                        if (preview) {
                            item {
                                Text(stringResource(R.string.pdf_brief_role), style = MaterialTheme.typography.titleSmall)
                                BriefNote(controller.role.ifEmpty { stringResource(R.string.pdf_brief_role_default) })
                            }
                            item {
                                Text(stringResource(R.string.pdf_brief_prompt_input), style = MaterialTheme.typography.titleSmall)
                                BriefNote(current.template.instruction)
                            }
                            if (ready != null) pdfTextPreview(ready)
                        }
                    }
                    if (controller.sending) {
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text(stringResource(R.string.chat_sending), Modifier.weight(1f))
                            TextButton(onClick = controller::cancel) { Text(stringResource(R.string.chat_cancel)) }
                        }
                    } else Button(onClick = { if (ready != null) controller.generate(current.template, ready) },
                        enabled = ready != null && controller.canGenerate && !controller.busy, modifier = Modifier.align(Alignment.End)) {
                        Text(stringResource(R.string.pdf_brief_generate))
                    }
                }
                is BriefScreen.Read -> {
                    val brief = current.brief
                    val template = controller.templates.firstOrNull { it.id == brief.template.id } ?: brief.template
                    LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        item { BriefNote(briefDate(brief.createdAt)); BriefNote(stringResource(R.string.pdf_brief_saved_note)) }
                        if (template != brief.template || controller.role != brief.role) item { BriefNote(stringResource(R.string.pdf_brief_old_settings)) }
                        brief.content.sections.forEach { section ->
                            item { Text(section.title, style = MaterialTheme.typography.titleMedium) }
                            items(section.points) { point ->
                                Column {
                                    Text(point.text, style = MaterialTheme.typography.bodyLarge)
                                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                        point.pages.forEach { page ->
                                            TextButton(onClick = { onPage(page - 1) }) { Text(stringResource(R.string.pdf_outline_page, page)) }
                                        }
                                    }
                                }
                            }
                        }
                        item {
                            Text(stringResource(R.string.pdf_brief_limits), style = MaterialTheme.typography.titleMedium)
                            BriefNote(stringResource(R.string.pdf_brief_visual_note))
                            if (brief.content.limitations.isNotBlank()) BriefNote(brief.content.limitations)
                        }
                    }
                    TextButton(onClick = { prepare(template) }, modifier = Modifier.align(Alignment.End), enabled = controller.canGenerate) {
                        Text(stringResource(R.string.pdf_brief_update))
                    }
                }
            }
        }
    }
    if (roleEditor) {
        var title by remember { mutableStateOf(editingRole?.title.orEmpty()) }
        var instruction by remember { mutableStateOf(if (editingLocalRole) controller.role else editingRole?.instruction.orEmpty()) }
        BriefEditor(controller, if (editingLocalRole || editingRole != null) R.string.pdf_brief_role_edit else R.string.pdf_brief_role_new,
            { roleEditor = false; controller.prepare() }, editingLocalRole || (title.isNotBlank() && instruction.isNotBlank()), {
                if (editingLocalRole) controller.saveRole(instruction) { roleEditor = false }
                else controller.saveNamedRole(editingRole, title, instruction) { roleEditor = false }
            }) {
            BriefNote(stringResource(R.string.pdf_brief_role_hint))
            if (!editingLocalRole) OutlinedTextField(title, { title = it.take(PDF_ROLE_TITLE_LIMIT) }, Modifier.fillMaxWidth(),
                label = { Text(stringResource(R.string.pdf_brief_role_name)) }, singleLine = true)
            OutlinedTextField(instruction, { instruction = it.take(PDF_ROLE_LIMIT) }, Modifier.fillMaxWidth(),
                label = { Text(stringResource(R.string.pdf_brief_role_instruction)) }, minLines = 2, maxLines = 6)
        }
    }
    if (templateEditor) {
        var title by remember { mutableStateOf(editing?.title.orEmpty()) }
        var prompt by remember { mutableStateOf(editing?.instruction.orEmpty()) }
        BriefEditor(controller, if (editing == null) R.string.pdf_brief_new_template else R.string.pdf_brief_edit_template,
            { templateEditor = false }, title.isNotBlank() && prompt.isNotBlank(), {
                controller.saveTemplate(editing, title, prompt) { templateEditor = false }
            }) {
            OutlinedTextField(title, { title = it.take(PDF_TEMPLATE_TITLE_LIMIT) }, Modifier.fillMaxWidth(),
                label = { Text(stringResource(R.string.pdf_brief_title_input)) }, singleLine = true)
            OutlinedTextField(prompt, { prompt = it.take(PDF_TEMPLATE_PROMPT_LIMIT) }, Modifier.fillMaxWidth(),
                label = { Text(stringResource(R.string.pdf_brief_prompt_input)) }, minLines = 3, maxLines = 7)
        }
    }
}

@Composable
private fun RoleRow(title: String, instruction: String, selected: Boolean, enabled: Boolean,
                    onSelect: () -> Unit, onEdit: (() -> Unit)? = null) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        OutlinedCard(onClick = onSelect, enabled = enabled && !selected, modifier = Modifier.weight(1f)) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                if (selected) Text(stringResource(R.string.pdf_brief_role_selected), style = MaterialTheme.typography.labelMedium)
                if (instruction.isNotBlank()) Text(instruction, style = MaterialTheme.typography.bodySmall,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
        onEdit?.let { TextButton(onClick = it, enabled = enabled) { Text(stringResource(R.string.pdf_brief_edit)) } }
    }
}

@Composable
private fun BriefEditor(controller: PdfBriefController, title: Int, close: () -> Unit, valid: Boolean,
                        save: () -> Unit, fields: @Composable () -> Unit) {
    AlertDialog(onDismissRequest = { if (!controller.busy) close() }, title = { Text(stringResource(title)) }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            fields()
            controller.message?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
        }
    }, confirmButton = {
        TextButton(onClick = save, enabled = valid && !controller.busy) { Text(stringResource(R.string.save)) }
    }, dismissButton = {
        TextButton(onClick = close, enabled = !controller.busy) { Text(stringResource(R.string.chat_cancel)) }
    })
}

@Composable
private fun BriefNote(text: String) = Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

@Composable
private fun briefDate(timestamp: Long): String = remember(timestamp) { DateFormat.getDateInstance().format(Date(timestamp)) }
