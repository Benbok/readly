package com.example.readly.feature.reader

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.example.readly.R
import com.example.readly.data.ai.DeepSeekClient
import com.example.readly.data.ai.DeepSeekKeyStore
import com.example.readly.data.ai.PdfBriefResult
import com.example.readly.data.pdf.PdfBriefStore
import com.example.readly.domain.pdf.*
import kotlinx.coroutines.*
import java.io.IOException
import java.util.UUID

internal class PdfBriefController(
    context: Context, private val store: PdfBriefStore, private val scope: CoroutineScope,
    private val client: DeepSeekClient = DeepSeekClient(),
    private val readKey: () -> String? = DeepSeekKeyStore(context)::read,
) {
    private val defaults = listOf(
        Triple("clinical-summary", R.string.pdf_brief_clinical, R.string.pdf_brief_clinical_prompt),
        Triple("clinical-diagnostics", R.string.pdf_brief_diagnostics, R.string.pdf_brief_diagnostics_prompt),
        Triple("clinical-indications", R.string.pdf_brief_indications, R.string.pdf_brief_indications_prompt),
    ).map { (id, title, prompt) -> PdfBriefTemplate(id, context.getString(title), context.getString(prompt)) }
    private var id: String? = null
    private var request: Job? = null
    private var loading: Job? = null
    private var editing: Job? = null
    private var overrides by mutableStateOf<List<PdfBriefTemplate>>(emptyList())
    private var stored by mutableStateOf<PdfBriefState?>(null)

    var roles by mutableStateOf<List<PdfBriefRole>>(emptyList())
        private set
    val templates: List<PdfBriefTemplate> get() = (overrides + defaults.filter { base -> overrides.none { it.id == base.id } })
    val saved get() = stored?.saved.orEmpty()
    val selectedRoleId get() = stored?.roleId
    val selectedRole get() = roles.firstOrNull { it.id == selectedRoleId }
    val role get() = selectedRole?.instruction ?: stored?.role.orEmpty()
    var canGenerate by mutableStateOf(false)
        private set
    var message by mutableStateOf<Int?>(null)
        private set
    var loadError by mutableStateOf(false)
        private set
    var busy by mutableStateOf(false)
        private set
    var sending by mutableStateOf(false)
        private set
    var latest by mutableStateOf<SavedPdfBrief?>(null)
        private set

    fun load(documentId: String) {
        if (id == documentId && !loadError) return
        loading?.cancel()
        editing?.cancel()
        close()
        id = documentId
        stored = null
        overrides = emptyList()
        roles = emptyList()
        canGenerate = false
        loadError = false
        busy = false
        loading = scope.launch {
            try {
                stored = store.document(documentId)
                overrides = store.templates()
                roles = store.roles()
                canGenerate = true
            } catch (_: IOException) { loadError = true }
        }
    }

    fun prepare() { message = null; latest = null }

    fun cancel() {
        request?.cancel()
        request = null
        sending = false
    }

    fun close() { cancel(); prepare() }

    fun saveRole(value: String, done: () -> Unit) {
        val documentId = id ?: return
        save(done) { stored = store.saveRole(documentId, value.trim()) }
    }

    fun selectRole(roleId: String?, done: () -> Unit) {
        val documentId = id ?: return
        save(done) { stored = store.selectRole(documentId, roleId) }
    }

    fun saveNamedRole(role: PdfBriefRole?, title: String, instruction: String, done: () -> Unit) {
        val preset = PdfBriefRole(role?.id ?: UUID.randomUUID().toString(), title.trim(), instruction.trim())
        if (!preset.valid()) return
        save(done) { roles = store.saveNamedRole(preset) }
    }

    fun saveTemplate(template: PdfBriefTemplate?, title: String, instruction: String, done: (PdfBriefTemplate) -> Unit) {
        val snapshot = PdfBriefTemplate(template?.id ?: UUID.randomUUID().toString(), title.trim(), instruction.trim())
        if (!snapshot.valid()) return
        save({ done(snapshot) }) { overrides = store.saveTemplate(snapshot) }
    }

    private fun save(done: () -> Unit, write: suspend () -> Unit) {
        if (busy || sending || !canGenerate) return
        busy = true
        message = null
        editing = scope.launch {
            try {
                write()
                done()
            } catch (_: IOException) {
                message = R.string.pdf_brief_disk_error
            } finally { if (isActive) busy = false }
        }
    }

    fun generate(template: PdfBriefTemplate, document: PdfDocumentText.Ready) {
        val documentId = id ?: return
        if (busy || sending || !canGenerate) return
        val roleSnapshot = role
        prepare()
        sending = true
        request = scope.launch {
            try {
                val key = try { withContext(Dispatchers.IO) { readKey() } }
                    catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { message = R.string.ai_storage_error; return@launch }
                if (key == null) { message = R.string.chat_key_missing; return@launch }
                val reply = withContext(Dispatchers.IO) { ensureActive(); client.briefPdf(key, roleSnapshot, template, document) }
                when (reply) {
                    is PdfBriefResult.Found -> {
                        val brief = SavedPdfBrief(template, roleSnapshot, System.currentTimeMillis(), reply.content)
                        stored = store.saveBrief(documentId, brief)
                        latest = brief
                    }
                    PdfBriefResult.NotEnough -> message = R.string.chat_no_context
                    is PdfBriefResult.Failed -> message = reply.error.pdfErrorMessage(brief = true)
                }
            } catch (_: IOException) { message = R.string.pdf_brief_disk_error }
            finally { if (isActive) sending = false }
        }
    }
}
