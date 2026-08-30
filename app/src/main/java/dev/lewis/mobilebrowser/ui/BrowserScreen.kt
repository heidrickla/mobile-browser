package dev.lewis.mobilebrowser.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.lewis.mobilebrowser.BrowserViewModel
import dev.lewis.mobilebrowser.reader.ReaderState
import org.mozilla.geckoview.GeckoView

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BrowserScreen(viewModel: BrowserViewModel) {
    val engine = viewModel.engine

    val currentUrl by engine.currentUrl.collectAsStateWithLifecycle()
    val loading by engine.loading.collectAsStateWithLifecycle()
    val progress by engine.progress.collectAsStateWithLifecycle()
    val canGoBack by engine.canGoBack.collectAsStateWithLifecycle()
    val canGoForward by engine.canGoForward.collectAsStateWithLifecycle()
    val readerState by engine.readerState.collectAsStateWithLifecycle()

    var urlText by remember { mutableStateOf("") }
    var editing by remember { mutableStateOf(false) }
    var showSettings by remember { mutableStateOf(false) }

    val focusManager = LocalFocusManager.current

    // Track the live URL unless the user is mid-edit.
    LaunchedEffect(currentUrl) {
        if (!editing) urlText = currentUrl.takeIf { it != "about:blank" }.orEmpty()
    }

    BackHandler(enabled = canGoBack || readerState is ReaderState.Active) {
        engine.goBack()
    }

    Column(Modifier.fillMaxSize().background(Surface)) {

        // ------------------------------------------------------------ URL bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextField(
                value = urlText,
                onValueChange = { urlText = it },
                modifier = Modifier
                    .weight(1f)
                    .onFocusChanged { editing = it.isFocused },
                singleLine = true,
                placeholder = { Text("Search or enter address", color = Muted, fontSize = 14.sp) },
                textStyle = MaterialTheme.typography.bodyMedium.copy(fontSize = 14.sp),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                keyboardActions = KeyboardActions(onGo = {
                    viewModel.navigate(urlText)
                    focusManager.clearFocus()
                }),
                trailingIcon = {
                    IconButton(onClick = { if (loading) engine.stop() else engine.reload() }) {
                        Icon(
                            imageVector = if (loading) Icons.Filled.Close else Icons.Filled.Refresh,
                            contentDescription = if (loading) "Stop" else "Reload",
                            tint = Muted,
                        )
                    }
                },
                colors = TextFieldDefaults.colors(
                    focusedContainerColor = SurfaceRaised,
                    unfocusedContainerColor = SurfaceRaised,
                    focusedTextColor = OnSurface,
                    unfocusedTextColor = OnSurface,
                    focusedIndicatorColor = Color.Transparent,
                    unfocusedIndicatorColor = Color.Transparent,
                ),
            )
        }

        if (loading && progress in 1..99) {
            LinearProgressIndicator(
                progress = { progress / 100f },
                modifier = Modifier.fillMaxWidth().height(2.dp),
                color = Accent,
                trackColor = Color.Transparent,
            )
        }

        // ------------------------------------------------------------- content
        Box(Modifier.weight(1f).fillMaxWidth()) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { context ->
                    GeckoView(context).apply { setSession(engine.session) }
                },
            )

            // Non-blocking explanation when the publisher gated at the server.
            (readerState as? ReaderState.ServerGated)?.let { gated ->
                GatedNotice(
                    message = gated.message,
                    modifier = Modifier.align(Alignment.BottomCenter).padding(16.dp),
                )
            }
            (readerState as? ReaderState.Failed)?.let { failed ->
                GatedNotice(
                    message = failed.reason,
                    modifier = Modifier.align(Alignment.BottomCenter).padding(16.dp),
                )
            }
        }

        // ------------------------------------------------------------- toolbar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(Surface)
                .navigationBarsPadding()
                .imePadding()
                .padding(horizontal = 8.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = { engine.goBack() }, enabled = canGoBack) {
                Icon(
                    Icons.AutoMirrored.Filled.ArrowBack,
                    "Back",
                    tint = if (canGoBack) OnSurface else Muted,
                )
            }
            IconButton(onClick = { engine.goForward() }, enabled = canGoForward) {
                Icon(
                    Icons.AutoMirrored.Filled.ArrowForward,
                    "Forward",
                    tint = if (canGoForward) OnSurface else Muted,
                )
            }

            // Reader: only enabled once the probe says the page is article-shaped.
            val readerEnabled = readerState is ReaderState.Available ||
                readerState is ReaderState.Active
            IconButton(onClick = { viewModel.toggleReader() }, enabled = readerEnabled) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.MenuBook,
                    contentDescription = "Reader mode",
                    tint = when {
                        readerState is ReaderState.Active -> Accent
                        readerEnabled -> OnSurface
                        else -> Muted
                    },
                )
            }

            IconButton(onClick = { showSettings = true }) {
                Icon(Icons.Filled.Shield, "Site settings", tint = OnSurface)
            }
        }
    }

    if (showSettings) {
        ModalBottomSheet(
            onDismissRequest = { showSettings = false },
            containerColor = Surface,
        ) {
            SiteSettingsSheet(viewModel) { showSettings = false }
        }
    }
}

@Composable
private fun GatedNotice(message: String, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(SurfaceRaised, MaterialTheme.shapes.medium)
            .padding(14.dp),
    ) {
        Text("Nothing to extract", color = OnSurface, fontSize = 14.sp)
        Spacer(Modifier.height(4.dp))
        Text(message, color = Muted, fontSize = 12.sp, lineHeight = 17.sp)
    }
}
