package com.example.readly.feature.library


import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import com.example.readly.R
import com.example.readly.data.library.MAX_LIBRARY_TITLE_LENGTH
import com.example.readly.data.library.normalizedLibraryTitle

@Composable
internal fun RenameLibraryItemDialog(
    itemKey: String,
    title: String,
    busy: Boolean,
    onDismiss: () -> Unit,
    onSave: (String) -> Unit,
) {
    var input by rememberSaveable(itemKey) { mutableStateOf(title) }
    val validated = normalizedLibraryTitle(input)
    val canSave = !busy && validated != null && validated != title
    val invalid = input != title && validated == null
    val save = { if (canSave && validated != null) onSave(validated) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.library_rename_title)) },
        text = {
            OutlinedTextField(
                value = input,
                onValueChange = { input = it },
                label = { Text(stringResource(R.string.library_rename_field)) },
                supportingText = {
                    Text(if (invalid) stringResource(R.string.library_rename_invalid, MAX_LIBRARY_TITLE_LENGTH)
                        else stringResource(R.string.library_rename_hint))
                },
                isError = invalid,
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { save() }),
                modifier = Modifier.fillMaxWidth(),
            )
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.book_delete_cancel)) }
        },
        confirmButton = {
            TextButton(onClick = save, enabled = canSave) { Text(stringResource(R.string.save)) }
        },
    )
}
