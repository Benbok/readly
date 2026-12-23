package com.example.readly.feature.profile

import android.app.Application
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.viewModelScope
import com.example.readly.R
import com.example.readly.data.updates.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.io.File

internal class UpdateModel(app: Application) : AndroidViewModel(app) {
    private val updates = AppUpdates(app)
    var installedNotes by mutableStateOf<InstalledNotes?>(null)
        private set
    var result by mutableStateOf<UpdateCheck?>(null)
        private set
    var checking by mutableStateOf(false)
        private set
    var progress by mutableStateOf<Float?>(null)
        private set
    var apk by mutableStateOf<File?>(null)
        private set
    var error by mutableStateOf<Int?>(null)
        private set

    init { viewModelScope.launch { installedNotes = updates.installedNotes() } }

    fun check() {
        if (checking || progress != null) return
        checking = true
        error = null
        viewModelScope.launch {
            try {
                val next = updates.check()
                if (next != result) apk = null
                result = next
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { error = R.string.updates_check_failed }
            finally { checking = false }
        }
    }

    fun download(release: AppRelease) {
        if (checking || progress != null) return
        progress = 0f
        error = null
        viewModelScope.launch {
            try { apk = updates.download(release) { progress = it } }
            catch (e: CancellationException) { throw e }
            catch (_: InvalidUpdate) { error = R.string.updates_invalid }
            catch (_: Exception) { error = R.string.updates_download_failed }
            finally { progress = null }
        }
    }

    fun install(context: Context) {
        val file = apk ?: return
        error = null
        if (!file.isFile) {
            apk = null
            error = R.string.updates_install_failed
            return
        }
        try {
            if (!context.packageManager.canRequestPackageInstalls()) {
                context.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.fromParts("package", context.packageName, null)))
            } else {
                val uri = FileProvider.getUriForFile(context, "${context.packageName}.updates", file)
                context.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
            }
        } catch (_: RuntimeException) { error = R.string.updates_install_failed }
    }
}

@Composable
internal fun UpdatePanel(model: UpdateModel, installedVersion: String) {
    val context = LocalContext.current
    var canInstall by remember { mutableStateOf(false) }
    LifecycleResumeEffect(context) {
        canInstall = context.packageManager.canRequestPackageInstalls()
        onPauseOrDispose { }
    }
    var notes by remember { mutableStateOf(false) }
    val currentNotes = model.installedNotes
    val progress = model.progress
    val colors = MaterialTheme.colorScheme
    Surface(shape = MaterialTheme.shapes.large, color = colors.surfaceContainerLow, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.updates_title), style = MaterialTheme.typography.titleMedium)
            if (model.checking) {
                UpdateStatus(stringResource(R.string.updates_checking))
                LinearProgressIndicator(Modifier.fillMaxWidth())
            } else when (val result = model.result) {
                UpdateCheck.Current -> if (model.error == null) UpdateStatus(stringResource(R.string.updates_current))
                is UpdateCheck.MissingApk -> UpdateStatus(stringResource(R.string.updates_missing_apk, result.version))
                is UpdateCheck.Available -> {
                    Text(stringResource(R.string.updates_available, result.release.version), style = MaterialTheme.typography.titleSmall)
                    if (result.release.notes.isNotBlank()) ReleaseNotesText(result.release.notes, 200)
                    when {
                        progress != null -> {
                            UpdateStatus(stringResource(R.string.updates_downloading))
                            LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
                        }
                        model.apk != null -> {
                            UpdateStatus(stringResource(R.string.updates_ready))
                            if (!canInstall) UpdateStatus(stringResource(R.string.updates_allow_hint))
                            Button(onClick = { model.install(context) }) {
                                Text(stringResource(if (canInstall) R.string.updates_install else R.string.updates_allow_install))
                            }
                        }
                        else -> Button(onClick = { model.download(result.release) }) { Text(stringResource(R.string.updates_download)) }
                    }
                }
                null -> Unit
            }
            model.error?.let { Text(stringResource(it), Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = colors.error) }
            if (model.result is UpdateCheck.Available) {
                TextButton(onClick = model::check, enabled = !model.checking && progress == null) { Text(stringResource(R.string.updates_check)) }
            } else {
                FilledTonalButton(onClick = model::check, enabled = !model.checking && progress == null) { Text(stringResource(R.string.updates_check)) }
            }
            if (currentNotes != null) TextButton(onClick = { notes = true }) { Text(stringResource(R.string.updates_whats_new)) }
        }
    }
    if (notes && currentNotes != null) WhatsNewDialog(installedVersion, currentNotes.text) { notes = false }
}

@Composable
private fun UpdateStatus(text: String) = Text(text, Modifier.semantics { liveRegion = LiveRegionMode.Polite },
    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)

@Composable
internal fun WhatsNewDialog(version: String, text: String, close: () -> Unit) {
    AlertDialog(
        onDismissRequest = close,
        title = { Text(stringResource(R.string.updates_whats_new_version, version)) },
        text = { ReleaseNotesText(text, 300) },
        confirmButton = { TextButton(onClick = close) { Text(stringResource(R.string.updates_close)) } },
    )
}

@Composable
private fun ReleaseNotesText(text: String, maxHeight: Int) {
    val lines = remember(text) { text.lines().map { line -> if (line.startsWith("- ")) "• ${line.drop(2)}" else line }.joinToString("\n") }
    Text(lines, Modifier.fillMaxWidth().heightIn(max = maxHeight.dp).verticalScroll(rememberScrollState()),
        style = MaterialTheme.typography.bodyMedium)
}
