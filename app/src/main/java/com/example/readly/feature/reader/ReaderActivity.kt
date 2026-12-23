package com.example.readly.feature.reader

import android.os.Bundle
import android.provider.Settings
import android.view.ActionMode
import android.view.KeyEvent as AndroidKeyEvent
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.WindowManager
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily as ComposeFontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.fragment.app.FragmentActivity
import androidx.fragment.app.FragmentContainerView
import androidx.lifecycle.lifecycleScope
import com.example.readly.R
import com.example.readly.data.booktext.captureBookTextViewport
import com.example.readly.data.booktext.resolveInfothequeWord
import com.example.readly.data.infotheque.InfothequeStore
import com.example.readly.domain.bookchat.ReadingCoverage
import com.example.readly.domain.bookchat.ReadingScope
import com.example.readly.feature.profile.ProfileActivity
import com.example.readly.data.library.Book
import com.example.readly.data.library.BookRepository
import com.example.readly.data.library.ReadingMark
import com.example.readly.ui.theme.ReaderPalette
import com.example.readly.ui.theme.ReaderTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import org.readium.r2.navigator.Decoration
import org.readium.r2.navigator.epub.EpubNavigatorFactory
import org.readium.r2.navigator.epub.EpubNavigatorFragment
import org.readium.r2.navigator.epub.EpubPreferences
import org.readium.r2.navigator.html.HtmlDecorationTemplates
import org.readium.r2.navigator.input.DragEvent
import org.readium.r2.navigator.input.InputListener
import org.readium.r2.navigator.input.TapEvent
import org.readium.r2.navigator.preferences.Color as EpubColor
import org.readium.r2.navigator.preferences.FontFamily
import org.readium.r2.navigator.preferences.ReadingProgression
import org.readium.r2.navigator.util.DirectionalNavigationAdapter
import org.readium.r2.shared.publication.Link
import org.readium.r2.shared.publication.Locator
import org.readium.r2.shared.publication.Publication
import org.readium.r2.shared.publication.services.locateProgression
import kotlin.math.roundToInt

