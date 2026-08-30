package dev.lewis.mobilebrowser.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.lewis.mobilebrowser.BrowserViewModel
import dev.lewis.mobilebrowser.engine.AdBlocking
import dev.lewis.mobilebrowser.engine.JsPolicy

@Composable
fun SiteSettingsSheet(viewModel: BrowserViewModel, onDismiss: () -> Unit) {
    val engine = viewModel.engine
    val origin by engine.activeOrigin.collectAsStateWithLifecycle()
    val policy by viewModel.currentPolicy.collectAsStateWithLifecycle()

    var blockingLevel by remember { mutableStateOf(AdBlocking.Level.STANDARD) }
    var ublockStatus by remember { mutableStateOf<String?>(null) }

    Column(
        Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = 20.dp)
            .padding(bottom = 24.dp),
    ) {
        Text(
            text = origin?.value ?: "No site loaded",
            color = OnSurface,
            fontSize = 15.sp,
            fontWeight = FontWeight.Medium,
        )
        Spacer(Modifier.height(20.dp))

        // ------------------------------------------------------- JavaScript
        SectionLabel("JavaScript on this site")

        JsPolicy.entries.forEach { option ->
            PolicyRow(
                selected = policy == option,
                title = when (option) {
                    JsPolicy.ALLOW -> "Allow"
                    JsPolicy.BLOCK -> "Block"
                    JsPolicy.ALLOW_WITH_CLEANUP -> "Allow, then clean up"
                },
                subtitle = when (option) {
                    JsPolicy.ALLOW -> "Normal browsing."
                    JsPolicy.BLOCK -> "Renders only what the server sent. Fastest."
                    JsPolicy.ALLOW_WITH_CLEANUP ->
                        "Runs scripts, then reverts scroll locks and hides overlays."
                },
                enabled = origin != null,
                onClick = { viewModel.setPolicy(option) },
            )
        }

        Spacer(Modifier.height(20.dp))
        HorizontalDivider(color = Divider)
        Spacer(Modifier.height(20.dp))

        // -------------------------------------------------- tracking & ads
        val blocked by engine.blockedCount.collectAsStateWithLifecycle()
        SectionLabel(
            if (blocked > 0) "Tracking and ads — $blocked blocked here" else "Tracking and ads",
        )

        AdBlocking.Level.entries.forEach { level ->
            PolicyRow(
                selected = blockingLevel == level,
                title = when (level) {
                    AdBlocking.Level.STANDARD -> "Standard"
                    AdBlocking.Level.STRICT -> "Strict"
                    AdBlocking.Level.OFF -> "Off"
                },
                subtitle = when (level) {
                    AdBlocking.Level.STANDARD ->
                        "Blocks known ad, analytics, cryptomining and fingerprinting hosts."
                    AdBlocking.Level.STRICT ->
                        "Adds social trackers and blocks third-party cookies. This breaks " +
                            "single sign-on — including signing in to Google."
                    AdBlocking.Level.OFF -> "No blocking."
                },
                enabled = true,
                onClick = {
                    blockingLevel = level
                    engine.setBlockingLevel(level)
                },
            )
        }

        Spacer(Modifier.height(14.dp))

        OutlinedButton(
            onClick = {
                AdBlocking.installUblockOrigin(engine.runtime) { _, message ->
                    ublockStatus = message
                }
            },
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text("Add uBlock Origin", fontSize = 14.sp)
        }
        Text(
            text = ublockStatus
                ?: "Installs the signed Firefox build for filter-list and cosmetic blocking.",
            color = Muted,
            fontSize = 12.sp,
            lineHeight = 16.sp,
            modifier = Modifier.padding(top = 6.dp),
        )

        Spacer(Modifier.height(20.dp))
        HorizontalDivider(color = Divider)
        Spacer(Modifier.height(20.dp))

        // ------------------------------------------------------------ reader
        SectionLabel("Reader")

        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OutlinedButton(onClick = { viewModel.adjustReaderFont(-0.1f) }) { Text("A−") }
            OutlinedButton(onClick = { viewModel.adjustReaderFont(0.1f) }) { Text("A+") }
            OutlinedButton(onClick = { viewModel.toggleReaderSerif() }) { Text("Typeface") }
        }

        Spacer(Modifier.height(24.dp))
        Button(
            onClick = onDismiss,
            modifier = Modifier.fillMaxWidth(),
            colors = ButtonDefaults.buttonColors(containerColor = Accent),
        ) {
            Text("Done", color = Surface)
        }
    }
}

@Composable
private fun SectionLabel(text: String) {
    Text(
        text = text.uppercase(),
        color = Muted,
        fontSize = 11.sp,
        fontWeight = FontWeight.Medium,
        modifier = Modifier.padding(bottom = 8.dp),
    )
}

@Composable
private fun PolicyRow(
    selected: Boolean,
    title: String,
    subtitle: String,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = enabled, onClick = onClick)
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.Top,
    ) {
        RadioButton(
            selected = selected,
            onClick = onClick,
            enabled = enabled,
            colors = RadioButtonDefaults.colors(
                selectedColor = Accent,
                unselectedColor = Muted,
            ),
        )
        Column(Modifier.padding(start = 4.dp, top = 10.dp)) {
            Text(title, color = if (enabled) OnSurface else Muted, fontSize = 14.sp)
            Text(subtitle, color = Muted, fontSize = 12.sp, lineHeight = 16.sp)
        }
    }
}
