package com.example.readly.feature.reader

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.example.readly.R
import com.example.readly.data.ai.DeepSeekKeyStore
import com.example.readly.data.ai.DeepSeekQuoteSelector
import com.example.readly.data.bookchat.ChatHistoryStore
import com.example.readly.data.bookchat.StoredCitation
import com.example.readly.data.bookchat.StoredExchange
import com.example.readly.data.booktext.AnchorCapture
import com.example.readly.data.booktext.BookTextIndex
import com.example.readly.data.booktext.BookTextIndexStore
import com.example.readly.data.booktext.ReadingCoverageStore
import com.example.readly.domain.bookchat.AskBook
import com.example.readly.domain.bookchat.AnswerMode
import com.example.readly.domain.bookchat.PassageFragment
import com.example.readly.domain.bookchat.PreparedQuestion
import com.example.readly.domain.bookchat.QuoteError
import com.example.readly.domain.bookchat.QuoteSelection
import com.example.readly.domain.bookchat.QuoteSelector
import com.example.readly.domain.bookchat.ReadingCoverage
import com.example.readly.domain.bookchat.ReadingScope
import com.example.readly.domain.bookchat.TextPosition
import com.example.readly.domain.bookchat.TextRange
import com.example.readly.domain.bookchat.VerifiedCitation
import com.example.readly.domain.bookchat.normalizeText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.readium.r2.shared.publication.Locator
import org.readium.r2.shared.publication.Publication

/**
 * Координатор сценария «Вопрос по книге» для одного открытия читалки.
 *
 * Каждый вопрос самостоятелен: в провайдер уходят только текущий вопрос и найденные фрагменты,
 * без предыдущего ответа. Один снимок области используется от подготовки до публикации.
 * На одно нажатие «Отправить» выполняется не больше одного внешнего запроса; предпросмотр и
 * подготовка сеть не трогают.
 */
