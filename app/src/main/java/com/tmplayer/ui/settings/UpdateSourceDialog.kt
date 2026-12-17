package com.tmplayer.ui.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier

/** Editor for the GitHub Releases repository used by the Android in-app updater. */
@Composable
internal fun UpdateSourceDialog(
    currentAddress: String,
    onDismiss: () -> Unit,
    onSave: (String) -> Boolean,
) {
    var address by remember(currentAddress) { mutableStateOf(currentAddress) }
    var invalid by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Update source") },
        text = {
            Column {
                OutlinedTextField(
                    value = address,
                    onValueChange = {
                        address = it
                        invalid = false
                    },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    label = { Text("GitHub Releases address") },
                    placeholder = { Text("https://github.com/owner/repository/releases") },
                    isError = invalid,
                    supportingText = {
                        Text(
                            if (invalid) "Enter a GitHub Releases URL or owner/repository."
                            else "Leave empty to use the built-in default source.",
                        )
                    },
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { if (!onSave(address)) invalid = true }) { Text("Save") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
    )
}
