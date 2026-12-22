package com.example.readly.feature.profile

import android.app.Application
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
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
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val model = ViewModelProvider(this)[ProfileViewModel::class.java]
        setContent { ReadlyTheme { ProfileScreen(model, ::finish) } }
    }
}

internal class ProfileViewModel(app: Application) : AndroidViewModel(app) {
    private val store = DeepSeekKeyStore(app)
    private val client = DeepSeekClient()
    private var probe: Job? = null
    var hasKey by mutableStateOf(false)
        private set
    var updating by mutableStateOf(false)
        private set
    var status by mutableIntStateOf(R.string.ai_loading)
        private set

    init { update { store.read() != null } }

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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ProfileScreen(model: ProfileViewModel, onBack: () -> Unit) {
    val context = LocalContext.current
    val themeSettings by AppThemeStore.observe(context).collectAsState()
    var draft by remember { mutableStateOf("") }
    val key = draft.trim()
    val invalid = key.isNotEmpty() && (key.length > 512 || key.any { it !in '!'..'~' })
    val focus = LocalFocusManager.current
    val scheme = MaterialTheme.colorScheme
    Scaffold(
        containerColor = scheme.background,
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.profile)) },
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
            Column(
                Modifier.widthIn(max = 640.dp)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = gutter)
                    .padding(top = 8.dp, bottom = 32.dp),
                verticalArrangement = Arrangement.spacedBy(24.dp),
            ) {
                AppearanceSection(themeSettings) { next ->
                    AppThemeStore.update(context, next)
                }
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
                PrivacySection()
            }
        }
    }
}

@Composable
private fun SettingsSection(
    title: Int,
    footnote: Int? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            stringResource(title),
            Modifier.padding(horizontal = 4.dp).semantics { heading() },
            style = MaterialTheme.typography.labelLarge,
            color = scheme.primary,
        )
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
    SettingsSection(
        title = R.string.appearance_title,
        footnote = R.string.appearance_reader_note,
    ) {
        ThemePreviewStrip()
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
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
        HorizontalDivider(color = scheme.outlineVariant.copy(alpha = 0.6f))
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(
                stringResource(R.string.appearance_palette),
                style = styles.titleMedium,
                color = scheme.onSurface,
            )
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                AppPalette.entries.forEach { palette ->
                    val label = when (palette) {
                        AppPalette.LIBRARY -> R.string.appearance_palette_library
                        AppPalette.PARCHMENT -> R.string.appearance_palette_parchment
                        AppPalette.ARCHIVE -> R.string.appearance_palette_archive
                        AppPalette.INK -> R.string.appearance_palette_ink
                    }
                    val isSelected = settings.palette == palette
                    val previewScheme = remember(palette, settings.mode, systemDark) {
                        AppThemeSettings(settings.mode, palette).colorScheme(systemDark)
                    }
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
                                .then(if (isSelected) Modifier.border(2.dp, scheme.primary, CircleShape) else Modifier)
                                .padding(4.dp)
                                .clip(CircleShape)
                                .background(previewScheme.background)
                                .border(1.dp, previewScheme.outlineVariant, CircleShape),
                            contentAlignment = Alignment.Center,
                        ) {
                            Box(
                                Modifier.size(18.dp)
                                    .clip(CircleShape)
                                    .background(previewScheme.primary),
                            )
                        }
                        Spacer(Modifier.height(6.dp))
                        Text(
                            stringResource(label),
                            style = styles.labelMedium,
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
private fun ThemePreviewStrip() {
    val scheme = MaterialTheme.colorScheme
    val styles = MaterialTheme.typography
    Row(
        Modifier.fillMaxWidth()
            .clip(MaterialTheme.shapes.medium)
            .background(scheme.background)
            .border(1.dp, scheme.outlineVariant.copy(alpha = 0.6f), MaterialTheme.shapes.medium)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(
            Modifier.size(width = 32.dp, height = 44.dp)
                .clip(MaterialTheme.shapes.extraSmall)
                .background(scheme.surfaceVariant)
                .border(1.dp, scheme.outlineVariant, MaterialTheme.shapes.extraSmall),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                painterResource(R.drawable.ic_launcher_monochrome),
                contentDescription = null,
                modifier = Modifier.size(22.dp),
                tint = scheme.onSurfaceVariant,
            )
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
    val label = when (mode) {
        AppThemeMode.SYSTEM -> R.string.appearance_mode_system
        AppThemeMode.LIGHT -> R.string.appearance_mode_light
        AppThemeMode.DARK -> R.string.appearance_mode_dark
        AppThemeMode.BLACK -> R.string.appearance_mode_black
    }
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
    Box(
        modifier.heightIn(min = 48.dp)
            .clip(MaterialTheme.shapes.medium)
            .background(container)
            .clickable(role = Role.RadioButton, onClick = onClick)
            .semantics { selected = isSelected }
            .padding(horizontal = 12.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            stringResource(label),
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
    val canSave = editingNewKey && !invalid && !model.updating
    val canCheck = model.hasKey && !model.updating && key.isEmpty() && model.status != R.string.ai_checking

    SettingsSection(
        title = R.string.ai_settings,
        footnote = R.string.ai_check_notice,
    ) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    stringResource(R.string.ai_model, DeepSeekClient.MODEL),
                    style = styles.titleMedium,
                    color = scheme.onSurface,
                )
            }
            Box(
                Modifier.clip(CircleShape)
                    .background(badge.container)
                    .padding(horizontal = 10.dp, vertical = 4.dp),
            ) {
                Text(
                    stringResource(badge.label),
                    style = styles.labelMedium,
                    color = badge.content,
                    maxLines = 1,
                )
            }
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
                    ) { Text(stringResource(R.string.ai_check)) }
                }
            } else {
                Button(
                    onClick = onCheck,
                    enabled = canCheck,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                ) { Text(stringResource(R.string.ai_check)) }
            }
        }
        Text(
            stringResource(model.status),
            Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            style = styles.bodyMedium,
            color = if (badge.isError) scheme.error else scheme.onSurfaceVariant,
        )
        if (model.hasKey) {
            HorizontalDivider(color = scheme.outlineVariant.copy(alpha = 0.6f))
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

private data class StatusBadge(
    val label: Int,
    val container: Color,
    val content: Color,
    val isError: Boolean = false,
)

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
    SettingsSection(title = R.string.privacy_title) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(stringResource(R.string.privacy_local_title), style = styles.titleMedium, color = scheme.onSurface)
            Text(stringResource(R.string.privacy_local_text), style = styles.bodyMedium, color = scheme.onSurfaceVariant)
        }
        HorizontalDivider(color = scheme.outlineVariant.copy(alpha = 0.6f))
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(stringResource(R.string.privacy_ai_title), style = styles.titleMedium, color = scheme.onSurface)
            Text(stringResource(R.string.privacy_ai_text), style = styles.bodyMedium, color = scheme.onSurfaceVariant)
        }
    }
}