class ReaderActivity : FragmentActivity() {
    private val repository by lazy { BookRepository(this) }
    private var publication: Publication? = null
    private var navigator: EpubNavigatorFragment? by mutableStateOf(null)
    private var book: Book? by mutableStateOf(null)
    private var failed by mutableStateOf(false)
    private var controls by mutableStateOf(false)
    private var settings by mutableStateOf(ReadingSettings())
    private var sheet by mutableStateOf<ReaderSheet?>(null)
    private var settingsTab by mutableStateOf(SettingsTab.TEXT)
    private var activeSlider by mutableStateOf<ActiveReaderSlider?>(null)
    private var selection by mutableStateOf<Locator?>(null)
    private var marks by mutableStateOf(emptyList<ReadingMark>())
    private var wordReader: WordReading? = null
    private var wordJob: Job? = null
    private var wordStart: Locator? = null
    private var word by mutableStateOf<ReadingWord?>(null)
    private var playing by mutableStateOf(false)
    private var playingStarted by mutableStateOf(false)
    private var wordLoading by mutableStateOf(false)
    private var wordFinished by mutableStateOf(false)
    private var wordFailed by mutableStateOf(false)
    private var observedBeforeEnd = false
    private var stoppedWord: Locator? by mutableStateOf(null)
    private var stoppedWordJob: Job? = null
    private var highlightShown = false
    private val navigatorId = View.generateViewId()
    private var chat by mutableStateOf<BookChatController?>(null)
    private val info by viewModels<InfothequeViewModel>()
    private var chatOpening = false
    private val chatProfile = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (sheet == ReaderSheet.CHAT) chat?.resumeFromProfile()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        // The navigator is rebuilt asynchronously from the persisted Readium locator.
        super.onCreate(null)
        enableEdgeToEdge()
        settings = ReadingSettings.from(repository.settings())
        applyBrightness(settings.brightness)
        setContent { ReaderTheme(settings.palette) { Reader() } }
        lifecycleScope.launch {
            try {
                val id = requireNotNull(intent.getStringExtra(BOOK_ID))
                val entry = requireNotNull(repository.book(id))
                publication = repository.open(id)
                marks = repository.marks(id)
                book = entry
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                failed = true
            }
        }
    }

    private fun attach(container: FragmentContainerView, book: Book, publication: Publication) {
        val lastResource = publication.readingOrder.last().href.toString().substringBefore('#')
        val factory = EpubNavigatorFactory(publication).createFragmentFactory(
            initialLocator = repository.position(book.id),
            initialPreferences = settings.preferences(),
            configuration = EpubNavigatorFragment.Configuration(
                selectionActionModeCallback = selectionCallback(),
                shouldApplyInsetsPadding = false,
                decorationTemplates = HtmlDecorationTemplates.defaultTemplates(cornerRadius = 3, alpha = 0.26),
            ),
        )
        val fragment = factory.instantiate(classLoader, EpubNavigatorFragment::class.java.name)
            as EpubNavigatorFragment
        supportFragmentManager.beginTransaction().add(container, fragment, "epub").commitNow()
        navigator = fragment
        val bookChat = BookChatController(
            context = this,
            bookId = book.id,
            scope = lifecycleScope,
            viewport = { index, paginated -> captureBookTextViewport(fragment, publication, index, paginated) },
            paginated = { settings.mode == ReadingMode.BOOK },
            wordsMode = { settings.mode == ReadingMode.WORDS },
            resourceIndexOf = { locator ->
                val href = locator.href.toString().substringBefore('#')
                publication.readingOrder.indexOfFirst { it.href.toString().substringBefore('#') == href }
            },
            currentLabel = ::progressLabel,
            readerPosition = { fragment.currentLocator.value },
        )
        chat = bookChat
        lifecycleScope.launch { bookChat.ensureIndex(publication) }
        lifecycleScope.launch {
            while (true) {
                delay(900)
                if (lifecycle.currentState == androidx.lifecycle.Lifecycle.State.RESUMED && sheet == null && !controls && !chatOpening) {
                    if (settings.mode != ReadingMode.WORDS) {
                        when (viewportAtBookEnd(fragment, lastResource, settings.mode == ReadingMode.BOOK)) {
                            false -> observedBeforeEnd = true
                            true -> repository.completeAtEnd(book.id, observedBeforeEnd)
                            null -> Unit
                        }
                    }
                    try { bookChat.capture() } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { }
                }
            }
        }
        // Любое касание или жест по тексту снимает подсветку остановившегося слова.
        fragment.addInputListener(object : InputListener {
            override fun onTap(event: TapEvent): Boolean {
                clearStoppedWord()
                return false
            }

            override fun onDrag(event: DragEvent): Boolean {
                clearStoppedWord()
                return false
            }
        })
        val directionalNavigation = DirectionalNavigationAdapter(fragment)
        fragment.addInputListener(object : InputListener {
            override fun onTap(event: TapEvent): Boolean {
                if (!settings.edgeTapNavigation) return false
                if (settings.mode != ReadingMode.SCROLL) return directionalNavigation.onTap(event)
                val rtl = fragment.overflow.value.readingProgression == ReadingProgression.RTL
                val direction = edgeTapTurnDirection(
                    x = event.point.x.toDouble(),
                    width = fragment.publicationView.width.toDouble(),
                    rtl = rtl,
                ) ?: return false
                return turnPage(direction == PageTurnDirection.FORWARD)
            }

            override fun onKey(event: org.readium.r2.navigator.input.KeyEvent): Boolean {
                return directionalNavigation.onKey(event)
            }
        })
        fragment.addInputListener(object : InputListener {
            override fun onTap(event: TapEvent): Boolean {
                controls = !controls
                return true
            }
        })
        if (settings.mode == ReadingMode.WORDS) {
            beginWords(repository.position(book.id) ?: fragment.currentLocator.value)
        }
        lifecycleScope.launch {
            fragment.currentLocator.collect {
                bookChat.readerMoved(it)
                if (sheet == ReaderSheet.INFO && settings.mode != ReadingMode.WORDS) info.invalidate()
                if (settings.mode != ReadingMode.WORDS) repository.savePosition(book.id, it)
            }
        }
    }

    private fun selectionCallback() = object : ActionMode.Callback {
        override fun onCreateActionMode(mode: ActionMode, menu: Menu): Boolean = true
        override fun onPrepareActionMode(mode: ActionMode, menu: Menu): Boolean {
            if (menu.findItem(NOTE_ACTION) != null) return false
            menu.add(0, NOTE_ACTION, 0, R.string.note)
            menu.add(0, BOOKMARK_ACTION, 1, R.string.bookmark)
            menu.add(0, EXPLAIN_ACTION, 2, R.string.chat_explain).setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM)
            return true
        }

        override fun onActionItemClicked(mode: ActionMode, item: MenuItem): Boolean {
            val action = item.itemId
            if (action != NOTE_ACTION && action != BOOKMARK_ACTION && action != EXPLAIN_ACTION) return false
            lifecycleScope.launch {
                val active = navigator ?: return@launch
                val locator = active.currentSelection()?.locator ?: return@launch
                if (action == EXPLAIN_ACTION) {
                    openChat(locator)
                } else if (action == NOTE_ACTION) {
                    selection = locator
                    sheet = ReaderSheet.EDIT_NOTE
                } else {
                    saveMark(locator, null)
                    controls = true
                    sheet = ReaderSheet.BOOKMARKS
                }
                active.clearSelection()
                mode.finish()
            }
            return true
        }
        override fun onDestroyActionMode(mode: ActionMode) = Unit
    }

    private fun saveMark(locator: Locator, note: String?) {
        val id = book?.id ?: return
        repository.addMark(id, ReadingMark(locator, note))
        marks = repository.marks(id)
    }

    private fun progressLabel(): String {
        val current = if (settings.mode == ReadingMode.WORDS) word?.locator ?: wordStart else navigator?.currentLocator?.value
        val percent = ((current?.locations?.totalProgression ?: 0.0).coerceIn(0.0, 1.0) * 100).roundToInt()
        return getString(R.string.progress, percent)
    }

    private fun openInfo() {
        playing = false
        info.invalidate()
        sheet = ReaderSheet.INFO
        loadInfo()
    }

    private fun loadInfo() {
        val id = book?.id ?: return
        lifecycleScope.launch {
            info.load(InfothequeStore(applicationContext, id)) {
                withTimeoutOrNull(2_000) { infoPosition(id) }
            }
        }
    }

    private suspend fun infoPosition(id: String): ReadingScope? {
        val session = chat ?: return null
        val index = session.infothequeIndex ?: return null
        if (index.bookId != id) return null
        val opened = publication ?: return null
        val active = navigator ?: return null
        val mode = settings.mode
        val displayed = word
        val current = active.currentLocator.value
        val order = opened.readingOrder.map { it.href.toString() }
        val boundary = if (mode == ReadingMode.WORDS) {
            if (displayed == null || wordFailed || wordLoading || playing) return null
            val loc = displayed.locator
            val offset = (loc.locations["readlyWordOffset"] as? Number)?.toInt() ?: return null
            resolveInfothequeWord(index, order, loc.href.toString(), loc.locations["cssSelector"] as? String,
                offset, displayed.text, loc.text.before.orEmpty(), loc.text.after.orEmpty())
        } else {
            // A fresh viewport is required even after a successful selection question.
            val href = current.href.toString().substringBefore('#')
            if (order.count { it.substringBefore('#') == href } != 1) return null
            val anchor = captureBookTextViewport(active, opened, index, mode == ReadingMode.BOOK) ?: return null
            if (active.currentLocator.value != current) return null
            if (mode == ReadingMode.BOOK) session.infothequePageBoundary(current, anchor) else anchor.boundary
        } ?: return null
        if (sheet != ReaderSheet.INFO || settings.mode != mode || word !== displayed ||
            chat?.infothequeIndex !== index || book?.id != id) return null
        return ReadingScope(id, index.revision, ReadingCoverage.Empty, boundary)
    }

    private fun openChat(selection: Locator) {
        val session = chat ?: return
        if (chatOpening || sheet == ReaderSheet.CHAT) return
        chatOpening = true
        playing = false
        try {
            session.open(selection = selection)
            sheet = ReaderSheet.CHAT
        } finally {
            chatOpening = false
        }
    }

    /** Меняет оформление, не трогая способ чтения. Изменения применяются сразу. */
    private fun updateSettings(next: ReadingSettings) {
        val previous = settings
        val active = navigator
        val affectsLayout = previous.copy(
            palette = next.palette,
            brightness = next.brightness,
            wordsPerMinute = next.wordsPerMinute,
            edgeTapNavigation = next.edgeTapNavigation,
            volumeKeyNavigation = next.volumeKeyNavigation,
        ) != next
        val affectsPreferences = previous.copy(
            topMargin = next.topMargin,
            bottomMargin = next.bottomMargin,
            brightness = next.brightness,
            wordsPerMinute = next.wordsPerMinute,
            edgeTapNavigation = next.edgeTapNavigation,
            volumeKeyNavigation = next.volumeKeyNavigation,
        ) != next
        if (affectsLayout) chat?.clearInfothequePage()
        settings = next
        if (previous.brightness != next.brightness) applyBrightness(next.brightness)
        repository.saveSettings(next.toJson())
        if (next.mode != ReadingMode.WORDS && affectsPreferences) active?.submitPreferences(next.preferences())
        val stopped = stoppedWord
        if (stopped != null && previous.palette != next.palette) showStoppedWord(stopped)
    }

    private fun applyBrightness(brightness: Int) = applyWindowBrightness(window, brightness)

    /** Переключает способ чтения из шторки настроек. */
    private fun selectMode(mode: ReadingMode) {
        if (mode == settings.mode) return
        chat?.clearInfothequePage()
        val active = navigator
        if (mode == ReadingMode.WORDS) {
            val resume = if (settings.mode == ReadingMode.WORDS) settings.resumeMode else settings.mode
            val next = settings.copy(mode = ReadingMode.WORDS, resumeMode = resume)
            settings = next
            repository.saveSettings(next.toJson())
            clearStoppedWord()
            beginWords(active?.currentLocator?.value, visibleFrom = active)
            return
        }
        if (settings.mode == ReadingMode.WORDS) {
            returnToText(mode)
            return
        }
        val next = settings.copy(mode = mode, resumeMode = mode)
        settings = next
        repository.saveSettings(next.toJson())
        active?.submitPreferences(next.preferences())
    }

    /** «К тексту»: остановить показ, вернуться в обычный режим на остановившемся слове и подсветить его. */
    private fun returnToText(target: ReadingMode) {
        chat?.clearInfothequePage()
        val active = navigator
        val stop = word?.locator ?: wordStart
        wordJob?.cancel()
        playing = false
        chat?.flushCoverage()
        wordReader = null
        wordLoading = false
        wordFinished = false
        wordFailed = false
        word = null
        wordStart = null
        val next = settings.copy(mode = target, resumeMode = target)
        settings = next
        repository.saveSettings(next.toJson())
        stoppedWordJob?.cancel()
        stoppedWordJob = null
        if (active == null || stop == null) {
            clearStoppedWord()
            return
        }
        val preferences = next.preferences()
        val relayout = active.settings.value.scroll != preferences.scroll
        active.submitPreferences(preferences)
        stoppedWordJob = lifecycleScope.launch {
            if (relayout) delay(READER_RELAYOUT_DELAY_MS)
            if (!active.go(stop)) {
                clearStoppedWord()
                return@launch
            }
            showStoppedWord(stop)
            if (target == ReadingMode.SCROLL) centerStoppedWord(active)
        }
    }

    /** Прокручивает текст так, чтобы остановившееся слово оказалось по центру экрана (в скролле). */
    private suspend fun centerStoppedWord(active: EpubNavigatorFragment) {
        withTimeoutOrNull(WORD_CENTER_TIMEOUT_MS) {
            var stableChecks = 0
            while (stoppedWord != null) {
                val result = try {
                    active.evaluateJavascript(CENTER_WORD_JS)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    null
                }
                if (result == "true" || result == "\"true\"") {
                    stableChecks++
                    if (stableChecks >= WORD_CENTER_STABLE_CHECKS) return@withTimeoutOrNull
                } else {
                    stableChecks = 0
                }
                delay(WORD_CENTER_RETRY_MS)
            }
        }
    }

    private fun showStoppedWord(locator: Locator) {
        val active = navigator ?: return
        stoppedWord = locator
        val tint = settings.palette.accent.toArgb()
        lifecycleScope.launch {
            active.applyDecorations(
                listOf(Decoration(STOPPED_WORD_ID, locator, Decoration.Style.Highlight(tint))),
                STOPPED_WORD_GROUP,
            )
            highlightShown = true
        }
    }

    private fun clearStoppedWord() {
        stoppedWordJob?.cancel()
        stoppedWordJob = null
        if (stoppedWord == null && !highlightShown) return
        stoppedWord = null
        highlightShown = false
        val active = navigator ?: return
        lifecycleScope.launch { active.applyDecorations(emptyList(), STOPPED_WORD_GROUP) }
    }

    private fun changeSpeed(delta: Int) {
        val next = (settings.wordsPerMinute + delta).coerceIn(100, 700)
        if (next == settings.wordsPerMinute) return
        val updated = settings.copy(wordsPerMinute = next)
        settings = updated
        repository.saveSettings(updated.toJson())
    }

    private fun beginWords(start: Locator?, visibleFrom: EpubNavigatorFragment? = null) {
        val opened = publication ?: return
        clearStoppedWord()
        wordJob?.cancel()
        wordStart = start
        word = null
        playing = false
        playingStarted = false
        wordFailed = false
        wordFinished = false
        wordLoading = true
        wordReader = null
        wordJob = lifecycleScope.launch {
            val visible = try {
                withTimeoutOrNull(1_000) { visibleFrom?.firstVisibleElementLocator() }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
            wordStart = visible ?: start
            val reader = WordReading(opened, wordStart)
            wordReader = reader
            loadWord(reader)
        }
    }

    private fun advanceWord() {
        val reader = wordReader ?: return
        if (wordJob?.isActive == true) return
        wordJob = lifecycleScope.launch { loadWord(reader) }
    }

    private suspend fun loadWord(reader: WordReading) {
        try {
            val next = withContext(Dispatchers.IO) { reader.next() }
            // A tick may already be reading the next word when the sheet opens.
            if (sheet == ReaderSheet.INFO) snapshotFlow { sheet }.first { it != ReaderSheet.INFO }
            if (next != null) {
                word = next
                if (sheet == ReaderSheet.INFO) info.invalidate()
                book?.let { repository.savePosition(it.id, next.locator) }
                chat?.captureWord(next.locator, next.text)
            } else {
                playing = false
                wordFinished = word != null
                wordFailed = word == null
                if (wordFinished && playingStarted) book?.let { repository.completeAtEnd(it.id, observedBeforeEnd) }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            playing = false
            wordFailed = true
        } finally {
            if (reader === wordReader) wordLoading = false
        }
    }

    private fun toggleWords() {
        if (wordLoading || wordFailed || wordFinished || word == null) return
        playing = !playing
        playingStarted = true
    }

    private fun goTo(locator: Locator): Boolean {
        chat?.clearInfothequePage()
        clearStoppedWord()
        if (settings.mode == ReadingMode.WORDS) {
            beginWords(locator)
            return true
        }
        return navigator?.go(locator) == true
    }

    private fun turnPage(forward: Boolean): Boolean {
        val active = navigator ?: return false
        if (settings.mode == ReadingMode.WORDS) return false
        clearStoppedWord()
        return if (settings.mode == ReadingMode.BOOK) {
            if (forward) active.goForward(animated = false) else active.goBackward(animated = false)
        } else {
            scrollScreen(active, forward)
            true
        }
    }

    private fun scrollScreen(active: EpubNavigatorFragment, forward: Boolean) {
        val script = if (forward) SCROLL_FORWARD_JS else SCROLL_BACKWARD_JS
        lifecycleScope.launch {
            val result = try {
                active.evaluateJavascript(script)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
            val moved = result == "true" || result == "\"true\""
            if (!moved) {
                if (forward) active.goForward(animated = false) else active.goBackward(animated = false)
            }
        }
    }

    private fun shouldHandleVolumeKeys(): Boolean =
        settings.volumeKeyNavigation &&
            settings.mode != ReadingMode.WORDS &&
            sheet == null &&
            book != null &&
            publication != null &&
            navigator != null

    override fun onKeyDown(keyCode: Int, event: AndroidKeyEvent): Boolean {
        if (shouldHandleVolumeKeys() &&
            (keyCode == AndroidKeyEvent.KEYCODE_VOLUME_DOWN ||
                keyCode == AndroidKeyEvent.KEYCODE_VOLUME_UP)
        ) {
            if (event.repeatCount == 0) {
                turnPage(forward = keyCode == AndroidKeyEvent.KEYCODE_VOLUME_DOWN)
            }
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: AndroidKeyEvent): Boolean {
        if (shouldHandleVolumeKeys() &&
            (keyCode == AndroidKeyEvent.KEYCODE_VOLUME_DOWN ||
                keyCode == AndroidKeyEvent.KEYCODE_VOLUME_UP)
        ) {
            return true
        }
        return super.onKeyUp(keyCode, event)
    }

    override fun onPause() {
        playing = false
        if (sheet == ReaderSheet.INFO) info.invalidate()
        chat?.flushCoverage()
        super.onPause()
    }

    override fun onDestroy() {
        super.onDestroy()
        publication?.close()
    }

    @OptIn(ExperimentalMaterial3Api::class)
    @Composable
    private fun Reader() {
        val palette = settings.palette
        val entry = book
        val opened = publication
        val active = navigator
        val epubPosition = active?.currentLocator?.collectAsState()?.value
        val wordsMode = settings.mode == ReadingMode.WORDS
        val current = if (wordsMode) word?.locator ?: wordStart else epubPosition
        LaunchedEffect(playing, word, settings.wordsPerMinute, sheet) {
            if (sheet != null) playing = false
            val displayed = word
            if (wordsMode && playing && displayed != null && sheet == null) {
                delay(wordDelayMillis(displayed.text, settings.wordsPerMinute))
                if (playing && sheet == null) advanceWord()
            }
        }
        val progress = (current?.locations?.totalProgression ?: 0.0).toFloat().coerceIn(0f, 1f)
        val chapter = remember(opened, current) { currentChapter(opened?.tableOfContents.orEmpty(), current) }
        var pendingProgress by remember { mutableStateOf<Float?>(null) }
        var seeking by remember { mutableStateOf(false) }
        LaunchedEffect(controls, sheet, pendingProgress != null) {
            if (controls && sheet == null && pendingProgress == null) {
                delay(5_000)
                controls = false
            }
        }
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        val marginTapInteraction = remember { MutableInteractionSource() }
        Box(
            Modifier.fillMaxSize()
                .background(palette.background)
                .safeDrawingPadding()
                .then(
                    if (!wordsMode && active != null && (settings.topMargin > 0 || settings.bottomMargin > 0)) {
                        Modifier.clickable(
                            interactionSource = marginTapInteraction,
                            indication = null,
                        ) { controls = !controls }
                    } else Modifier,
                ),
        ) {
            if (entry == null || opened == null) {
                Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(stringResource(if (failed) R.string.open_error else R.string.opening), color = palette.ink)
                    if (failed) TextButton(onClick = { finish() }) {
                        Text(stringResource(R.string.back), color = palette.ink)
                    }
                }
            } else {
                AndroidView(
                    factory = { context -> FragmentContainerView(context).apply {
                        id = navigatorId
                        post { if (isAttachedToWindow && !supportFragmentManager.isStateSaved && navigator == null) {
                            attach(this, entry, opened)
                        } }
                    } },
                    modifier = if (wordsMode) Modifier.fillMaxSize().alpha(0f).clearAndSetSemantics { }
                        else Modifier.fillMaxSize().padding(
                            top = settings.topMargin.dp,
                            bottom = settings.bottomMargin.dp,
                        ),
                )
                if (wordsMode) {
                    WordStageScreen(
                        palette = palette,
                        settings = settings,
                        title = entry.title,
                        progress = progress,
                        word = word,
                        playing = playing,
                        playingStarted = playingStarted,
                        loading = wordLoading,
                        finished = wordFinished,
                        failed = wordFailed,
                        onBack = { finish() },
                        onToggle = ::toggleWords,
                        onSpeed = ::changeSpeed,
                        onOpenSettings = { sheet = ReaderSheet.SETTINGS },
                        onInfo = ::openInfo,
                        onToText = { returnToText(ReadingMode.SCROLL) },
                    )
                }
                if (!wordsMode && sheet == ReaderSheet.SETTINGS) {
                    when (activeSlider) {
                        ActiveReaderSlider.TOP_MARGIN -> Box(
                            Modifier.align(Alignment.TopCenter)
                                .fillMaxWidth()
                                .padding(top = settings.topMargin.dp)
                                .height(1.dp)
                                .background(palette.accent.copy(alpha = 0.7f)),
                        )
                        ActiveReaderSlider.BOTTOM_MARGIN -> Box(
                            Modifier.align(Alignment.BottomCenter)
                                .fillMaxWidth()
                                .padding(bottom = settings.bottomMargin.dp)
                                .height(1.dp)
                                .background(palette.accent.copy(alpha = 0.7f)),
                        )
                        else -> Unit
                    }
                }
                val showControls = !wordsMode && controls && active != null && sheet != ReaderSheet.SETTINGS
                AnimatedVisibility(showControls, Modifier.align(Alignment.TopCenter),
                    enter = fadeIn(tween(150)), exit = fadeOut(tween(150))) {
                    Row(
                        Modifier.fillMaxWidth()
                            .background(Brush.verticalGradient(listOf(palette.background, palette.background, Color.Transparent)))
                            .padding(start = 8.dp, end = 16.dp, top = 4.dp, bottom = 16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        ReaderBackButton(palette.ink) { finish() }
                        Text(entry.title, Modifier.weight(1f), color = palette.ink,
                            maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium)
                    }
                }
                AnimatedVisibility(showControls, Modifier.align(Alignment.BottomCenter),
                    enter = fadeIn(tween(150)), exit = fadeOut(tween(150))) {
                    Column(
                        Modifier.fillMaxWidth()
                            .background(Brush.verticalGradient(listOf(Color.Transparent, palette.background, palette.background)))
                            .padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 8.dp),
                    ) {
                        val progressDescription = stringResource(R.string.reading_progress)
                        Slider(
                            value = pendingProgress ?: progress,
                            modifier = Modifier.fillMaxWidth().semantics { contentDescription = progressDescription },
                            enabled = showControls && !seeking,
                            onValueChange = { pendingProgress = it },
                            onValueChangeFinished = {
                                pendingProgress?.let { target ->
                                    seeking = true
                                    lifecycleScope.launch {
                                        try {
                                            val previous = active?.currentLocator?.value
                                            val destination = opened.locateProgression(target.toDouble())
                                            if (destination != null && !wordsMode && settings.mode != ReadingMode.WORDS && goTo(destination)) {
                                                withTimeoutOrNull(1_000) {
                                                    active?.currentLocator?.first { it != previous }
                                                }
                                            }
                                        } finally {
                                            pendingProgress = null
                                            seeking = false
                                        }
                                    }
                                }
                            },
                            colors = readerSliderColors(palette.ink),
                        )
                        val percent = ((pendingProgress ?: progress) * 100).roundToInt()
                        val chapterTitle = if (pendingProgress == null) {
                            chapter?.title?.takeIf { it.isNotBlank() } ?: current?.title?.takeIf { it.isNotBlank() }
                        } else null
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(
                                if (chapterTitle == null) stringResource(R.string.progress, percent)
                                else stringResource(R.string.progress_with_chapter, percent, chapterTitle),
                                Modifier.weight(1f), color = palette.ink,
                                style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            )
                            ReaderButton(R.string.info_title, palette.ink, ::openInfo)
                        }
                        ReaderActions(palette.ink) { action ->
                            sheet = action
                        }
                    }
                }
                val panel = sheet
                if (panel != null) {
                    val isSettings = panel == ReaderSheet.SETTINGS
                    val sliderDragging = isSettings && activeSlider != null
                    val sheetContainerColor by animateColorAsState(
                        targetValue = if (sliderDragging) Color.Transparent else palette.background,
                        animationSpec = tween(140),
                        label = "reader sheet container",
                    )
                    val handleAlpha by animateFloatAsState(
                        targetValue = if (sliderDragging) 0f else 1f,
                        animationSpec = tween(140),
                        label = "reader sheet handle",
                    )
                    ModalBottomSheet(
                        onDismissRequest = {
                            if (panel == ReaderSheet.INFO) info.invalidate()
                            if (panel == ReaderSheet.CHAT) {
                                chat?.onClose()
                                controls = false
                            }
                            activeSlider = null
                            sheet = null
                        },
                        scrimColor = if (isSettings) Color.Transparent else BottomSheetDefaults.ScrimColor,
                        containerColor = sheetContainerColor,
                        contentColor = palette.ink,
                        sheetState = sheetState,
                        dragHandle = {
                            Box(Modifier.graphicsLayer { alpha = handleAlpha }) {
                                BottomSheetDefaults.DragHandle(color = palette.ink.copy(alpha = 0.24f))
                            }
                        },
                    ) {
                        if (panel == ReaderSheet.CHAT) {
                            chat?.let { session ->
                                BookChatSheet(session.ui, palette, session::question,
                                    session::togglePreview, session::send, session::cancel,
                                    onProfile = { chatProfile.launch(ProfileActivity.aiSettingsIntent(this@ReaderActivity)) },
                                    session = session)
                            }
                        } else if (panel == ReaderSheet.INFO) {
                            InfothequeSheet(info, palette, paragraph = { point ->
                                val blocks = chat?.infothequeIndex?.blocks.orEmpty()
                                blocks.indexOfFirst { it.resource == point.resource && it.block == point.block } + 1
                            }, retry = ::loadInfo, close = {
                                info.invalidate()
                                sheet = null
                            })
                        } else if (panel == ReaderSheet.SETTINGS) {
                            ReadingSettingsPanel(
                                settings = settings,
                                palette = palette,
                                selectedTab = settingsTab,
                                activeSlider = activeSlider,
                                onSelectTab = {
                                    activeSlider = null
                                    settingsTab = it
                                },
                                onActiveSliderChange = { slider, dragging ->
                                    if (dragging) activeSlider = slider
                                    else if (activeSlider == slider) activeSlider = null
                                },
                                selectMode = ::selectMode,
                                update = ::updateSettings,
                            )
                        } else {
                            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
                                .padding(start = 16.dp, end = 16.dp, bottom = 24.dp)) {
                                Text(stringResource(panel.title), style = MaterialTheme.typography.titleLarge)
                                when (panel) {
                                    ReaderSheet.CONTENTS -> Contents(opened.tableOfContents, chapter, palette) { link ->
                                        val moved = if (wordsMode) opened.locatorFromLink(link)?.let(::goTo) == true
                                        else {
                                            chat?.clearInfothequePage()
                                            active?.go(link) == true
                                        }
                                        if (moved) { sheet = null; controls = false }
                                    }
                                    ReaderSheet.NOTES, ReaderSheet.BOOKMARKS -> {
                                        if (panel == ReaderSheet.BOOKMARKS) {
                                            ReaderButton(R.string.add_bookmark, palette.ink) {
                                                current?.let { saveMark(it, null) }
                                            }
                                        }
                                        val visible = marks.filter { (it.note != null) == (panel == ReaderSheet.NOTES) }
                                        if (visible.isEmpty()) Text(stringResource(R.string.no_marks), Modifier.padding(vertical = 16.dp))
                                        visible.forEach { mark ->
                                            val label = mark.quote?.takeIf { it.isNotBlank() } ?: mark.locator.title
                                                ?: stringResource(R.string.progress, ((mark.locator.locations.totalProgression ?: 0.0) * 100).roundToInt())
                                            ReadingMarkRow(mark.note, label, palette) {
                                                if (goTo(mark.locator)) { sheet = null; controls = false }
                                            }
                                        }
                                    }
                                    ReaderSheet.EDIT_NOTE -> selection?.let { locator ->
                                        var note by remember(locator) { mutableStateOf("") }
                                        locator.text.highlight?.takeIf { it.isNotBlank() }?.let { quote ->
                                            Text(quote, Modifier.fillMaxWidth().padding(vertical = 12.dp)
                                                .background(palette.accent.copy(alpha = 0.12f), MaterialTheme.shapes.medium)
                                                .padding(12.dp), color = palette.ink,
                                                style = MaterialTheme.typography.bodyLarge,
                                                maxLines = 6, overflow = TextOverflow.Ellipsis)
                                        }
                                        OutlinedTextField(note, { note = it }, Modifier.fillMaxWidth(),
                                            label = { Text(stringResource(R.string.note)) }, minLines = 3)
                                        Button(onClick = {
                                            saveMark(locator, note.trim())
                                            selection = null
                                            sheet = null
                                        }, enabled = note.isNotBlank()) { Text(stringResource(R.string.save)) }
                                    }
                                    ReaderSheet.SETTINGS, ReaderSheet.CHAT, ReaderSheet.INFO -> Unit
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    companion object {
        const val BOOK_ID = "bookId"
        private const val NOTE_ACTION = 0x524401
        private const val BOOKMARK_ACTION = 0x524402
        private const val EXPLAIN_ACTION = 0x524403
        private const val STOPPED_WORD_ID = "stopped-word"
        private const val STOPPED_WORD_GROUP = "stopped-word"
        private const val READER_RELAYOUT_DELAY_MS = 120L
        private const val WORD_CENTER_TIMEOUT_MS = 8_000L
        private const val WORD_CENTER_RETRY_MS = 100L
        private const val WORD_CENTER_STABLE_CHECKS = 4
        private val CENTER_WORD_JS = """
            (function() {
              try {
                if (!window.readium || !readium.getDecorations) return false;
                var group = readium.getDecorations("stopped-word");
                var items = group && group.items;
                if (!items || !items.length) return false;
                var range = items[0].range;
                if (!range) return false;
                var rect = range.getBoundingClientRect();
                if (!rect || (!rect.height && !rect.width)) return false;
                var scroller = document.scrollingElement || document.documentElement;
                if (!scroller) return false;
                if (scroller.scrollHeight > window.innerHeight + 2) {
                  var target = rect.top + window.scrollY - (window.innerHeight - rect.height) / 2;
                  var max = scroller.scrollHeight - window.innerHeight;
                  scroller.scrollTop = Math.max(0, Math.min(target, max));
                }
                return true;
              } catch (e) {
                return false;
              }
            })();
        """.trimIndent()
    }
}

private enum class ReaderSheet(val title: Int) {
    CONTENTS(R.string.contents), BOOKMARKS(R.string.bookmarks), NOTES(R.string.notes),
    INFO(R.string.info_title),
    SETTINGS(R.string.reading_settings_title), EDIT_NOTE(R.string.note), CHAT(R.string.chat_title),
}

private fun currentChapter(links: List<Link>, locator: Locator?): Link? {
    locator ?: return null
    val href = locator.href.toString()
    val resource = href.substringBefore('#')
    fun flatten(entries: List<Link>): Sequence<Link> = sequence {
        entries.forEach { link ->
            yield(link)
            yieldAll(flatten(link.children))
        }
    }
    val candidates = flatten(links).filter { it.href.toString().substringBefore('#') == resource }.toList()
    val fragments = locator.locations.fragments + href.substringAfter('#', "")
    return candidates.firstOrNull { it.href.toString().substringAfter('#', "").let { anchor ->
        anchor.isNotEmpty() && anchor in fragments
    } } ?: candidates.singleOrNull { it.title != null && it.title == locator.title }
        ?: candidates.firstOrNull { it.href.toString() == resource }
        ?: candidates.singleOrNull()
}

@Composable
private fun Contents(links: List<Link>, chapter: Link?, palette: ReaderPalette, open: (Link) -> Unit) {
    links.forEach { link ->
        val isCurrent = link === chapter
        Box(
            Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(MaterialTheme.shapes.small)
                .background(if (isCurrent) palette.ink.copy(alpha = 0.08f) else Color.Transparent)
                .clickable(role = Role.Button) { open(link) }
                .then(if (isCurrent) Modifier.semantics { selected = true } else Modifier)
                .padding(horizontal = 12.dp, vertical = 8.dp),
            contentAlignment = Alignment.CenterStart,
        ) {
            Text(link.title ?: link.href.toString(), color = palette.ink, style = MaterialTheme.typography.bodyLarge,
                fontWeight = if (isCurrent) FontWeight.Medium else null)
        }
        if (link.children.isNotEmpty()) {
            Column(Modifier.padding(start = 16.dp)) { Contents(link.children, chapter, palette, open) }
        }
    }
}

@Composable
private fun ReadingMarkRow(note: String?, quote: String, palette: ReaderPalette, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(MaterialTheme.shapes.small)
            .clickable(role = Role.Button, onClick = onClick).padding(horizontal = 12.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        if (note == null) {
            Icon(painterResource(R.drawable.ic_reader_bookmark), null, tint = palette.accent)
            Text(quote, color = palette.ink, style = MaterialTheme.typography.bodyLarge)
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(note, color = palette.ink, style = MaterialTheme.typography.bodyLarge)
                Text(quote, color = palette.mutedInk, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

@Composable
private fun ReaderBackButton(ink: Color, onClick: () -> Unit) {
    IconButton(onClick = onClick) {
        Icon(painterResource(R.drawable.ic_arrow_back), stringResource(R.string.back), tint = ink)
    }
}

private val readerActions = listOf(
    ReaderSheet.CONTENTS to R.drawable.ic_reader_contents,
    ReaderSheet.BOOKMARKS to R.drawable.ic_reader_bookmark,
    ReaderSheet.NOTES to R.drawable.ic_reader_note,
    ReaderSheet.SETTINGS to R.drawable.ic_reader_settings,
)

@Composable
private fun ReaderActions(ink: Color, onClick: (ReaderSheet) -> Unit) {
    val labels = readerActions.map { (action, _) ->
        stringResource(if (action == ReaderSheet.SETTINGS) R.string.reading_settings else action.title)
    }
    val style = MaterialTheme.typography.labelMedium
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val gap = 8.dp
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val singleRowWidth = (constraints.maxWidth - with(density) { gap.roundToPx() } * 3) / 4
        val columns = if (singleRowWidth >= with(density) { 48.dp.roundToPx() } &&
            labels.all { measurer.measure(it, style = style, softWrap = false).size.width <= singleRowWidth }
        ) 4 else 2
        Column(verticalArrangement = Arrangement.spacedBy(gap)) {
            readerActions.indices.chunked(columns).forEach { indices ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(gap)) {
                    indices.forEach { index ->
                        val (action, icon) = readerActions[index]
                        Column(
                            Modifier.weight(1f).heightIn(min = 48.dp).clip(MaterialTheme.shapes.small)
                                .clickable(role = Role.Button) { onClick(action) }.padding(vertical = 4.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically),
                        ) {
                            Icon(painterResource(icon), null, Modifier.size(24.dp), tint = ink)
                            Text(labels[index], color = ink, style = style, textAlign = TextAlign.Center)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ReaderButton(label: Int, color: Color, onClick: () -> Unit) {
    TextButton(onClick = onClick, modifier = Modifier.heightIn(min = 48.dp)) {
        Text(stringResource(label), color = color, style = MaterialTheme.typography.labelMedium)
    }
}

private enum class ReadingMode(val label: Int) {
    SCROLL(R.string.mode_scroll),
    BOOK(R.string.mode_book),
    WORDS(R.string.mode_words),
}

private data class ReadingSettings(
    val palette: ReaderPalette = ReaderPalette.PAPER,
    val fontSize: Int = 18,
    val spacing: Int = 15,
    val margins: Int = 20,
    val topMargin: Int = 0,
    val bottomMargin: Int = 0,
    val brightness: Int = BRIGHTNESS_SYSTEM,
    val serif: Boolean = true,
    val mode: ReadingMode = ReadingMode.SCROLL,
    val resumeMode: ReadingMode = ReadingMode.SCROLL,
    val wordsPerMinute: Int = 300,
    val edgeTapNavigation: Boolean = true,
    val volumeKeyNavigation: Boolean = false,
) {
    fun preferences() = EpubPreferences(
        backgroundColor = EpubColor(palette.background.toArgb()),
        textColor = EpubColor(palette.ink.toArgb()),
        fontFamily = if (serif) FontFamily.SERIF else FontFamily.SANS_SERIF,
        fontSize = fontSize / 16.0,
        lineHeight = spacing / 10.0,
        pageMargins = margins / 20.0,
        publisherStyles = false,
        scroll = mode != ReadingMode.BOOK,
    )

    fun toJson(): JSONObject = JSONObject().put("palette", palette.name).put("fontSize", fontSize)
        .put("spacing", spacing).put("margins", margins)
        .put("topMargin", topMargin).put("bottomMargin", bottomMargin)
        .put("brightness", brightness)
        .put("serif", serif)
        .put("mode", mode.name).put("resumeMode", resumeMode.name)
        .put("wordsPerMinute", wordsPerMinute)
        .put("edgeTapNavigation", edgeTapNavigation)
        .put("volumeKeyNavigation", volumeKeyNavigation)

    companion object {
        fun from(json: JSONObject): ReadingSettings {
            val saved = ReadingMode.entries.find { it.name == json.optString("mode") } ?: ReadingMode.SCROLL
            val resume = ReadingMode.entries.find {
                it.name == json.optString("resumeMode") && it != ReadingMode.WORDS
            } ?: if (saved != ReadingMode.WORDS) saved else ReadingMode.SCROLL
            val rawBrightness = json.optInt("brightness", BRIGHTNESS_SYSTEM)
            val brightness = if (rawBrightness < 0) BRIGHTNESS_SYSTEM else {
                rawBrightness.coerceIn(MIN_READER_BRIGHTNESS, MAX_READER_BRIGHTNESS)
            }
            return ReadingSettings(
                palette = ReaderPalette.entries.find { it.name == json.optString("palette") } ?: ReaderPalette.PAPER,
                fontSize = json.optInt("fontSize", 18).coerceIn(14, 32),
                spacing = json.optInt("spacing", 15).coerceIn(12, 20),
                margins = json.optInt("margins", 20).coerceIn(0, 48),
                topMargin = json.optInt("topMargin", 0).coerceIn(0, 64),
                bottomMargin = json.optInt("bottomMargin", 0).coerceIn(0, 64),
                brightness = brightness,
                serif = json.optBoolean("serif", true),
                mode = saved,
                resumeMode = resume,
                wordsPerMinute = json.optInt("wordsPerMinute", 300).coerceIn(100, 700),
                edgeTapNavigation = json.optBoolean("edgeTapNavigation", true),
                volumeKeyNavigation = json.optBoolean("volumeKeyNavigation", false),
            )
        }
    }
}

/* ---------- Экран «По одному слову» ---------- */

@Composable
private fun WordStageScreen(
    palette: ReaderPalette,
    settings: ReadingSettings,
    title: String,
    progress: Float,
    word: ReadingWord?,
    playing: Boolean,
    playingStarted: Boolean,
    loading: Boolean,
    finished: Boolean,
    failed: Boolean,
    onBack: () -> Unit,
    onToggle: () -> Unit,
    onSpeed: (Int) -> Unit,
    onOpenSettings: () -> Unit,
    onInfo: () -> Unit,
    onToText: () -> Unit,
) {
    val message = when {
        loading -> stringResource(R.string.word_loading)
        failed -> stringResource(R.string.word_unavailable)
        finished -> stringResource(R.string.word_finished)
        else -> null
    }
    val canPlay = !loading && !failed && !finished && word != null
    Box(
        Modifier.fillMaxSize().background(palette.background)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onToggle,
            ),
    ) {
        Row(
            Modifier.align(Alignment.TopCenter).fillMaxWidth()
                .padding(start = 8.dp, end = 16.dp, top = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ReaderBackButton(palette.ink, onBack)
            Spacer(Modifier.weight(1f))
            Text(
                stringResource(R.string.word_caption, title, (progress * 100).roundToInt()),
                color = palette.mutedInk,
                style = MaterialTheme.typography.bodySmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.widthIn(max = 260.dp),
            )
        }
        Box(
            Modifier.align(Alignment.Center).fillMaxWidth().padding(horizontal = 24.dp).padding(bottom = 56.dp),
            contentAlignment = Alignment.Center,
        ) {
            if (message != null) {
                Text(
                    message,
                    color = palette.ink.copy(alpha = 0.72f),
                    style = MaterialTheme.typography.titleLarge,
                    textAlign = TextAlign.Center,
                )
            } else {
                WordStage(
                    text = word?.text.orEmpty(),
                    baseSize = settings.fontSize + 16,
                    serif = settings.serif,
                    color = palette.ink,
                )
            }
        }
        Column(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                .background(Brush.verticalGradient(listOf(Color.Transparent, palette.background.copy(alpha = 0.94f), palette.background)))
                .padding(start = 24.dp, end = 24.dp, top = 40.dp, bottom = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                HoldButton(
                    icon = R.drawable.ic_minus,
                    description = stringResource(R.string.speed_down),
                    color = palette.ink.copy(alpha = 0.08f),
                    contentColor = palette.ink,
                    enabled = settings.wordsPerMinute > 100,
                    modifier = Modifier.size(44.dp),
                    onStep = { onSpeed(-25) },
                )
                TextButton(
                    onClick = onOpenSettings,
                    modifier = Modifier.widthIn(min = 156.dp),
                ) {
                    Text(
                        stringResource(R.string.reading_speed, settings.wordsPerMinute),
                        color = palette.ink,
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
                HoldButton(
                    icon = R.drawable.ic_plus,
                    description = stringResource(R.string.speed_up),
                    color = palette.ink.copy(alpha = 0.08f),
                    contentColor = palette.ink,
                    enabled = settings.wordsPerMinute < 700,
                    modifier = Modifier.size(44.dp),
                    onStep = { onSpeed(25) },
                )
            }
            Spacer(Modifier.height(4.dp))
            Surface(
                onClick = onToggle,
                enabled = canPlay,
                shape = CircleShape,
                color = palette.accent,
                contentColor = palette.background,
                modifier = Modifier.size(64.dp).alpha(if (canPlay) 1f else 0.38f),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        painter = painterResource(if (playing) R.drawable.ic_pause else R.drawable.ic_play_arrow),
                        contentDescription = stringResource(
                            when {
                                playing -> R.string.word_pause
                                playingStarted -> R.string.word_resume
                                else -> R.string.word_play
                            },
                        ),
                        modifier = Modifier.size(28.dp),
                    )
                }
            }
            Spacer(Modifier.height(4.dp))
            ReaderButton(R.string.info_title, palette.ink, onInfo)
            TextButton(onClick = onToText) {
                Text(
                    stringResource(R.string.to_text),
                    color = palette.accent,
                    style = MaterialTheme.typography.labelLarge,
                )
            }
        }
    }
}

/** Крупное слово по центру: фиксированная высота в две строки и автоуменьшение длинных слов. */
@Composable
private fun WordStage(text: String, baseSize: Int, serif: Boolean, color: Color) {
    val family = if (serif) ComposeFontFamily.Serif else ComposeFontFamily.SansSerif
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val maxWidth = constraints.maxWidth
        val areaHeight = with(density) { (baseSize * 1.2f * 2).sp.toDp() }
        val fitted = remember(text, baseSize, serif, maxWidth) {
            val style = TextStyle(
                fontFamily = family,
                fontWeight = FontWeight.Medium,
                fontSize = baseSize.sp,
                lineHeight = (baseSize * 1.2f).sp,
            )
            val natural = measurer.measure(text, style = style, softWrap = false, maxLines = 1).size.width
            val scale = if (maxWidth > 0 && natural > maxWidth) (maxWidth.toFloat() / natural).coerceAtLeast(0.6f) else 1f
            style.copy(
                fontSize = (baseSize * scale).sp,
                lineHeight = (baseSize * scale * 1.2f).sp,
            )
        }
        Box(Modifier.fillMaxWidth().height(areaHeight), contentAlignment = Alignment.Center) {
            Text(
                text,
                style = fitted,
                color = color,
                textAlign = TextAlign.Center,
                maxLines = 1,
                overflow = TextOverflow.Visible,
            )
        }
    }
}

/* ---------- Настройки чтения ---------- */

private enum class SettingsTab(val label: Int) {
    TEXT(R.string.section_text),
    MARGINS(R.string.settings_tab_margins),
    READING(R.string.section_reading),
}

private enum class ActiveReaderSlider {
    SPACING,
    SIDE_MARGIN,
    TOP_MARGIN,
    BOTTOM_MARGIN,
    BRIGHTNESS,
    SPEED,
}

private fun ReadingSettings.canReset(tab: SettingsTab): Boolean = when (tab) {
    SettingsTab.TEXT -> palette != ReaderPalette.PAPER || fontSize != 18 || spacing != 15 || !serif
    SettingsTab.MARGINS -> margins != 20 || topMargin != 0 || bottomMargin != 0
    SettingsTab.READING -> brightness != BRIGHTNESS_SYSTEM || if (mode == ReadingMode.WORDS) {
        wordsPerMinute != 300
    } else {
        !edgeTapNavigation || volumeKeyNavigation
    }
}

private fun ReadingSettings.reset(tab: SettingsTab): ReadingSettings = when (tab) {
    SettingsTab.TEXT -> copy(
        palette = ReaderPalette.PAPER,
        fontSize = 18,
        spacing = 15,
        serif = true,
    )
    SettingsTab.MARGINS -> copy(
        margins = 20,
        topMargin = 0,
        bottomMargin = 0,
    )
    SettingsTab.READING -> if (mode == ReadingMode.WORDS) {
        copy(brightness = BRIGHTNESS_SYSTEM, wordsPerMinute = 300)
    } else {
        copy(brightness = BRIGHTNESS_SYSTEM, edgeTapNavigation = true, volumeKeyNavigation = false)
    }
}

@Composable
private fun ReadingSettingsPanel(
    settings: ReadingSettings,
    palette: ReaderPalette,
    selectedTab: SettingsTab,
    activeSlider: ActiveReaderSlider?,
    onSelectTab: (SettingsTab) -> Unit,
    onActiveSliderChange: (ActiveReaderSlider, Boolean) -> Unit,
    selectMode: (ReadingMode) -> Unit,
    update: (ReadingSettings) -> Unit,
) {
    val isDragging = activeSlider != null
    val chromeAlpha by animateFloatAsState(
        targetValue = if (isDragging) 0f else 1f,
        animationSpec = tween(140),
        label = "reader settings chrome",
    )
    fun sliderAlpha(slider: ActiveReaderSlider): Float =
        if (!isDragging || activeSlider == slider) 1f else 0f

    val canReset = settings.canReset(selectedTab)

    // Фиксированная компактная высота во всех вкладках: сверху видна живая страница книги,
    // а при переключении вкладок якоря ModalBottomSheet не прыгают.
    Column(Modifier.fillMaxWidth().fillMaxHeight(0.48f)) {
        Row(
            Modifier.fillMaxWidth()
                .padding(start = 20.dp, end = 12.dp, top = 2.dp)
                .graphicsLayer { alpha = chromeAlpha },
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                stringResource(R.string.reading_settings_title),
                style = MaterialTheme.typography.titleLarge,
            )
            TextButton(
                enabled = !isDragging && canReset,
                onClick = { update(settings.reset(selectedTab)) },
                colors = ButtonDefaults.textButtonColors(
                    contentColor = palette.accent,
                    disabledContentColor = palette.mutedInk.copy(alpha = 0.45f),
                ),
            ) {
                Text(stringResource(R.string.settings_reset), style = MaterialTheme.typography.labelLarge)
            }
        }
        SingleChoiceSegmentedButtonRow(
            Modifier.fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(top = 6.dp, bottom = 6.dp)
                .graphicsLayer { alpha = chromeAlpha },
        ) {
            SettingsTab.entries.forEachIndexed { index, tab ->
                SegmentedButton(
                    selected = selectedTab == tab,
                    onClick = { onSelectTab(tab) },
                    shape = SegmentedButtonDefaults.itemShape(index = index, count = SettingsTab.entries.size),
                    colors = SegmentedButtonDefaults.colors(
                        activeContainerColor = palette.ink.copy(alpha = 0.10f),
                        activeContentColor = palette.ink,
                        activeBorderColor = palette.ink.copy(alpha = 0.28f),
                        inactiveContainerColor = Color.Transparent,
                        inactiveContentColor = palette.ink.copy(alpha = 0.72f),
                        inactiveBorderColor = palette.ink.copy(alpha = 0.20f),
                    ),
                    label = { Text(stringResource(tab.label), maxLines = 1, style = MaterialTheme.typography.labelLarge) },
                )
            }
        }
        Column(
            Modifier.fillMaxWidth().weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 8.dp)
                .padding(top = 4.dp, bottom = 24.dp),
        ) {
            when (selectedTab) {
                SettingsTab.TEXT -> {
                    Column(
                        Modifier.fillMaxWidth()
                            .padding(horizontal = 12.dp)
                            .graphicsLayer { alpha = chromeAlpha },
                    ) {
                        ThemeRow(settings, palette) { update(settings.copy(palette = it)) }
                        Spacer(Modifier.height(10.dp))
                        Row(
                            Modifier.fillMaxWidth().heightIn(min = 48.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(stringResource(R.string.font_size_label), style = MaterialTheme.typography.bodyLarge)
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                HoldButton(
                                    icon = R.drawable.ic_minus,
                                    description = stringResource(R.string.decrease),
                                    color = palette.ink.copy(alpha = 0.08f),
                                    contentColor = palette.ink,
                                    enabled = settings.fontSize > 14,
                                    modifier = Modifier.size(40.dp),
                                    onStep = { update(settings.copy(fontSize = (settings.fontSize - 1).coerceIn(14, 32))) },
                                )
                                Text(
                                    stringResource(R.string.value_sp, settings.fontSize),
                                    Modifier.widthIn(min = 44.dp),
                                    style = MaterialTheme.typography.bodyLarge,
                                    textAlign = TextAlign.Center,
                                )
                                HoldButton(
                                    icon = R.drawable.ic_plus,
                                    description = stringResource(R.string.increase),
                                    color = palette.ink.copy(alpha = 0.08f),
                                    contentColor = palette.ink,
                                    enabled = settings.fontSize < 32,
                                    modifier = Modifier.size(40.dp),
                                    onStep = { update(settings.copy(fontSize = (settings.fontSize + 1).coerceIn(14, 32))) },
                                )
                            }
                        }
                    }
                    SettingSlider(
                        label = stringResource(R.string.spacing_label),
                        valueLabel = String.format(
                            androidx.compose.ui.text.intl.Locale.current.platformLocale,
                            "%.1f",
                            settings.spacing / 10.0,
                        ),
                        value = settings.spacing / 10f,
                        range = 1.2f..2.0f,
                        steps = 7,
                        palette = palette,
                        isActive = activeSlider == ActiveReaderSlider.SPACING,
                        contentAlpha = sliderAlpha(ActiveReaderSlider.SPACING),
                        onDraggingChanged = { onActiveSliderChange(ActiveReaderSlider.SPACING, it) },
                    ) { update(settings.copy(spacing = (it * 10).roundToInt().coerceIn(12, 20))) }
                    Column(
                        Modifier.fillMaxWidth()
                            .padding(horizontal = 12.dp)
                            .graphicsLayer { alpha = chromeAlpha },
                    ) {
                        Text(
                            stringResource(R.string.font_family),
                            Modifier.padding(top = 8.dp, bottom = 6.dp),
                            style = MaterialTheme.typography.bodyLarge,
                        )
                        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                            listOf(true to R.string.serif, false to R.string.sans).forEachIndexed { index, (serif, label) ->
                                SegmentedButton(
                                    selected = settings.serif == serif,
                                    onClick = { update(settings.copy(serif = serif)) },
                                    shape = SegmentedButtonDefaults.itemShape(index = index, count = 2),
                                    colors = SegmentedButtonDefaults.colors(
                                        activeContainerColor = palette.ink.copy(alpha = 0.10f),
                                        activeContentColor = palette.ink,
                                        activeBorderColor = palette.ink.copy(alpha = 0.28f),
                                        inactiveContainerColor = Color.Transparent,
                                        inactiveContentColor = palette.ink.copy(alpha = 0.72f),
                                        inactiveBorderColor = palette.ink.copy(alpha = 0.20f),
                                    ),
                                    label = { Text(stringResource(label), style = MaterialTheme.typography.labelLarge) },
                                )
                            }
                        }
                    }
                }
                SettingsTab.MARGINS -> {
                    val marginsEnabled = settings.mode != ReadingMode.WORDS
                    if (!marginsEnabled) {
                        Text(
                            stringResource(R.string.settings_margins_words_hint),
                            color = palette.mutedInk,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                                .graphicsLayer { alpha = chromeAlpha },
                        )
                    }
                    SettingSlider(
                        label = stringResource(R.string.settings_margin_side),
                        valueLabel = stringResource(R.string.value_dp, settings.margins),
                        value = settings.margins.toFloat(),
                        range = 0f..48f,
                        steps = 11,
                        palette = palette,
                        enabled = marginsEnabled,
                        isActive = activeSlider == ActiveReaderSlider.SIDE_MARGIN,
                        contentAlpha = sliderAlpha(ActiveReaderSlider.SIDE_MARGIN),
                        onDraggingChanged = { onActiveSliderChange(ActiveReaderSlider.SIDE_MARGIN, it) },
                    ) { update(settings.copy(margins = ((it / 4).roundToInt() * 4).coerceIn(0, 48))) }
                    SettingSlider(
                        label = stringResource(R.string.settings_margin_top),
                        valueLabel = stringResource(R.string.value_dp, settings.topMargin),
                        value = settings.topMargin.toFloat(),
                        range = 0f..64f,
                        steps = 15,
                        palette = palette,
                        enabled = marginsEnabled,
                        isActive = activeSlider == ActiveReaderSlider.TOP_MARGIN,
                        contentAlpha = sliderAlpha(ActiveReaderSlider.TOP_MARGIN),
                        onDraggingChanged = { onActiveSliderChange(ActiveReaderSlider.TOP_MARGIN, it) },
                    ) { update(settings.copy(topMargin = ((it / 4).roundToInt() * 4).coerceIn(0, 64))) }
                    SettingSlider(
                        label = stringResource(R.string.settings_margin_bottom),
                        valueLabel = stringResource(R.string.value_dp, settings.bottomMargin),
                        value = settings.bottomMargin.toFloat(),
                        range = 0f..64f,
                        steps = 15,
                        palette = palette,
                        enabled = marginsEnabled,
                        isActive = activeSlider == ActiveReaderSlider.BOTTOM_MARGIN,
                        contentAlpha = sliderAlpha(ActiveReaderSlider.BOTTOM_MARGIN),
                        onDraggingChanged = { onActiveSliderChange(ActiveReaderSlider.BOTTOM_MARGIN, it) },
                    ) { update(settings.copy(bottomMargin = ((it / 4).roundToInt() * 4).coerceIn(0, 64))) }
                }
                SettingsTab.READING -> {
                    Column(
                        Modifier.fillMaxWidth()
                            .padding(horizontal = 12.dp)
                            .graphicsLayer { alpha = chromeAlpha },
                    ) {
                        Text(
                            stringResource(R.string.reading_mode),
                            Modifier.padding(top = 2.dp, bottom = 6.dp),
                            style = MaterialTheme.typography.bodyLarge,
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            ReadingMode.entries.forEach { mode ->
                                val selected = settings.mode == mode
                                val chipLabel = if (mode == ReadingMode.WORDS) R.string.mode_words_short else mode.label
                                FilterChip(
                                    selected = selected,
                                    onClick = { selectMode(mode) },
                                    label = { Text(stringResource(chipLabel), maxLines = 1) },
                                    shape = RoundedCornerShape(10.dp),
                                    border = FilterChipDefaults.filterChipBorder(
                                        enabled = true,
                                        selected = selected,
                                        borderColor = palette.ink.copy(alpha = 0.20f),
                                        selectedBorderColor = palette.accent,
                                        borderWidth = 1.dp,
                                        selectedBorderWidth = 1.dp,
                                    ),
                                    colors = FilterChipDefaults.filterChipColors(
                                        containerColor = Color.Transparent,
                                        labelColor = palette.ink.copy(alpha = 0.72f),
                                        selectedContainerColor = palette.accent.copy(alpha = 0.16f),
                                        selectedLabelColor = palette.accent,
                                    ),
                                )
                            }
                        }
                    }
                    val context = LocalContext.current
                    val systemBrightness = remember(settings.brightness == BRIGHTNESS_SYSTEM) {
                        readSystemBrightnessPercent(context)
                    }
                    val isSystemBrightness = settings.brightness == BRIGHTNESS_SYSTEM
                    val brightnessValue = if (isSystemBrightness) systemBrightness else settings.brightness
                    SettingSlider(
                        label = stringResource(R.string.settings_brightness_label),
                        valueLabel = if (isSystemBrightness) {
                            stringResource(R.string.settings_brightness_system)
                        } else {
                            stringResource(R.string.settings_brightness_value, settings.brightness)
                        },
                        value = brightnessValue.toFloat(),
                        range = MIN_READER_BRIGHTNESS.toFloat()..MAX_READER_BRIGHTNESS.toFloat(),
                        steps = 0,
                        palette = palette,
                        isActive = activeSlider == ActiveReaderSlider.BRIGHTNESS,
                        contentAlpha = sliderAlpha(ActiveReaderSlider.BRIGHTNESS),
                        actionLabel = if (!isSystemBrightness) stringResource(R.string.settings_brightness_auto) else null,
                        onAction = if (!isSystemBrightness) {
                            { update(settings.copy(brightness = BRIGHTNESS_SYSTEM)) }
                        } else null,
                        onDraggingChanged = { onActiveSliderChange(ActiveReaderSlider.BRIGHTNESS, it) },
                    ) { update(settings.copy(brightness = it.roundToInt().coerceIn(MIN_READER_BRIGHTNESS, MAX_READER_BRIGHTNESS))) }
                    if (settings.mode == ReadingMode.WORDS) {
                        SettingSlider(
                            label = stringResource(R.string.speed_label),
                            valueLabel = stringResource(R.string.reading_speed, settings.wordsPerMinute),
                            value = settings.wordsPerMinute.toFloat(),
                            range = 100f..700f,
                            steps = 23,
                            palette = palette,
                            isActive = activeSlider == ActiveReaderSlider.SPEED,
                            contentAlpha = sliderAlpha(ActiveReaderSlider.SPEED),
                            onDraggingChanged = { onActiveSliderChange(ActiveReaderSlider.SPEED, it) },
                        ) { update(settings.copy(wordsPerMinute = ((it / 25).roundToInt() * 25).coerceIn(100, 700))) }
                    } else {
                        Column(
                            Modifier.fillMaxWidth()
                                .padding(horizontal = 12.dp)
                                .graphicsLayer { alpha = chromeAlpha },
                        ) {
                            Text(
                                stringResource(R.string.page_turning_label),
                                Modifier.padding(top = 12.dp, bottom = 2.dp),
                                style = MaterialTheme.typography.bodyLarge,
                            )
                            SettingSwitchRow(
                                label = stringResource(R.string.page_turn_edge_tap),
                                description = stringResource(R.string.page_turn_edge_tap_hint),
                                checked = settings.edgeTapNavigation,
                                palette = palette,
                            ) { update(settings.copy(edgeTapNavigation = it)) }
                            SettingSwitchRow(
                                label = stringResource(R.string.page_turn_volume_keys),
                                description = stringResource(R.string.page_turn_volume_keys_hint),
                                checked = settings.volumeKeyNavigation,
                                palette = palette,
                            ) { update(settings.copy(volumeKeyNavigation = it)) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ThemeRow(settings: ReadingSettings, palette: ReaderPalette, select: (ReaderPalette) -> Unit) {
    val labels = listOf(R.string.paper, R.string.sepia, R.string.night, R.string.black)
    Row(Modifier.fillMaxWidth().padding(top = 2.dp), horizontalArrangement = Arrangement.SpaceBetween) {
        ReaderPalette.entries.forEachIndexed { index, theme ->
            val selected = settings.palette == theme
            Column(
                Modifier.clip(RoundedCornerShape(12.dp))
                    .clickable { select(theme) }
                    .padding(2.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box(
                    Modifier.size(48.dp)
                        .then(if (selected) Modifier.border(2.dp, palette.accent, CircleShape) else Modifier)
                        .padding(4.dp)
                        .clip(CircleShape)
                        .background(theme.background)
                        .border(1.dp, theme.ink.copy(alpha = 0.22f), CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        stringResource(R.string.theme_sample),
                        color = theme.ink,
                        fontFamily = ComposeFontFamily.Serif,
                        fontSize = 15.sp,
                    )
                }
                Spacer(Modifier.height(3.dp))
                Text(
                    stringResource(labels[index]),
                    color = if (selected) palette.ink else palette.ink.copy(alpha = 0.72f),
                    style = MaterialTheme.typography.labelMedium,
                )
            }
        }
    }
}

@Composable
private fun SettingSlider(
    label: String,
    valueLabel: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    steps: Int,
    palette: ReaderPalette,
    enabled: Boolean = true,
    isActive: Boolean,
    contentAlpha: Float,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
    onDraggingChanged: (Boolean) -> Unit,
    onChange: (Float) -> Unit,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isDragged by interactionSource.collectIsDraggedAsState()
    val latestDraggingChanged by rememberUpdatedState(onDraggingChanged)
    LaunchedEffect(isDragged, enabled) {
        latestDraggingChanged(enabled && isDragged)
    }
    DisposableEffect(Unit) {
        onDispose { latestDraggingChanged(false) }
    }
    val backdrop by animateColorAsState(
        targetValue = if (isActive) palette.background.copy(alpha = 0.92f) else Color.Transparent,
        animationSpec = tween(140),
        label = "reader slider backdrop",
    )
    val backdropBorder by animateColorAsState(
        targetValue = if (isActive) palette.ink.copy(alpha = 0.14f) else Color.Transparent,
        animationSpec = tween(140),
        label = "reader slider border",
    )
    val shape = MaterialTheme.shapes.large
    val effectiveAlpha = contentAlpha * if (enabled) 1f else 0.45f
    Column(
        Modifier.fillMaxWidth()
            .padding(top = 4.dp)
            .graphicsLayer { alpha = effectiveAlpha }
            .clip(shape)
            .background(backdrop)
            .border(1.dp, backdropBorder, shape)
            .padding(horizontal = 12.dp, vertical = 4.dp),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(top = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(label, style = MaterialTheme.typography.bodyLarge)
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (actionLabel != null && onAction != null && !isActive) {
                    Text(
                        actionLabel,
                        color = palette.accent,
                        style = MaterialTheme.typography.labelMedium,
                        modifier = Modifier.clip(RoundedCornerShape(6.dp))
                            .background(palette.accent.copy(alpha = 0.12f))
                            .clickable(enabled = enabled, onClick = onAction)
                            .padding(horizontal = 8.dp, vertical = 3.dp),
                    )
                }
                Text(valueLabel, style = MaterialTheme.typography.bodyMedium, color = palette.ink.copy(alpha = 0.68f))
            }
        }
        Slider(
            value = value.coerceIn(range.start, range.endInclusive),
            onValueChange = onChange,
            enabled = enabled,
            valueRange = range,
            steps = steps,
            interactionSource = interactionSource,
            colors = readerSliderColors(palette.ink),
        )
    }
}

@Composable
private fun readerSliderColors(ink: Color) = SliderDefaults.colors(
    thumbColor = ink,
    activeTrackColor = ink,
    inactiveTrackColor = ink.copy(alpha = 0.16f),
    activeTickColor = Color.Transparent,
    inactiveTickColor = Color.Transparent,
)

/** Круглая кнопка с шагом: короткое касание меняет значение, удержание повторяет шаг. */
@Composable
private fun HoldButton(
    icon: Int,
    description: String,
    color: Color,
    contentColor: Color,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    onStep: () -> Unit,
) {
    val latestStep by rememberUpdatedState(onStep)
    val latestEnabled by rememberUpdatedState(enabled)
    Box(
        modifier.alpha(if (enabled) 1f else 0.38f)
            .clip(CircleShape)
            .background(color)
            .semantics(mergeDescendants = true) {
                role = Role.Button
                contentDescription = description
                onClick(label = description) {
                    if (enabled) onStep()
                    enabled
                }
            }
            .pointerInput(enabled) {
                if (!enabled) return@pointerInput
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    down.consume()
                    latestStep()
                    var wait = 350L
                    while (latestEnabled) {
                        val event = withTimeoutOrNull(wait) { awaitPointerEvent() }
                        if (event == null) {
                            latestStep()
                            wait = 120L
                        } else {
                            event.changes.forEach { it.consume() }
                            if (event.changes.any { !it.pressed }) break
                        }
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Icon(painterResource(icon), null, tint = contentColor, modifier = Modifier.size(22.dp))
    }
}

@Composable
private fun SettingSwitchRow(
    label: String,
    checked: Boolean,
    palette: ReaderPalette,
    description: String? = null,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        Modifier.fillMaxWidth()
            .heightIn(min = 48.dp)
            .clip(MaterialTheme.shapes.small)
            .toggleable(
                value = checked,
                role = Role.Switch,
                onValueChange = onCheckedChange,
            )
            .padding(vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(label, color = palette.ink, style = MaterialTheme.typography.bodyLarge)
            if (description != null) {
                Text(description, color = palette.mutedInk, style = MaterialTheme.typography.bodySmall)
            }
        }
        Switch(
            checked = checked,
            onCheckedChange = null,
            colors = SwitchDefaults.colors(
                checkedThumbColor = palette.background,
                checkedTrackColor = palette.accent,
                checkedBorderColor = palette.accent,
                uncheckedThumbColor = palette.mutedInk,
                uncheckedTrackColor = palette.ink.copy(alpha = 0.08f),
                uncheckedBorderColor = palette.ink.copy(alpha = 0.28f),
            ),
        )
    }
}