internal class BookChatController(
    context: Context,
    private val bookId: String,
    private val scope: CoroutineScope,
    private val viewport: suspend (BookTextIndex, Boolean) -> AnchorCapture?,
    private val paginated: () -> Boolean,
    private val wordsMode: () -> Boolean,
    private val resourceIndexOf: (Locator) -> Int,
    private val currentLabel: () -> String,
    private val keyProvider: (() -> String?)? = null,
    private val selectorFor: (String) -> QuoteSelector = { DeepSeekQuoteSelector(it) },
    private val readerPosition: () -> Locator? = { null },
) {
    private val appContext = context.applicationContext
    private val keys = DeepSeekKeyStore(appContext)
    private val readKey: () -> String? = keyProvider ?: { keys.read() }
    private val indexStore = BookTextIndexStore(appContext, bookId)
    private val coverageStore = ReadingCoverageStore(appContext, bookId)
    private val historyStore = ChatHistoryStore(appContext, bookId)
    private var index: BookTextIndex? = null
    private var job: Job? = null
    @Volatile private var operation = 0L
    internal val infothequeIndex: BookTextIndex? get() = index
    internal val notebook = AnswerNotebook(appContext, bookId, scope)
    private val infothequePage = InfothequePageBoundary<Locator>()

    fun readerMoved(position: Locator? = readerPosition()) {
        infothequePage.movedTo(position)
        if (!opened || selectionLocator == null || positionAtSelection == position) return
        cancel()
        currentScope = null
        previewToken = null
        notebook.discardAnswer()
        ui = ui.copy(boundary = null, exchange = null, preview = null, message = R.string.chat_selection_unverified)
    }

    fun clearInfothequePage() = infothequePage.clear()

    fun infothequePageBoundary(position: Locator, anchor: AnchorCapture): TextPosition =
        infothequePage.boundary(position, anchor.boundary, anchor.visible)
    private var currentScope: ReadingScope? = null
    private var lastWordAnchor: AnchorCapture? = null
    private var selectionLocator: Locator? = null
    private var positionAtSelection: Locator? = null
    private var previewToken: PreparedQuestion? = null
    private var opened = false
    private var keyFingerprint: Int? = null
    var ui by mutableStateOf(BookChatUi())
        private set

    /** Загружает или строит локальный индекс и подготавливает историю. Обычное чтение не ждёт. */
    suspend fun ensureIndex(publication: Publication) {
        if (index != null) return
        ui = ui.copy(indexPreparing = true)
        val loaded = withContext(Dispatchers.IO) {
            val built = try {
                indexStore.loadOrBuild(publication)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
            if (built != null) prepareHistory(built)
            built
        }
        if (loaded == null) {
            ui = ui.copy(indexPreparing = false, message = R.string.chat_index_failed)
            return
        }
        index = loaded
        lastWordAnchor = null
        if (opened) {
            loadOpened(keepDraft = true, selection = selectionLocator)
        } else {
            ui = ui.copy(indexPreparing = false)
        }
    }

    private fun prepareHistory(index: BookTextIndex) {
        val stored = historyStore.read()
        if (stored != null) {
            if (stored.revision != index.revision) historyStore.reset(index.revision)
            return
        }
        // Миграция старого JSON прототипа: переносим только однозначно совпавший текст.
        val legacy = ChatHistoryStore.readLegacy(appContext, bookId) ?: return
        val migration = ChatHistoryStore.migrateLegacy(index, legacy)
        if (migration.coverage.ranges.isNotEmpty()) coverageStore.update(index.revision, migration.coverage)
        historyStore.initialize(index.revision, migration.exchanges, migratedFromV1 = true)
    }

    fun open(keepDraft: Boolean = false, selection: Locator? = null) {
        cancelJob()
        operation++
        opened = true
        notebook.discardAnswer()
        selectionLocator = selection
        positionAtSelection = if (selection != null) readerPosition() else null
        currentScope = null
        previewToken = null
        keyFingerprint = readKey()?.hashCode()
        val keepQuestion = if (keepDraft) ui.question else ""
        ui = BookChatUi(
            boundary = null,
            question = keepQuestion,
            quote = selection?.text?.highlight,
            needsKey = keyFingerprint == null,
            indexPreparing = index == null,
        )
        if (index == null) return
        loadOpened(keepDraft = keepDraft, selection = selection)
    }

    private fun loadOpened(keepDraft: Boolean, selection: Locator?) {
        val myOp = operation
        job = scope.launch {
            val anchor = captureAnchor(selection)
            if (myOp != operation) return@launch
            val nextScope = anchor?.let { anchorScope(it, selection != null) }
            if (myOp != operation) return@launch
            if (nextScope == null) {
                ui = ui.copy(
                    boundary = null,
                    indexPreparing = false,
                    message = if (selection != null) R.string.chat_selection_unverified else R.string.chat_boundary_missing,
                )
                return@launch
            }
            adoptScope(nextScope)
            val selectionUnverified = selection != null && anchor?.selection == null
            ui = ui.copy(
                boundary = if (selectionUnverified) null else currentLabel(),
                indexPreparing = false,
                quote = if (selection == null) null else anchor?.selectionText ?: selection.text.highlight,
                message = if (selectionUnverified) R.string.chat_selection_unverified else null,
                exchange = if (selection == null) latestExchange(nextScope) else null,
            )
        }
    }

    /** Наблюдение за читалкой вне открытой шторки: обновляет покрытие и границу. */
    suspend fun capture() {
        if (opened || wordsMode()) return
        val index = index ?: return
        val anchor = try {
            viewport(index, paginated())
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        } ?: return
        val next = withContext(Dispatchers.IO) { anchorScope(anchor, includeSelection = false) } ?: return
        val moved = currentScope?.let {
            it.boundary != next.boundary || it.revision != next.revision || it.selection != null
        } ?: false
        currentScope = ReadingScope(bookId, index.revision, next.coverage, next.boundary, selection = null)
        if (moved) {
            operation++
            previewToken = null
        }
    }

    /** Пословный режим: подтверждённый диапазон текущего показанного слова. */
    suspend fun captureWord(locator: Locator, word: String) {
        val index = index ?: return
        val selector = locator.locations["cssSelector"] as? String ?: return
        val resource = resourceIndexOf(locator)
        if (resource < 0) return
        val indexed = index.indexedBlockBySelector(resource, selector) ?: return
        val offset = (locator.locations["readlyWordOffset"] as? Number)?.toInt() ?: return
        if (offset < 0 || offset + word.length > indexed.text.length) return
        if (indexed.text.substring(offset, offset + word.length) != word) return
        val range = TextRange(
            TextPosition(resource, indexed.block, offset),
            TextPosition(resource, indexed.block, offset + word.length),
        )
        val coverage = withContext(Dispatchers.IO) { coverageStore.update(index.revision, immediate = false) { it.add(range) } }
        val anchor = AnchorCapture(resource, range.end, listOf(range))
        lastWordAnchor = anchor
        val next = ReadingScope(bookId, index.revision, coverage, range.end)
        val moved = currentScope?.boundary != next.boundary
        currentScope = next
        if (moved) {
            operation++
            previewToken = null
        }
    }

    fun question(value: String) {
        if (ui.phase != BookChatPhase.Idle) return
        notebook.discardAnswer()
        if (ui.previewExpanded) cancelJob() // Не публикуем предпросмотр старого вопроса.
        dropPreview()
        ui = ui.copy(question = value.take(1000), preview = null, message = null, exchange = null)
    }

    /** Необязательный локальный предпросмотр точного состава запроса. Сеть не используется. */
    fun togglePreview() {
        if (ui.phase != BookChatPhase.Idle) return
        val index = index ?: return
        val active = currentScope ?: return
        if (selectionLocator != null && active.selection == null) return
        cancelJob()
        if (ui.previewExpanded) {
            previewToken = null
            ui = ui.copy(previewExpanded = false, preview = null, message = null)
            return
        }
        ui = ui.copy(previewExpanded = true, message = null)

        val question = questionForSend() ?: run {
            ui = ui.copy(preview = null)
            return
        }
        val withSelection = selectionLocator != null
        val myOp = operation
        job = scope.launch {
            val request = try {
                withContext(Dispatchers.IO) { prepareQuestion(index, active, question, withSelection) }
            } catch (_: AskBook.SelectionContextTooLarge) {
                if (myOp == operation) ui = ui.copy(preview = null, message = R.string.chat_context_too_large)
                return@launch
            }
            if (myOp != operation) return@launch
            if (request == null) {
                previewToken = null
                ui = ui.copy(preview = null, message = R.string.chat_no_context)
                return@launch
            }
            previewToken = request.prepared
            ui = ui.copy(preview = request.toPreview(), message = null)
        }
    }

    fun send() {
        if (ui.phase != BookChatPhase.Idle || (selectionLocator != null && currentScope?.selection == null)) return
        val index = index ?: run {
            ui = ui.copy(message = R.string.chat_index_preparing, indexPreparing = true)
            return
        }
        val key = readKey()
        if (key == null) {
            ui = ui.copy(needsKey = true)
            return
        }
        if (currentScope == null) {
            ui = ui.copy(message = R.string.chat_boundary_missing)
            return
        }
        val question = questionForSend() ?: return
        val withSelection = selectionLocator != null
        if (notebook.busy) return
        notebook.discardAnswer()
        val myOp = ++operation
        cancelJob()
        ui = ui.copy(phase = BookChatPhase.Searching, message = null, needsKey = false, exchange = null)
        job = scope.launch {
            try {
                // 1. Свежий снимок области непосредственно перед подготовкой.
                val anchor = captureAnchor(selectionLocator)
                if (myOp != operation) return@launch
                val fresh = anchor?.let { anchorScope(it, selectionLocator != null) }
                if (myOp != operation) return@launch
                if (fresh == null || (selectionLocator != null && anchor?.selection == null)) {
                    ui = ui.copy(
                        phase = BookChatPhase.Idle,
                        message = if (fresh != null) R.string.chat_selection_unverified else R.string.chat_boundary_missing,
                    )
                    return@launch
                }
                val moved = updateScope(fresh)
                if (myOp != operation || moved) {
                    ui = ui.copy(
                        phase = BookChatPhase.Idle,
                        message = R.string.chat_preview_stale,
                        preview = null,
                        boundary = currentLabel(),
                    )
                    return@launch
                }
                ui = ui.copy(boundary = currentLabel())
                val request = withContext(Dispatchers.IO) {
                    prepareQuestion(index, fresh, question, withSelection)
                }
                if (myOp != operation) return@launch
                if (withSelection && positionAtSelection != readerPosition()) {
                    currentScope = null
                    previewToken = null
                    ui = ui.copy(phase = BookChatPhase.Idle, boundary = null, preview = null,
                        message = R.string.chat_selection_unverified)
                    return@launch
                }
                if (request == null) {
                    previewToken = null
                    ui = ui.copy(phase = BookChatPhase.Idle, message = R.string.chat_no_context, preview = null)
                    return@launch
                }
                val token = request.prepared
                if (ui.previewExpanded) {
                    if (ui.preview == null || previewToken != token) {
                        previewToken = token
                        ui = ui.copy(phase = BookChatPhase.Idle, preview = request.toPreview(), message = R.string.chat_preview_stale)
                        return@launch
                    }
                } else {
                    previewToken = token
                }
                ui = ui.copy(phase = BookChatPhase.Waiting, preview = if (ui.previewExpanded) request.toPreview() else null)

                // 2. Ровно один внешний запрос.
                val position = positionAtSelection
                val ticket = if (withSelection) notebook.begin(fresh) else null
                if (myOp != operation) return@launch
                if (withSelection && position != readerPosition()) {
                    readerMoved()
                    return@launch
                }
                val outcome = AskBook(index, selectorFor(key)).send(request, autoSave = ticket != null) {
                    if (myOp == operation) currentScope else null
                }
                if (myOp != operation) return@launch

                // 3. Повторная проверка снимка перед сохранением и публикацией.
                val afterAnchor = captureAnchor(selectionLocator)
                val afterScope = afterAnchor?.let { anchorScope(it, selectionLocator != null) }
                if (myOp != operation) return@launch
                val same = afterScope != null && AskBook.sameSnapshot(request.scope, afterScope)
                if (outcome is AskBook.Outcome.Stale || !same) {
                    if (afterScope != null) updateScope(afterScope)
                    val selectionLost = selectionLocator != null && afterAnchor?.selection == null
                    previewToken = null
                    ui = ui.copy(
                        phase = BookChatPhase.Idle,
                        preview = null,
                        boundary = if (selectionLost) null else afterScope?.let { currentLabel() },
                        message = if (selectionLost) R.string.chat_selection_unverified else R.string.chat_boundary_missing,
                    )
                    return@launch
                }
                when (outcome) {
                    is AskBook.Outcome.Answered -> {
                        if (request.prepared.mode == AnswerMode.Selection) {
                            // The locator is a StateFlow value. Never query the WebView from store IO.
                            notebook.accept(ticket, outcome) { operation == myOp && position == readerPosition() }
                            if (myOp != operation) return@launch
                            if (position != readerPosition()) {
                                readerMoved()
                                return@launch
                            }
                            if (paginated() && position != null) {
                                request.scope.selection?.let { infothequePage.confirm(position, it) }
                            }
                            previewToken = null
                            ui = ui.copy(phase = BookChatPhase.Idle, preview = null, message = null,
                                exchange = BookChatExchange(request.question, outcome.answer))
                            return@launch
                        }
                        val sources = outcome.citations.mapNotNull { citation -> locatorFor(index, citation) }
                        if (sources.size != outcome.citations.size) {
                            ui = ui.copy(phase = BookChatPhase.Idle, message = R.string.chat_request_error)
                            return@launch
                        }
                        val stored = StoredExchange(request.scope.effectiveBoundary, request.question, outcome.answer, sources)
                        withContext(Dispatchers.IO) { historyStore.append(index.revision, stored) }
                        previewToken = null
                        ui = ui.copy(
                            phase = BookChatPhase.Idle,
                            question = "",
                            preview = null,
                            message = null,
                            exchange = latestExchange(afterScope),
                        )
                    }
                    AskBook.Outcome.NotEnough, AskBook.Outcome.NoSources -> {
                        previewToken = null
                        ui = ui.copy(phase = BookChatPhase.Idle, message = R.string.chat_no_context, preview = null)
                    }
                    is AskBook.Outcome.Failed -> {
                        val message = if (outcome.error == QuoteError.ContextTooLarge) R.string.chat_context_too_large
                            else R.string.chat_request_error
                        ui = ui.copy(phase = BookChatPhase.Idle, message = message)
                    }
                    AskBook.Outcome.Stale -> Unit
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: AskBook.SelectionContextTooLarge) {
                ui = ui.copy(phase = BookChatPhase.Idle, message = R.string.chat_context_too_large)
            } catch (_: Exception) {
                ui = ui.copy(phase = BookChatPhase.Idle, message = R.string.chat_request_error)
            } finally {
                if (myOp == operation && ui.phase != BookChatPhase.Idle) ui = ui.copy(phase = BookChatPhase.Idle)
            }
        }
    }

    fun cancel() {
        cancelJob()
        operation++
        ui = ui.copy(phase = BookChatPhase.Idle)
    }

    /** Сбрасывает отложенную запись покрытия (пословный режим) на диск. */
    fun flushCoverage() {
        if (scope.isActive) scope.launch(Dispatchers.IO) { coverageStore.flush() }
    }

    /** Закрытие шторки: запрос отменяется, черновик вопроса остаётся в сессии чтения. */
    fun onClose() {
        notebook.discardAnswer()
        cancelJob()
        operation++
        opened = false
        selectionLocator = null
        positionAtSelection = null
        previewToken = null
        if (!wordsMode()) lastWordAnchor = null
        ui = ui.copy(phase = BookChatPhase.Idle, preview = null)
        flushCoverage()
    }

    fun resumeFromProfile() {
        val key = readKey()
        val fingerprint = key?.hashCode()
        val keyChanged = fingerprint != keyFingerprint
        keyFingerprint = fingerprint
        ui = ui.copy(needsKey = key == null)
        if (keyChanged) {
            cancelJob()
            operation++
            previewToken = null
            ui = ui.copy(phase = BookChatPhase.Idle, preview = null)
        }
    }

    private fun questionForSend(): String? {
        val trimmed = ui.question.trim()
        if (trimmed.isNotEmpty()) return trimmed.take(1000)
        if (selectionLocator != null && currentScope?.selection != null) return appContext.getString(R.string.chat_explain_question)
        return null
    }

    private suspend fun captureAnchor(selection: Locator?): AnchorCapture? {
        if (wordsMode()) return if (selection != null) null else lastWordAnchor
        val index = index ?: return null
        if (selection == null) return viewport(index, paginated())
        if (positionAtSelection != readerPosition()) return null
        val anchor = withContext(Dispatchers.Default) { selectionAnchor(index, selection) }
        return anchor?.takeIf { positionAtSelection == readerPosition() }
    }

    /** Привязывает нативное выделение, не требуя совпадения первого видимого абзаца. */
    private fun selectionAnchor(index: BookTextIndex, locator: Locator): AnchorCapture? {
        val resource = resourceIndexOf(locator)
        if (resource < 0) return null
        val indexed = (locator.locations["cssSelector"] as? String)?.let { index.indexedBlockBySelector(resource, it) }
        val candidate = normalizeText(locator.text.highlight.orEmpty()).text
        if (candidate.isEmpty()) return null
        var match: TextRange? = null
        val before = normalizeText(locator.text.before.orEmpty()).text
        val after = normalizeText(locator.text.after.orEmpty()).text
        for (block in index.blocks) {
            if (block.resource != resource || (indexed != null && block.block != indexed.block)) continue
            val normalized = normalizeText(block.text)
            var offset = normalized.text.indexOf(candidate)
            while (offset >= 0) {
                val end = offset + candidate.length
                // Readium's surrounding text may span several paragraphs. Compare only the overlap within this block.
                val left = normalized.text.substring(0, offset).trimEnd()
                val right = normalized.text.substring(end).trimStart()
                if ((left.endsWith(before) || before.endsWith(left)) &&
                    (right.startsWith(after) || after.startsWith(right))) {
                    val canonical = normalized.canonicalRange(offset, end) ?: return null
                    if (match != null) return null
                    match = TextRange.block(resource, block.block, canonical.first, canonical.last + 1)
                }
                offset = normalized.text.indexOf(candidate, offset + 1)
            }
        }
        val range = match ?: return null
        val text = index.block(resource, range.block) ?: return null
        return AnchorCapture(resource, range.start, emptyList(), range, text.substring(range.start.offset, range.end.offset))
    }

    private suspend fun anchorScope(anchor: AnchorCapture, includeSelection: Boolean): ReadingScope? {
        val index = index ?: return null
        if (includeSelection) {
            val selection = anchor.selection ?: return null
            return ReadingScope(bookId, index.revision, ReadingCoverage.Empty, anchor.boundary, selection)
        }
        val coverage = withContext(Dispatchers.IO) {
            coverageStore.update(index.revision) { it.addAll(anchor.visible) }
        }
        return ReadingScope(bookId, index.revision, coverage, anchor.boundary)
    }

    private fun adoptScope(next: ReadingScope) {
        currentScope = next
    }

    /** Возвращает true, если граница/выделение изменились и операция была инвалидирована. */
    private fun updateScope(next: ReadingScope): Boolean {
        val prev = currentScope
        currentScope = next
        if (prev == null) return false
        val moved = prev.boundary != next.boundary || prev.revision != next.revision || prev.selection != next.selection
        if (moved) {
            operation++
            previewToken = null
        }
        if (opened && selectionLocator == null && ui.phase == BookChatPhase.Idle && (moved || prev.coverage != next.coverage)) {
            ui = ui.copy(exchange = latestExchange(next))
        }
        return moved
    }

    private fun locatorFor(index: BookTextIndex, citation: VerifiedCitation): StoredCitation? {
        val block = index.indexedBlock(citation.range.resource, citation.range.block) ?: return null
        val base = block.locator ?: return null
        val locations = if (block.selector.isNotBlank()) {
            base.locations.copy(otherLocations = base.locations.otherLocations + ("cssSelector" to block.selector))
        } else base.locations
        val jump = base.copy(locations = locations, text = Locator.Text(highlight = citation.text))
        return StoredCitation(citation.fragmentId, citation.range, citation.text, jump)
    }

    private fun prepareQuestion(index: BookTextIndex, scope: ReadingScope, question: String, withSelection: Boolean): AskBook.Request? {
        val ask = AskBook(index, UnusedSelector)
        return if (withSelection) ask.prepareSelectionQuestion(scope, question) else ask.prepare(scope, question, false)
    }

    private fun dropPreview() {
        previewToken = null
    }

    private fun cancelJob() {
        job?.cancel()
        job = null
    }

    private fun latestExchange(scope: ReadingScope): BookChatExchange? =
        historyStore.visible(scope).lastOrNull { !it.answer.isNullOrBlank() }?.toUi()

    private fun StoredExchange.toUi() = BookChatExchange(question, checkNotNull(answer))

    private fun AskBook.Request.toPreview() = BookChatPreview(question, prepared.fragments.map { it.text })

    private object UnusedSelector : QuoteSelector {
        override suspend fun answer(question: String, fragments: List<PassageFragment>): QuoteSelection =
            QuoteSelection.Failed(QuoteError.Unavailable)
    }
}
