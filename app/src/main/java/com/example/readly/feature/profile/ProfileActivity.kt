package com.example.readly.feature.profile

import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.readly.R
import com.example.readly.data.ai.DeepSeekCheck
import com.example.readly.data.ai.DeepSeekClient
import com.example.readly.data.ai.DeepSeekKeyStore
import com.example.readly.data.library.AppThemeStore
import com.example.readly.data.library.BookRepository
import com.example.readly.data.library.LibraryStatus
import com.example.readly.data.manga.MangaRepository
import com.example.readly.ui.theme.AppPalette
import com.example.readly.ui.theme.AppThemeMode
import com.example.readly.ui.theme.AppThemeSettings
import com.example.readly.ui.theme.ReadlyTheme
import com.example.readly.ui.theme.colorScheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class ProfileActivity : ComponentActivity() {
    private lateinit var model: ProfileViewModel

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        model = ViewModelProvider(this)[ProfileViewModel::class.java]
        val directAi = intent.getBooleanExtra(EXTRA_AI_SETTINGS, false)
        val version = packageManager.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(0)).versionName
        val updates = ViewModelProvider(this)[UpdateModel::class.java]
        setContent { ReadlyTheme { ProfileScreen(model, updates, version, directAi, ::finish) } }
    }

    override fun onResume() {
        super.onResume()
        model.refreshStats()
    }

    companion object {
        private const val EXTRA_AI_SETTINGS = "com.example.readly.profile.AI_SETTINGS"

        internal fun aiSettingsIntent(context: Context) = Intent(context, ProfileActivity::class.java)
            .putExtra(EXTRA_AI_SETTINGS, true)
    }
}

internal data class ProfileLibraryStats(
    val total: Int,
    val reading: Int,
    val completed: Int,
)

internal class ProfileViewModel(app: Application) : AndroidViewModel(app) {
    private val store = DeepSeekKeyStore(app)
    private val client = DeepSeekClient()
    private val books = BookRepository(app)
    private val manga = MangaRepository(app)
    private var probe: Job? = null
    private var statsJob: Job? = null

    var hasKey by mutableStateOf(false)
        private set
    var updating by mutableStateOf(false)
        private set
    var status by mutableIntStateOf(R.string.ai_loading)
        private set
    var stats by mutableStateOf<ProfileLibraryStats?>(null)
        private set

    init {
        update { store.read() != null }
        refreshStats()
    }

    fun refreshStats() {
        if (statsJob?.isActive == true) return
        statsJob = viewModelScope.launch {
            stats = withContext(Dispatchers.IO) {
                runCatching {
                    val catalog = books.catalog()
                    val series = manga.seriesList()
                    val readingManga = series.count {
                        it.chapters.isNotEmpty() &&
                            (it.lastChapterId != null || it.chapterPositions.isNotEmpty()) &&
                            it.completedChapterIds.size < it.chapters.size
                    }
                    val completedManga = series.count {
                        it.chapters.isNotEmpty() && it.completedChapterIds.size >= it.chapters.size
                    }
                    ProfileLibraryStats(
                        total = catalog.size + series.size,
                        reading = catalog.count { it.status == LibraryStatus.READING } + readingManga,
                        completed = catalog.count { it.status == LibraryStatus.COMPLETED } + completedManga,
                    )
                }.getOrNull()
            }
        }
    }

    fun save(key: String, onSaved: () -> Unit) = update(onSuccess = onSaved) {
        store.save(key)
        true
    }

    fun delete() = update {
        store.delete()
        false
    }

    private fun update(onSuccess: () -> Unit = {}, operation: () -> Boolean) {
        if (updating) return
        probe?.cancel()
        updating = true
        status = R.string.ai_loading
        viewModelScope.launch {
            try {
                hasKey = withContext(Dispatchers.IO) { operation() }
                status = if (hasKey) R.string.ai_unchecked else R.string.ai_missing
                onSuccess()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                status = R.string.ai_storage_error
            } finally {
                updating = false
            }
        }
    }

