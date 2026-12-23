package com.example.readly.feature.reader

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.readly.R
import com.example.readly.data.ai.PdfJsonIssue
import com.example.readly.domain.pdf.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date
import kotlin.time.Duration.Companion.seconds

private sealed interface BriefScreen {
    data object Home : BriefScreen
    data object Roles : BriefScreen
    data class Prepare(val template: PdfBriefTemplate) : BriefScreen
    data class Read(val brief: SavedPdfBrief) : BriefScreen
}

@Composable
internal fun PdfBriefScreen(
    controller: PdfBriefController,
    documentTitle: String,
    document: PdfDocumentText?,
    onQuestion: () -> Unit,
    onPage: (Int) -> Unit,
    onSettings: () -> Unit,
    onDismiss: () -> Unit,
) {
    var rolesOpen by rememberSaveable { mutableStateOf(false) }
    var prepareId by rememberSaveable { mutableStateOf<String?>(null) }
    var readId by rememberSaveable { mutableStateOf<String?>(null) }
    var savedTab by rememberSaveable { mutableStateOf(controller.saved.isNotEmpty()) }
    var explicitTab by rememberSaveable { mutableStateOf(false) }
    var roleEditor by remember { mutableStateOf(false) }
    var editingRole by remember { mutableStateOf<PdfBriefRole?>(null) }
    var editingLocalRole by remember { mutableStateOf(false) }
    var templateEditor by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<PdfBriefTemplate?>(null) }
    val ready = document as? PdfDocumentText.Ready
    val current = when {
        rolesOpen -> BriefScreen.Roles
        prepareId != null -> (controller.templates.firstOrNull { it.id == prepareId }
            ?: controller.saved.firstOrNull { it.recordId == readId && it.template.id == prepareId }?.template)
            ?.let { BriefScreen.Prepare(it) }
        readId != null -> controller.saved.firstOrNull { it.recordId == readId }?.let { BriefScreen.Read(it) }
        else -> BriefScreen.Home
    } ?: BriefScreen.Home
    fun prepare(template: PdfBriefTemplate) {
        controller.prepare()
        prepareId = template.id
    }
    fun back() {
        if (current == BriefScreen.Home) { onDismiss(); return }
        controller.close()
        rolesOpen = false
        if (prepareId != null) prepareId = null else readId = null
    }
    LaunchedEffect(controller.saved.isNotEmpty()) {
        if (!explicitTab) savedTab = controller.saved.isNotEmpty()
    }
    LaunchedEffect(controller.latest) {
        controller.latest?.let {
            savedTab = true
            explicitTab = true
            readId = it.recordId
            prepareId = null
            controller.prepare()
        }
    }
    val title = when (current) {
        BriefScreen.Home -> stringResource(R.string.pdf_briefs_title)
        BriefScreen.Roles -> stringResource(R.string.pdf_brief_role)
        is BriefScreen.Prepare -> current.template.title
        is BriefScreen.Read -> controller.savedTitle(current.brief)
    }
    PdfAiPage(documentTitle, title, controller.sending, ::back) {
        Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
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
                            items(controller.saved, key = { it.recordId }) { brief ->
                                OutlinedCard(onClick = { readId = brief.recordId }, modifier = Modifier.fillMaxWidth()) {
                                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                        Text(controller.savedTitle(brief), style = MaterialTheme.typography.titleMedium)
                                        BriefNote(briefDate(brief.updatedAt))
                                        if (brief.hasOmissions) BriefNote(stringResource(R.string.pdf_brief_partial_title))
                                        if (!brief.matchesVersion(controller.currentTemplate(brief), controller.role)) {
                                            BriefNote(stringResource(R.string.pdf_brief_old_settings))
                                        }
                                    }
                                }
                            }
                        } else {
                            item {
                                OutlinedCard(onClick = { controller.prepare(); rolesOpen = true }, enabled = controller.canGenerate,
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
                                val previous = controller.savedFor(template)
                                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                    OutlinedCard(onClick = {
                                        if (previous == null) prepare(template) else readId = previous.recordId
                                    }, modifier = Modifier.weight(1f)) {
                                        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                            Text(template.title, style = MaterialTheme.typography.titleMedium)
                                            if (previous != null) BriefNote(briefDate(previous.updatedAt))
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
                                enabled, { controller.selectRole(null) { rolesOpen = false } })
                        }
                        items(controller.roles, key = { it.id }) { role ->
                            RoleRow(role.title, role.instruction, controller.selectedRoleId == role.id, enabled,
                                { controller.selectRole(role.id) { rolesOpen = false } }, {
                                    controller.prepare(); editingRole = role; editingLocalRole = false; roleEditor = true
                                })
                        }
                    }
                }
                is BriefScreen.Prepare -> {
                    var preview by rememberSaveable(current.template.id) { mutableStateOf(false) }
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
                            controller.jsonDiagnostic?.let { diag ->
                                val kind = stringResource(when (diag.issue) {
                                    PdfJsonIssue.NotString -> R.string.pdf_ai_json_kind_not_string
                                    PdfJsonIssue.Fence -> R.string.pdf_ai_json_kind_fence
                                    PdfJsonIssue.Array -> R.string.pdf_ai_json_kind_array
                                    PdfJsonIssue.QuotedString -> R.string.pdf_ai_json_kind_quoted
                                    PdfJsonIssue.TruncatedSyntax -> R.string.pdf_ai_json_kind_truncated
                                    PdfJsonIssue.Syntax -> R.string.pdf_ai_json_kind_syntax
                                })
                                val info = if (diag.offset != null) {
                                    stringResource(R.string.pdf_ai_json_diag_offset, diag.chars, kind, diag.offset)
                                } else {
                                    stringResource(R.string.pdf_ai_json_diag, diag.chars, kind)
                                }
                                BriefNote(info)
                            }
                            controller.tokenUsage?.let { usage ->
                                val detail = when {
                                    usage.completionTokens != null && usage.maxTokens != null && (usage.reasoningTokens ?: 0) > 0 ->
                                        stringResource(R.string.pdf_ai_truncated_usage_reasoning, usage.promptTokens ?: 0,
                                            usage.completionTokens, usage.maxTokens, usage.reasoningTokens ?: 0)
                                    usage.completionTokens != null && usage.maxTokens != null ->
                                        stringResource(R.string.pdf_ai_truncated_usage, usage.promptTokens ?: 0,
                                            usage.completionTokens, usage.maxTokens)
                                    usage.promptTokens != null ->
                                        stringResource(R.string.pdf_ai_truncated_usage_prompt, usage.promptTokens)
                                    else -> null
                                }
                                if (detail != null) BriefNote(detail)
                            }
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
                    } else {
                        val compact = controller.message == R.string.pdf_ai_truncated ||
                            controller.message == R.string.pdf_brief_invalid_sources
                        Button(onClick = { if (ready != null) controller.generate(current.template, ready, compact) },
                            enabled = ready != null && controller.canGenerate && !controller.busy, modifier = Modifier.align(Alignment.End)) {
                            Text(stringResource(if (compact) R.string.pdf_brief_generate_compact else R.string.pdf_brief_generate))
                        }
                    }
                }
                is BriefScreen.Read -> {
                    val brief = current.brief
                    val template = controller.currentTemplate(brief)
                    val roleLabel = when {
                        brief.role.isBlank() -> null
                        else -> controller.roles.firstOrNull { it.instruction == brief.role }?.title
                            ?: stringResource(R.string.pdf_brief_role_local)
                    }
                    BriefReadContent(
                        brief = brief,
                        title = controller.savedTitle(brief),
                        roleLabel = roleLabel,
                        outdated = !brief.matchesVersion(template, controller.role),
                        actionEnabled = controller.canGenerate && !controller.busy && ready != null,
                        onPage = onPage,
                        onAction = { prepare(template) },
                        modifier = Modifier.weight(1f),
                    )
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
            if (editingLocalRole && instruction.isBlank()) BriefNote(stringResource(R.string.pdf_brief_empty_role_hint))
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
private fun BriefReadContent(
    brief: SavedPdfBrief,
    title: String,
    roleLabel: String?,
    outdated: Boolean,
    actionEnabled: Boolean,
    onPage: (Int) -> Unit,
    onAction: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val isPartial = brief.hasOmissions
    val sections = brief.content.sections
    val showAnchors = sections.size >= 4
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var collapsedIndices by rememberSaveable(brief.recordId) { mutableStateOf(intArrayOf()) }
    var copied by remember(brief.recordId) { mutableStateOf(false) }
    LaunchedEffect(copied) {
        if (copied) {
            delay(2.seconds)
            copied = false
        }
    }
    val dateText = briefDate(brief.updatedAt)
    val firstSectionListIndex = 1 + (if (isPartial) 1 else 0) + (if (showAnchors) 1 else 0)

    Column(modifier.fillMaxWidth()) {
        Box(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            contentAlignment = Alignment.TopCenter,
        ) {
            LazyColumn(
                state = listState,
                modifier = Modifier.widthIn(max = 640.dp).fillMaxSize(),
                contentPadding = PaddingValues(bottom = 12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (isPartial) {
                    item(key = "partial-banner") {
                        Surface(
                            color = MaterialTheme.colorScheme.secondaryContainer,
                            shape = RoundedCornerShape(16.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Text(
                                    stringResource(R.string.pdf_brief_partial_title),
                                    style = MaterialTheme.typography.titleMedium,
                                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                                )
                                Text(
                                    stringResource(R.string.pdf_brief_partial_note),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                                )
                            }
                        }
                    }
                }
                item(key = "meta") {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                            itemVerticalAlignment = Alignment.CenterVertically,
                        ) {
                            BriefNote(dateText)
                            if (roleLabel != null) {
                                BriefNote("•")
                                BriefNote(roleLabel)
                            }
                        }
                        BriefNote(stringResource(R.string.pdf_brief_saved_note))
                        if (outdated) BriefNote(stringResource(R.string.pdf_brief_old_settings))
                    }
                }
                if (showAnchors) {
                    item(key = "anchors") {
                        LazyRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            itemsIndexed(sections, key = { index, _ -> "anchor-$index" }) { index, section ->
                                Surface(
                                    onClick = {
                                        if (index in collapsedIndices) {
                                            collapsedIndices = collapsedIndices.filterNot { it == index }.toIntArray()
                                        }
                                        scope.launch { listState.animateScrollToItem(firstSectionListIndex + index) }
                                    },
                                    shape = RoundedCornerShape(8.dp),
                                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                ) {
                                    Text(
                                        text = section.title,
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.widthIn(max = 220.dp).padding(horizontal = 12.dp, vertical = 8.dp),
                                    )
                                }
                            }
                        }
                    }
                }
                itemsIndexed(sections, key = { index, _ -> "section-$index" }) { index, section ->
                    val expanded = index !in collapsedIndices
                    BriefSectionCard(
                        section = section,
                        expanded = expanded,
                        onToggle = {
                            collapsedIndices = if (expanded) {
                                collapsedIndices + index
                            } else {
                                collapsedIndices.filterNot { it == index }.toIntArray()
                            }
                        },
                        onPage = onPage,
                    )
                }
                item(key = "limitations") {
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        shape = RoundedCornerShape(16.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                stringResource(R.string.pdf_brief_limits),
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            BriefNote(stringResource(R.string.pdf_brief_visual_note))
                            if (brief.content.limitations.isNotBlank()) {
                                Text(
                                    brief.content.limitations,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            Row(
                modifier = Modifier.widthIn(max = 640.dp).fillMaxWidth().padding(top = 8.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(onClick = {
                    val text = formatBriefPlainText(context, brief.copy(template = brief.template.copy(title = title)))
                    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                    if (clipboard != null) {
                        clipboard.setPrimaryClip(ClipData.newPlainText(title, text))
                        copied = true
                    }
                }) {
                    Text(stringResource(if (copied) R.string.pdf_brief_copied else R.string.pdf_brief_copy))
                }
                FilledTonalButton(
                    onClick = onAction,
                    enabled = actionEnabled,
                ) {
                    Text(stringResource(if (outdated) R.string.pdf_brief_run_current else R.string.pdf_brief_update))
                }
            }
        }
    }
}

@Composable
private fun BriefSectionCard(
    section: PdfBriefSection,
    expanded: Boolean,
    onToggle: () -> Unit,
    onPage: (Int) -> Unit,
) {
    val chevronRotation by animateFloatAsState(if (expanded) 90f else 0f, label = "section-chevron")
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .clickable(role = Role.Button, onClick = onToggle)
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = section.title,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = pluralStringResource(R.plurals.pdf_brief_points_count, section.points.size, section.points.size),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Icon(
                    painter = painterResource(R.drawable.ic_profile_chevron),
                    contentDescription = stringResource(
                        if (expanded) R.string.pdf_brief_section_collapse else R.string.pdf_brief_section_expand,
                    ),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp).rotate(chevronRotation),
                )
            }
            AnimatedVisibility(visible = expanded) {
                Column(Modifier.fillMaxWidth()) {
                    HorizontalDivider(
                        color = MaterialTheme.colorScheme.outlineVariant,
                        modifier = Modifier.padding(horizontal = 16.dp),
                    )
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        section.points.forEachIndexed { index, point ->
                            if (index > 0) {
                                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                            }
                            BriefPointRow(point = point, onPage = onPage)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun BriefPointRow(
    point: PdfBriefPoint,
    onPage: (Int) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Text(
            text = "•",
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Column(modifier = Modifier.weight(1f)) {
            SelectionContainer {
                Text(
                    text = formatBriefPointText(point.text),
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
            if (point.pages.isNotEmpty()) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(0.dp),
                ) {
                    point.pages.forEach { page ->
                        Box(
                            modifier = Modifier
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .clip(RoundedCornerShape(50))
                                .clickable(role = Role.Button) { onPage(page - 1) },
                            contentAlignment = Alignment.Center,
                        ) {
                            Surface(
                                shape = RoundedCornerShape(50),
                                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                            ) {
                                Text(
                                    text = stringResource(R.string.pdf_outline_page, page),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun formatBriefPointText(text: String): AnnotatedString {
    val leadEnd = findLeadInEnd(text) ?: return AnnotatedString(text)
    return buildAnnotatedString {
        append(text)
        addStyle(SpanStyle(fontWeight = FontWeight.Medium), start = 0, end = leadEnd)
    }
}

private fun findLeadInEnd(text: String): Int? {
    val limit = minOf(text.length, 80)
    for (i in 2 until limit) {
        val c = text[i]
        if (c == '\n' || ((c == '.' || c == '?' || c == '!') && i + 1 < text.length && text[i + 1].isWhitespace())) {
            return null
        }
        if (c == ':' && i + 1 < text.length && text[i + 1].isWhitespace()) {
            return i + 1
        }
        if ((c == '—' || c == '–') && text[i - 1].isWhitespace() && i + 1 < text.length && text[i + 1].isWhitespace()) {
            return i - 1
        }
    }
    return null
}

private fun formatBriefPlainText(context: Context, brief: SavedPdfBrief): String = buildString {
    appendLine(brief.template.title)
    if (brief.hasOmissions) appendLine(context.getString(R.string.pdf_brief_partial_title))
    for (section in brief.content.sections) {
        appendLine()
        appendLine(section.title)
        for (point in section.points) {
            append("• ")
            append(point.text)
            if (point.pages.isNotEmpty()) {
                val pages = point.pages.joinToString(", ") { context.getString(R.string.pdf_outline_page, it) }
                append(" (").append(pages).append(')')
            }
            appendLine()
        }
    }
    if (brief.content.limitations.isNotBlank()) {
        appendLine()
        appendLine(context.getString(R.string.pdf_brief_limits))
        appendLine(brief.content.limitations)
    }
}.trimEnd()

@Composable
private fun BriefNote(text: String) = Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

@Composable
private fun briefDate(timestamp: Long): String = remember(timestamp) { DateFormat.getDateInstance().format(Date(timestamp)) }
