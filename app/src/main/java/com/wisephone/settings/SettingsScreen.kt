package com.wisephone.settings

import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.InputChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Snackbar
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.Box
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.wisephone.data.PendingChange
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date

@Composable
fun SettingsScreen(vm: SettingsViewModel) {
    val s by vm.settings.collectAsStateWithLifecycle()
    val message by vm.message.collectAsStateWithLifecycle()
    val settings = s ?: return

    Box(Modifier.fillMaxSize()) {
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item { Spacer(Modifier.height(8.dp)) }
            item { KeysSection(vm, settings.model) }
            item { ManageEngineSection(vm, settings.meServerUrl, settings.meDeviceId) }
            item { PendingSection(vm, settings.pendingChanges) }
            item {
                Section("Browsing policy") {
                    PolicyEditor(settings.browsingPolicy, onSubmit = vm::setBrowsingPolicy)
                }
            }
            item {
                Section("App policy") {
                    PolicyEditor(settings.appPolicy, onSubmit = vm::setAppPolicy)
                }
            }
            item {
                Section("Domain lists") {
                    DomainList("Always allow", settings.allowlist, onAdd = vm::addAllowlist, onRemove = vm::removeAllowlist)
                    Spacer(Modifier.height(12.dp))
                    DomainList("Always block", settings.blocklist, onAdd = vm::addBlocklist, onRemove = vm::removeBlocklist)
                    Hint("Adding to the allowlist or removing from the blocklist waits 24h.")
                }
            }
            item {
                Section("Timing") {
                    NumberSetting("App cooldown (hours)", settings.cooldownHours, vm::setCooldownHours)
                    NumberSetting("Filter cache lifetime (days)", settings.cacheTtlDays, vm::setCacheTtlDays)
                    Hint("Shorter cooldowns and longer cache lifetimes wait 24h.")
                }
            }
            item { HistorySection(vm) }
            item { ExportImportSection(vm) }
            item { AboutSection() }
            item { Spacer(Modifier.height(80.dp)) }
        }

        message?.let {
            LaunchedEffect(it) { kotlinx.coroutines.delay(4000); vm.dismissMessage() }
            Snackbar(
                modifier = Modifier.align(Alignment.BottomCenter).padding(16.dp),
                action = { TextButton(onClick = vm::dismissMessage) { Text("OK") } },
            ) { Text(it) }
        }
    }
}

@Composable
private fun KeysSection(vm: SettingsViewModel, model: String) {
    val masked by vm.apiKeyMasked.collectAsStateWithLifecycle()
    val testing by vm.testing.collectAsStateWithLifecycle()
    Section("Claude") {
        SecretField("Anthropic API key", masked, vm::saveApiKey)
        Spacer(Modifier.height(8.dp))
        TextSetting("Model", model, vm::saveModel)
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedButton(onClick = vm::testConnection, enabled = !testing) { Text("Test connection") }
            if (testing) CircularProgressIndicator(Modifier.padding(start = 12.dp).size(20.dp), strokeWidth = 2.dp)
        }
    }
}

@Composable
private fun ManageEngineSection(vm: SettingsViewModel, serverUrl: String, deviceId: String) {
    val masked by vm.meTokenMasked.collectAsStateWithLifecycle()
    Section("ManageEngine") {
        TextSetting("Server URL", serverUrl, vm::saveMeServerUrl)
        Spacer(Modifier.height(8.dp))
        SecretField("API token", masked, vm::saveMeToken)
        Spacer(Modifier.height(8.dp))
        TextSetting("This phone's device ID", deviceId, vm::saveMeDeviceId)
        Hint("Used by the Apps tab once the ManageEngine API is wired up (see docs/manageengine-api.md).")
    }
}

@Composable
private fun PendingSection(vm: SettingsViewModel, pending: List<PendingChange>) {
    if (pending.isEmpty()) return
    val now by vm.now.collectAsStateWithLifecycle()
    Section("Pending changes") {
        pending.sortedBy { it.effectiveAt }.forEach { change ->
            val remaining = change.effectiveAt - now
            Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(change.describe(), style = MaterialTheme.typography.bodyLarge)
                    Text(
                        if (remaining > 0) "Ready in ${formatDuration(remaining)}" else "Ready to confirm",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (remaining <= 0) TextButton(onClick = { vm.confirmPending(change.id) }) { Text("Confirm") }
                TextButton(onClick = { vm.cancelPending(change.id) }) { Text("Cancel") }
            }
        }
    }
}

