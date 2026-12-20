package dev.autom8.ui

import androidx.compose.runtime.*
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import dev.autom8.Autom8App
import kotlinx.coroutines.delay

/** Calls [onTick] every [periodMs] while the screen is showing; stops when Autom8 goes to the background. */
@Composable internal fun Polling(periodMs: Long, onTick: () -> Unit) {
    val owner = LocalLifecycleOwner.current
    val latest by rememberUpdatedState(onTick)
    LaunchedEffect(owner, periodMs) { owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) { while (true) { delay(periodMs); latest() } } }
}

/** The database's change counter, followed only while Autom8 is on screen (and caught up on return). */
@Composable internal fun rememberDbVersion(app: Autom8App): State<Long> {
    val owner = LocalLifecycleOwner.current
    return produceState(app.db.changes.value, owner) { owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) { app.db.changes.collect { value = it } } }
}