    fun check() {
        if (updating || !hasKey || probe?.isActive == true) return
        status = R.string.ai_checking
        probe = viewModelScope.launch {
            try {
                status = withContext(Dispatchers.IO) {
                    when (store.read()?.let(client::check)) {
                        null -> R.string.ai_missing
                        DeepSeekCheck.Ready -> R.string.ai_ready
                        DeepSeekCheck.Rejected -> R.string.ai_rejected
                        DeepSeekCheck.NoBalance -> R.string.ai_balance
                        DeepSeekCheck.RateLimited -> R.string.ai_rate_limit
                        DeepSeekCheck.Network -> R.string.ai_network
                        DeepSeekCheck.Unavailable -> R.string.ai_unavailable
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                status = R.string.ai_storage_error
            }
        }
    }
}

private enum class ProfilePage(
    val title: Int,
    val summary: Int? = null,
    val icon: Int? = null,
) {
    MENU(R.string.profile),
    APPEARANCE(R.string.appearance_title, R.string.profile_appearance_summary, R.drawable.ic_profile_palette),
    AI(R.string.ai_settings, R.string.profile_ai_summary, R.drawable.ic_profile_ai),
    PRIVACY(R.string.privacy_title, R.string.profile_privacy_summary, R.drawable.ic_profile_shield),
    ABOUT(R.string.profile_about, R.string.profile_about_summary, R.drawable.ic_profile_info),
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ProfileScreen(model: ProfileViewModel, updates: UpdateModel, version: String?, directAi: Boolean, onClose: () -> Unit) {
    val root = if (directAi) ProfilePage.AI else ProfilePage.MENU
    var page by rememberSaveable { mutableStateOf(root) }
    val onBack = { if (page == root) onClose() else page = root }
    BackHandler(enabled = page != root, onBack = onBack)
    val scheme = MaterialTheme.colorScheme
    Scaffold(
        containerColor = scheme.background,
        topBar = {
            TopAppBar(
                title = { Text(stringResource(page.title)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(painterResource(R.drawable.ic_arrow_back), stringResource(R.string.back))
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = scheme.background,
                    scrolledContainerColor = scheme.surfaceContainerLow,
                ),
            )
        },
    ) { padding ->
        BoxWithConstraints(
            Modifier.fillMaxSize().padding(padding).imePadding(),
            contentAlignment = Alignment.TopCenter,
        ) {
            val gutter = if (maxWidth >= 600.dp) 24.dp else 16.dp
            key(page) {
                Column(
                    Modifier.widthIn(max = 640.dp)
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = gutter)
                        .padding(top = 8.dp, bottom = 32.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    when (page) {
                        ProfilePage.MENU -> {
                            val context = LocalContext.current
                            val themeSettings by AppThemeStore.observe(context).collectAsState()
                            ProfileMenu(
                                stats = model.stats,
                                themeSettings = themeSettings,
                                aiStatus = model.status,
                                version = version,
                                onOpen = { page = it },
                            )
                        }
                        ProfilePage.APPEARANCE -> {
                            val context = LocalContext.current
                            val settings by AppThemeStore.observe(context).collectAsState()
                            AppearanceSection(settings) { AppThemeStore.update(context, it) }
                        }
                        ProfilePage.AI -> AiPage(model)
                        ProfilePage.PRIVACY -> PrivacySection()
                        ProfilePage.ABOUT -> {
                            AboutPage(version)
                            if (version != null) UpdatePanel(updates, version)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ProfileMenu(
    stats: ProfileLibraryStats?,
    themeSettings: AppThemeSettings,
    aiStatus: Int,
    version: String?,
    onOpen: (ProfilePage) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val systemDark = isSystemInDarkTheme()
    val activePreview = remember(themeSettings, systemDark) {
        themeSettings.colorScheme(systemDark)
    }
    val aiBadge = aiStatusBadge(aiStatus)

    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        ProfileHeroCard(stats = stats)

        ProfileMenuGroup(
            items = listOf(ProfilePage.APPEARANCE, ProfilePage.AI),
            onOpen = onOpen,
            trailing = { item ->
                when (item) {
                    ProfilePage.APPEARANCE -> DualToneSwatch(
                        background = activePreview.background,
                        surface = activePreview.surfaceContainerHighest,
                        accent = activePreview.primary,
                        ringColor = scheme.outlineVariant,
                        modifier = Modifier.size(20.dp),
                    )
                    ProfilePage.AI -> StatusPill(aiBadge)
                    else -> Unit
                }
            },
        )

        ProfileMenuGroup(
            items = listOf(ProfilePage.PRIVACY, ProfilePage.ABOUT),
            onOpen = onOpen,
            trailing = { item ->
                if (item == ProfilePage.ABOUT && !version.isNullOrBlank()) {
                    Text(
                        version,
                        style = MaterialTheme.typography.bodySmall,
                        color = scheme.onSurfaceVariant,
                    )
                }
            },
        )

        Text(
            stringResource(R.string.profile_local_footnote),
            modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
            style = MaterialTheme.typography.bodySmall,
            color = scheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun ProfileHeroCard(stats: ProfileLibraryStats?) {
    val scheme = MaterialTheme.colorScheme
    val styles = MaterialTheme.typography
    Column(
        Modifier.fillMaxWidth()
            .clip(MaterialTheme.shapes.large)
            .background(scheme.surfaceContainerLow)
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Box(
                Modifier.size(48.dp)
                    .clip(MaterialTheme.shapes.medium)
                    .background(scheme.primaryContainer),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    painterResource(R.drawable.ic_launcher_monochrome),
                    contentDescription = null,
                    modifier = Modifier.size(34.dp),
                    tint = scheme.onPrimaryContainer,
                )
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    stringResource(R.string.app_name),
                    style = styles.titleLarge,
                    color = scheme.onSurface,
                )
                Text(
                    stringResource(R.string.profile_hero_subtitle),
                    style = styles.bodySmall,
                    color = scheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (stats != null && stats.total > 0) {
            HorizontalDivider(color = scheme.outlineVariant.copy(alpha = 0.55f))
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ProfileStatColumn(
                    value = stats.total,
                    label = R.string.profile_stat_total,
                    modifier = Modifier.weight(1f),
                )
                Box(
                    Modifier.width(1.dp)
                        .height(28.dp)
                        .background(scheme.outlineVariant.copy(alpha = 0.55f)),
                )
                ProfileStatColumn(
                    value = stats.reading,
                    label = R.string.profile_stat_reading,
                    modifier = Modifier.weight(1f),
                )
                Box(
                    Modifier.width(1.dp)
                        .height(28.dp)
                        .background(scheme.outlineVariant.copy(alpha = 0.55f)),
                )
                ProfileStatColumn(
                    value = stats.completed,
                    label = R.string.profile_stat_completed,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
private fun ProfileStatColumn(value: Int, label: Int, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(
            value.toString(),
            style = MaterialTheme.typography.headlineSmall,
            color = scheme.onSurface,
        )
        Text(
            stringResource(label),
            style = MaterialTheme.typography.bodySmall,
            color = scheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun ProfileMenuGroup(
    items: List<ProfilePage>,
    onOpen: (ProfilePage) -> Unit,
    trailing: @Composable (ProfilePage) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    Column(
        Modifier.fillMaxWidth()
            .clip(MaterialTheme.shapes.large)
            .background(scheme.surfaceContainerLow),
    ) {
        items.forEachIndexed { index, item ->
            if (index > 0) {
                HorizontalDivider(
                    Modifier.padding(start = 72.dp, end = 16.dp),
                    color = scheme.outlineVariant.copy(alpha = 0.55f),
                )
            }
            Row(
                Modifier.fillMaxWidth()
                    .heightIn(min = 64.dp)
                    .clickable(role = Role.Button) { onOpen(item) }
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                item.icon?.let { iconRes ->
                    IconBadge(iconRes)
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        stringResource(item.title),
                        style = MaterialTheme.typography.titleMedium,
                        color = scheme.onSurface,
                    )
                    item.summary?.let {
                        Text(
                            stringResource(it),
                            style = MaterialTheme.typography.bodyMedium,
                            color = scheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    trailing(item)
                    Icon(
                        painterResource(R.drawable.ic_profile_chevron),
                        contentDescription = null,
                        tint = scheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun IconBadge(iconRes: Int) {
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
private fun AboutPage(version: String?) {
    val scheme = MaterialTheme.colorScheme
    val styles = MaterialTheme.typography
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(
            Modifier.fillMaxWidth()
                .clip(MaterialTheme.shapes.large)
                .background(scheme.surfaceContainerLow)
                .padding(horizontal = 24.dp, vertical = 32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Box(
                Modifier.size(72.dp)
                    .clip(MaterialTheme.shapes.large)
                    .background(scheme.primaryContainer),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    painterResource(R.drawable.ic_launcher_monochrome),
                    contentDescription = null,
                    modifier = Modifier.size(50.dp),
                    tint = scheme.onPrimaryContainer,
                )
            }
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    stringResource(R.string.app_name),
                    style = styles.headlineSmall,
                    color = scheme.onSurface,
                )
                Text(
                    stringResource(R.string.appearance_preview_subtitle),
                    style = styles.bodyMedium,
                    color = scheme.onSurfaceVariant,
                )
            }
            HorizontalDivider(
                Modifier.fillMaxWidth(0.5f),
                color = scheme.outlineVariant.copy(alpha = 0.55f),
            )
            Box(
                Modifier.clip(CircleShape)
                    .background(scheme.surfaceContainerHigh)
                    .padding(horizontal = 16.dp, vertical = 6.dp),
            ) {
                Text(
                    if (version.isNullOrBlank()) stringResource(R.string.profile_version_unavailable)
                    else stringResource(R.string.profile_version, version),
                    style = styles.labelLarge,
                    color = scheme.onSurface,
                )
            }
        }
        Text(
            stringResource(R.string.profile_about_description),
            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp),
            style = styles.bodySmall,
            color = scheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun AiPage(model: ProfileViewModel) {
    // An unsaved credential must not enter saved instance state.
    var draft by remember { mutableStateOf("") }
    val key = draft.trim()
    val invalid = key.isNotEmpty() && (key.length > 512 || key.any { it !in '!'..'~' })
    val focus = LocalFocusManager.current
    AiSection(
        model = model,
        draft = draft,
        key = key,
        invalid = invalid,
        onDraft = { if (it.length <= 1024) draft = it },
        onSave = { focus.clearFocus(); model.save(key) { draft = "" } },
        onCheck = { focus.clearFocus(); model.check() },
        onDelete = { focus.clearFocus(); draft = ""; model.delete() },
    )
}

@Composable
private fun SettingsSection(
    footnote: Int? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Column(
            Modifier.fillMaxWidth()
                .clip(MaterialTheme.shapes.large)
                .background(scheme.surfaceContainerLow)
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
            content = content,
        )
        if (footnote != null) {
            Text(
                stringResource(footnote),
                Modifier.padding(horizontal = 4.dp),
                style = MaterialTheme.typography.bodySmall,
                color = scheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun AppearanceSection(
    settings: AppThemeSettings,
    onUpdate: (AppThemeSettings) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val styles = MaterialTheme.typography
    val systemDark = isSystemInDarkTheme()
    val currentModeLabel = stringResource(modeLabelRes(settings.mode))
    val currentPaletteLabel = stringResource(paletteLabelRes(settings.palette))

    SettingsSection(footnote = R.string.appearance_reader_note) {
        ThemePreviewStrip()
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(
                stringResource(R.string.appearance_mode),
                style = styles.titleMedium,
                color = scheme.onSurface,
            )
            val rows = listOf(
                listOf(AppThemeMode.SYSTEM, AppThemeMode.LIGHT),
                listOf(AppThemeMode.DARK, AppThemeMode.BLACK),
            )
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                rows.forEach { pair ->
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        pair.forEach { mode ->
                            ModeTile(
                                mode = mode,
                                isSelected = settings.mode == mode,
                                modifier = Modifier.weight(1f),
                                onClick = { onUpdate(settings.copy(mode = mode)) },
                            )
                        }
                    }
                }
            }
        }
        HorizontalDivider(color = scheme.outlineVariant.copy(alpha = 0.55f))
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    stringResource(R.string.appearance_palette),
                    style = styles.titleMedium,
                    color = scheme.onSurface,
                )
                Text(
                    stringResource(R.string.appearance_current_summary, currentModeLabel, currentPaletteLabel),
                    style = styles.bodySmall,
                    color = scheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                AppPalette.entries.forEach { palette ->
                    val isSelected = settings.palette == palette
                    val previewScheme = remember(palette, settings.mode, systemDark) {
                        AppThemeSettings(settings.mode, palette).colorScheme(systemDark)
                    }
                    val ringColor by animateColorAsState(
                        targetValue = if (isSelected) scheme.primary else Color.Transparent,
                        animationSpec = tween(150),
                        label = "palette ring",
                    )
                    Column(
                        Modifier.weight(1f)
                            .clip(MaterialTheme.shapes.medium)
                            .clickable(role = Role.RadioButton) { onUpdate(settings.copy(palette = palette)) }
                            .semantics { selected = isSelected }
                            .padding(vertical = 4.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Box(
                            Modifier.size(52.dp)
                                .border(2.dp, ringColor, CircleShape)
                                .padding(4.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            DualToneSwatch(
                                background = previewScheme.background,
                                surface = previewScheme.surfaceContainerHighest,
                                accent = previewScheme.primary,
                                ringColor = previewScheme.outlineVariant,
                                modifier = Modifier.fillMaxSize(),
                            )
                        }
                        Spacer(Modifier.height(6.dp))
                        Text(
                            stringResource(paletteLabelRes(palette)),
                            style = styles.labelMedium.copy(
                                fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                            ),
                            color = if (isSelected) scheme.onSurface else scheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun DualToneSwatch(
    background: Color,
    surface: Color,
    accent: Color,
    ringColor: Color,
    modifier: Modifier = Modifier,
) {
    Canvas(
        modifier
            .clip(CircleShape)
            .border(1.dp, ringColor, CircleShape),
    ) {
        val diameter = size.minDimension
        val topLeft = Offset((size.width - diameter) / 2f, (size.height - diameter) / 2f)
        val circleSize = Size(diameter, diameter)
        drawCircle(color = background)
        drawArc(
            color = surface,
            startAngle = 0f,
            sweepAngle = 180f,
            useCenter = true,
            topLeft = topLeft,
            size = circleSize,
        )
        drawCircle(
            color = accent,
            radius = diameter * 0.23f,
        )
    }
}

@Composable
private fun ThemePreviewStrip() {
    val scheme = MaterialTheme.colorScheme
    val styles = MaterialTheme.typography
    Row(
        Modifier.fillMaxWidth()
            .clip(MaterialTheme.shapes.medium)
            .background(scheme.background)
            .border(1.dp, scheme.outlineVariant.copy(alpha = 0.55f), MaterialTheme.shapes.medium)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // Two miniature covers illustrating paper surface, border, and copper reading mark.
        Box(Modifier.size(width = 48.dp, height = 46.dp)) {
            Box(
                Modifier.size(width = 28.dp, height = 40.dp)
                    .align(Alignment.BottomEnd)
                    .clip(MaterialTheme.shapes.extraSmall)
                    .background(scheme.surfaceContainerHighest)
                    .border(1.dp, scheme.outlineVariant, MaterialTheme.shapes.extraSmall),
            )
            Box(
                Modifier.size(width = 32.dp, height = 44.dp)
                    .align(Alignment.CenterStart)
                    .clip(MaterialTheme.shapes.extraSmall)
                    .background(scheme.surfaceVariant)
                    .border(1.dp, scheme.outlineVariant, MaterialTheme.shapes.extraSmall),
            ) {
                Box(
                    Modifier.size(width = 6.dp, height = 14.dp)
                        .align(Alignment.TopEnd)
                        .padding(end = 1.dp)
                        .background(scheme.tertiary),
                )
                Icon(
                    painterResource(R.drawable.ic_launcher_monochrome),
                    contentDescription = null,
                    modifier = Modifier.size(20.dp).align(Alignment.Center),
                    tint = scheme.onSurfaceVariant,
                )
            }
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                stringResource(R.string.appearance_preview_title),
                style = styles.titleMedium,
                color = scheme.onBackground,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                stringResource(R.string.appearance_preview_subtitle),
                style = styles.bodySmall,
                color = scheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Box(
            Modifier.clip(CircleShape)
                .background(scheme.primaryContainer)
                .padding(horizontal = 12.dp, vertical = 6.dp),
        ) {
            Text(
                stringResource(R.string.appearance_preview_action),
                style = styles.labelMedium,
                color = scheme.onPrimaryContainer,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun ModeTile(
    mode: AppThemeMode,
    isSelected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val container by animateColorAsState(
        targetValue = if (isSelected) scheme.primaryContainer else scheme.surfaceContainerHigh,
        animationSpec = tween(150),
        label = "mode tile bg",
    )
    val content by animateColorAsState(
        targetValue = if (isSelected) scheme.onPrimaryContainer else scheme.onSurface,
        animationSpec = tween(150),
        label = "mode tile fg",
    )
    Row(
        modifier.heightIn(min = 48.dp)
            .clip(MaterialTheme.shapes.medium)
            .background(container)
            .clickable(role = Role.RadioButton, onClick = onClick)
            .semantics { selected = isSelected }
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
    ) {
        if (isSelected) {
            Box(
                Modifier.size(8.dp)
                    .clip(CircleShape)
                    .background(scheme.primary),
            )
        }
        Text(
            stringResource(modeLabelRes(mode)),
            style = MaterialTheme.typography.labelLarge,
            color = content,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun AiSection(
    model: ProfileViewModel,
    draft: String,
    key: String,
    invalid: Boolean,
    onDraft: (String) -> Unit,
    onSave: () -> Unit,
    onCheck: () -> Unit,
    onDelete: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val styles = MaterialTheme.typography
    val badge = aiStatusBadge(model.status)
    val editingNewKey = key.isNotEmpty()
    val checking = model.status == R.string.ai_checking
    val canSave = editingNewKey && !invalid && !model.updating
    val canCheck = model.hasKey && !model.updating && key.isEmpty() && !checking

    SettingsSection(footnote = R.string.ai_check_notice) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            IconBadge(R.drawable.ic_profile_ai)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    stringResource(R.string.ai_model, DeepSeekClient.MODEL),
                    style = styles.titleMedium,
                    color = scheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            StatusPill(badge)
        }
        Text(
            stringResource(R.string.ai_key_explanation),
            style = styles.bodyMedium,
            color = scheme.onSurfaceVariant,
        )
        OutlinedTextField(
            value = draft,
            onValueChange = onDraft,
            modifier = Modifier.fillMaxWidth(),
            enabled = !model.updating,
            singleLine = true,
            isError = invalid,
            shape = MaterialTheme.shapes.small,
            label = { Text(stringResource(R.string.ai_key)) },
            placeholder = { if (model.hasKey) Text(stringResource(R.string.ai_key_mask)) },
            supportingText = if (invalid) ({ Text(stringResource(R.string.ai_key_invalid)) }) else null,
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
        )
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (editingNewKey || !model.hasKey) {
                Button(
                    onClick = onSave,
                    enabled = canSave,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                ) { Text(stringResource(R.string.ai_save_key)) }
                if (model.hasKey) {
                    FilledTonalButton(
                        onClick = onCheck,
                        enabled = canCheck,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    ) { CheckButtonContent(checking) }
                }
            } else {
                Button(
                    onClick = onCheck,
                    enabled = canCheck,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                ) { CheckButtonContent(checking) }
            }
        }
        Text(
            stringResource(model.status),
            Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            style = styles.bodyMedium,
            color = if (badge.isError) scheme.error else scheme.onSurfaceVariant,
        )
        if (model.hasKey) {
            HorizontalDivider(color = scheme.outlineVariant.copy(alpha = 0.55f))
            TextButton(
                onClick = onDelete,
                enabled = !model.updating,
                modifier = Modifier.heightIn(min = 48.dp),
                contentPadding = PaddingValues(horizontal = 4.dp),
            ) {
                Text(
                    stringResource(R.string.ai_delete_key),
                    color = if (model.updating) scheme.onSurfaceVariant else scheme.error,
                )
            }
        }
    }
}

@Composable
private fun CheckButtonContent(checking: Boolean) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (checking) {
            CircularProgressIndicator(
                modifier = Modifier.size(16.dp),
                strokeWidth = 2.dp,
            )
        }
        Text(stringResource(R.string.ai_check))
    }
}

private data class StatusBadge(
    val label: Int,
    val container: Color,
    val content: Color,
    val isError: Boolean = false,
)

@Composable
private fun StatusPill(badge: StatusBadge) {
    val container by animateColorAsState(
        targetValue = badge.container,
        animationSpec = tween(150),
        label = "status pill bg",
    )
    val content by animateColorAsState(
        targetValue = badge.content,
        animationSpec = tween(150),
        label = "status pill fg",
    )
    Box(
        Modifier.clip(CircleShape)
            .background(container)
            .padding(horizontal = 10.dp, vertical = 4.dp),
    ) {
        Text(
            stringResource(badge.label),
            style = MaterialTheme.typography.labelMedium,
            color = content,
            maxLines = 1,
        )
    }
}

@Composable
private fun aiStatusBadge(status: Int): StatusBadge {
    val scheme = MaterialTheme.colorScheme
    return when (status) {
        R.string.ai_ready -> StatusBadge(R.string.ai_status_ready, scheme.primaryContainer, scheme.onPrimaryContainer)
        R.string.ai_missing -> StatusBadge(R.string.ai_status_missing, scheme.surfaceContainerHighest, scheme.onSurfaceVariant)
        R.string.ai_unchecked -> StatusBadge(R.string.ai_status_unchecked, scheme.secondaryContainer, scheme.onSecondaryContainer)
        R.string.ai_checking -> StatusBadge(R.string.ai_status_checking, scheme.secondaryContainer, scheme.onSecondaryContainer)
        R.string.ai_loading -> StatusBadge(R.string.ai_status_loading, scheme.surfaceContainerHighest, scheme.onSurfaceVariant)
        else -> StatusBadge(R.string.ai_status_error, scheme.errorContainer, scheme.onErrorContainer, isError = true)
    }
}

@Composable
private fun PrivacySection() {
    val scheme = MaterialTheme.colorScheme
    val styles = MaterialTheme.typography
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        PrivacyCard(
            icon = R.drawable.ic_profile_shield,
            title = R.string.privacy_local_title,
            text = R.string.privacy_local_text,
        )
        PrivacyCard(
            icon = R.drawable.ic_profile_ai,
            title = R.string.privacy_ai_title,
            text = R.string.privacy_ai_text,
        )
        SettingsSection(footnote = R.string.privacy_kept_footnote) {
            Text(
                stringResource(R.string.privacy_kept_title),
                style = styles.titleMedium,
                color = scheme.onSurface,
            )
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                listOf(
                    R.string.privacy_kept_library,
                    R.string.privacy_kept_marks,
                    R.string.privacy_kept_infotheque,
                    R.string.privacy_kept_key,
                ).forEach { label ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Box(
                            Modifier.size(6.dp)
                                .clip(CircleShape)
                                .background(scheme.primary),
                        )
                        Text(
                            stringResource(label),
                            style = styles.bodyMedium,
                            color = scheme.onSurface,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PrivacyCard(icon: Int, title: Int, text: Int) {
    val scheme = MaterialTheme.colorScheme
    val styles = MaterialTheme.typography
    Row(
        Modifier.fillMaxWidth()
            .clip(MaterialTheme.shapes.large)
            .background(scheme.surfaceContainerLow)
            .padding(16.dp),
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        IconBadge(icon)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(stringResource(title), style = styles.titleMedium, color = scheme.onSurface)
            Text(stringResource(text), style = styles.bodyMedium, color = scheme.onSurfaceVariant)
        }
    }
}

private fun modeLabelRes(mode: AppThemeMode): Int = when (mode) {
    AppThemeMode.SYSTEM -> R.string.appearance_mode_system
    AppThemeMode.LIGHT -> R.string.appearance_mode_light
    AppThemeMode.DARK -> R.string.appearance_mode_dark
    AppThemeMode.BLACK -> R.string.appearance_mode_black
}

private fun paletteLabelRes(palette: AppPalette): Int = when (palette) {
    AppPalette.LIBRARY -> R.string.appearance_palette_library
    AppPalette.PARCHMENT -> R.string.appearance_palette_parchment
    AppPalette.ARCHIVE -> R.string.appearance_palette_archive
    AppPalette.INK -> R.string.appearance_palette_ink
}