@Composable
private fun HistorySection(vm: SettingsViewModel) {
    val blockLog by vm.blockLog.collectAsStateWithLifecycle()
    val cacheCount by vm.cacheCount.collectAsStateWithLifecycle()
    var showLog by rememberSaveable { mutableStateOf(false) }
    Section("History") {
        FlowRowButtons(
            "Clear search history" to vm::clearSearchHistory,
            "Clear app request log" to vm::clearAppRequests,
            "Clear block log" to vm::clearBlockLog,
            "Clear filter cache ($cacheCount)" to vm::clearDecisionCache,
        )
        Spacer(Modifier.height(8.dp))
        TextButton(onClick = { showLog = !showLog }) {
            Text(if (showLog) "Hide block log" else "Show block log (${blockLog.size})")
        }
        if (showLog) {
            blockLog.take(50).forEach { entry ->
                Column(Modifier.padding(vertical = 4.dp)) {
                    Text(entry.url, style = MaterialTheme.typography.bodySmall, maxLines = 1)
                    Text("${formatTime(entry.createdAt)} · ${entry.source} · ${entry.reason}",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                HorizontalDivider()
            }
        }
    }
}

@Composable
private fun ExportImportSection(vm: SettingsViewModel) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val exportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val json = vm.exportJson()
            context.contentResolver.openOutputStream(uri)?.use { it.write(json.toByteArray()) }
            vm.showMessage("Settings exported (no keys or tokens included).")
        }
    }
    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val text = context.contentResolver.openInputStream(uri)?.use { it.readBytes().decodeToString() }
        if (text != null) vm.importJson(text)
    }
    Section("Export / import") {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { exportLauncher.launch("wisephone-settings.json") }) { Text("Export") }
            OutlinedButton(onClick = { importLauncher.launch(arrayOf("application/json", "text/plain")) }) { Text("Import") }
        }
        Hint("Exports never include your API key or ManageEngine token. Imports that loosen policy are queued for 24h.")
    }
}

@Composable
private fun AboutSection() {
    val context = LocalContext.current
    val info = remember {
        runCatching { context.packageManager.getPackageInfo(context.packageName, PackageManager.PackageInfoFlags.of(0)) }.getOrNull()
    }
    Section("About") {
        Text("Wisephone ${info?.versionName ?: ""} (build ${info?.longVersionCode ?: "?"})")
        Text(context.packageName, style = MaterialTheme.typography.bodySmall)
        Hint("Setup, release and ManageEngine instructions are in README.md in the project source.")
    }
}

// ---------- Small building blocks ----------

@Composable
private fun Section(title: String, content: @Composable () -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(8.dp))
            content()
        }
    }
}

@Composable
private fun Hint(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = 6.dp))
}

/** Shows a masked value; typing a new value and tapping Save replaces it. The real value is never displayed. */
@Composable
private fun SecretField(label: String, masked: String, onSave: (String) -> Unit) {
    var input by remember { mutableStateOf("") }
    Text("$label: $masked", style = MaterialTheme.typography.bodyMedium)
    Row(verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(
            value = input,
            onValueChange = { input = it },
            modifier = Modifier.weight(1f),
            placeholder = { Text("Paste new value") },
            singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
        )
        TextButton(onClick = { onSave(input); input = "" }, enabled = input.isNotBlank()) { Text("Save") }
    }
}

@Composable
private fun TextSetting(label: String, value: String, onSave: (String) -> Unit) {
    var input by remember(value) { mutableStateOf(value) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(
            value = input, onValueChange = { input = it }, label = { Text(label) },
            singleLine = true, modifier = Modifier.weight(1f),
        )
        TextButton(onClick = { onSave(input) }, enabled = input != value) { Text("Save") }
    }
}

@Composable
private fun PolicyEditor(current: String, onSubmit: (String) -> Unit) {
    var input by remember(current) { mutableStateOf(current) }
    OutlinedTextField(value = input, onValueChange = { input = it }, modifier = Modifier.fillMaxWidth(), minLines = 3)
    Row(verticalAlignment = Alignment.CenterVertically) {
        Hint("Edits take effect 24h after you request them.")
        Spacer(Modifier.weight(1f))
        TextButton(onClick = { onSubmit(input) }, enabled = input.trim() != current) { Text("Request change") }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DomainList(title: String, domains: Set<String>, onAdd: (String) -> Unit, onRemove: (String) -> Unit) {
    var input by remember { mutableStateOf("") }
    Text(title, style = MaterialTheme.typography.labelLarge)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        domains.sorted().forEach { d ->
            InputChip(
                selected = false,
                onClick = { onRemove(d) },
                label = { Text(d) },
                trailingIcon = { Icon(Icons.Default.Close, "Remove $d", Modifier.size(16.dp)) },
            )
        }
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(
            value = input, onValueChange = { input = it }, placeholder = { Text("example.com") },
            singleLine = true, modifier = Modifier.weight(1f),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
        )
        TextButton(onClick = { onAdd(input); input = "" }, enabled = input.isNotBlank()) { Text("Add") }
    }
}

@Composable
private fun NumberSetting(label: String, value: Int, onSave: (Int) -> Unit) {
    var input by remember(value) { mutableStateOf(value.toString()) }
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 4.dp)) {
        OutlinedTextField(
            value = input, onValueChange = { input = it.filter(Char::isDigit) }, label = { Text(label) },
            singleLine = true, modifier = Modifier.weight(1f),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        )
        TextButton(onClick = { input.toIntOrNull()?.let(onSave) }, enabled = input.toIntOrNull()?.let { it != value } == true) {
            Text("Save")
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FlowRowButtons(vararg buttons: Pair<String, () -> Unit>) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        buttons.forEach { (label, onClick) -> OutlinedButton(onClick = onClick) { Text(label) } }
    }
}

fun formatDuration(ms: Long): String {
    val totalMinutes = (ms / 60_000).coerceAtLeast(1)
    val h = totalMinutes / 60
    val m = totalMinutes % 60
    return if (h > 0) "${h}h ${m}m" else "${m}m"
}

fun formatTime(ms: Long): String = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(ms))
