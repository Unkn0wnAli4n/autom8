package dev.autom8.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.outlined.LocalLibrary
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.autom8.Autom8App

/** The Add-ons tab: extra features installed from a file. They are made outside the app. */
@Composable internal fun AddonsScreen(modifier: Modifier, app: Autom8App, onMessage: (String) -> Unit) {
    Column(modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp, 10.dp, 16.dp, 128.dp)) {
        Text("Add-ons are extra features for Autom8. Install one from the Library tab or from a file.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        UserAddonsSection(app, onMessage)
    }
}
