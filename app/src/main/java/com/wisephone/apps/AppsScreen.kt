package com.wisephone.apps

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.wisephone.data.AppRequestEntry
import com.wisephone.data.AppRequestStatus
import com.wisephone.settings.formatDuration
import com.wisephone.settings.formatTime

@Composable
fun AppsScreen(vm: AppsViewModel) {
    val state by vm.state.collectAsStateWithLifecycle()
    val requests by vm.requests.collectAsStateWithLifecycle()
    val tick by vm.tick.collectAsStateWithLifecycle()

    val active = requests.filter { it.status in ACTIVE_STATUSES }
    val cooldown = requests.filter { it.status == AppRequestStatus.COOLDOWN }

    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Spacer(Modifier.height(12.dp))
            Text("Request an app", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = state.query, onValueChange = vm::onQueryChange, modifier = Modifier.fillMaxWidth(),
                label = { Text("App name, or what you need") }, singleLine = true,
            )
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = state.reason, onValueChange = vm::onReasonChange, modifier = Modifier.fillMaxWidth(),
                label = { Text("Why? (e.g. \"I need to pay for parking downtown\")") }, minLines = 2,
            )
            Spacer(Modifier.height(8.dp))
            Button(onClick = vm::findApps, enabled = state.busy == null) { Text("Request") }
        }

        state.busy?.let {
            item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(12.dp))
                    Text(it)
                }
            }
        }
        state.error?.let { item { Text(it, color = MaterialTheme.colorScheme.error) } }

        if (state.candidates.isNotEmpty()) {
            item { Text("Which one did you mean?", style = MaterialTheme.typography.titleSmall) }
            items(state.candidates) { c ->
                OutlinedCard(Modifier.fillMaxWidth().clickable { vm.choose(c) }) {
                    Column(Modifier.padding(12.dp)) {
                        Text(c.name, style = MaterialTheme.typography.titleSmall)
                        Text("${c.developer} · ${c.category}", style = MaterialTheme.typography.bodySmall)
                        Text(c.packageName, style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Spacer(Modifier.height(4.dp))
                        Text(c.summary, style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        }

        state.lastResult?.let { r -> item { DecisionCard(r, onDismiss = vm::dismissResult) } }

        if (active.isNotEmpty()) {
            item { SectionTitle("My apps") }
            items(active, key = { it.id }) { r -> MyAppCard(r, vm, tick) }
        }

        if (cooldown.isNotEmpty()) {
            item { SectionTitle("In cooldown") }
            items(cooldown, key = { it.id }) { r -> CooldownCard(r, vm, tick) }
        }

        if (requests.isNotEmpty()) {
            item { SectionTitle("Request history") }
            items(requests, key = { "h${it.id}" }) { r -> HistoryRow(r) }
        }
        item { Spacer(Modifier.height(24.dp)) }
    }
}

@Composable
private fun DecisionCard(r: AppRequestEntry, onDismiss: () -> Unit) {
    val (title, color) = when (r.status) {
        AppRequestStatus.INSTALLING -> "Approved: ${r.appName}" to MaterialTheme.colorScheme.primaryContainer
        AppRequestStatus.COOLDOWN -> "Cooldown: ${r.appName}" to MaterialTheme.colorScheme.tertiaryContainer
        else -> "Denied: ${r.appName}" to MaterialTheme.colorScheme.errorContainer
    }
    Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = color)) {
        Column(Modifier.padding(16.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(4.dp))
            Text(r.decisionReason)
            if (r.riskNotes.isNotBlank()) {
                Spacer(Modifier.height(4.dp))
                Text("Notes: ${r.riskNotes}", style = MaterialTheme.typography.bodySmall)
            }
            if (r.status == AppRequestStatus.COOLDOWN) {
                Text("You can reconfirm after the cooldown ends.", style = MaterialTheme.typography.bodySmall)
            }
            TextButton(onClick = onDismiss) { Text("OK") }
        }
    }
}

@Composable
private fun MyAppCard(r: AppRequestEntry, vm: AppsViewModel, tick: Long) {
    // `tick` forces the checklist to re-read package state after each poll.
    val steps = remember(r.status, tick) {
        if (r.status == AppRequestStatus.REMOVING) vm.installer.removalSteps(r.packageName, r.appName)
        else vm.installer.installSteps(r.packageName, r.appName)
    }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp)) {
            Text(r.appName, style = MaterialTheme.typography.titleSmall)
            Text("${r.packageName} · ${statusLabel(r.status)}", style = MaterialTheme.typography.bodySmall)
            if (r.status != AppRequestStatus.INSTALLED) {
                Spacer(Modifier.height(8.dp))
                steps.forEach { step ->
                    Row(Modifier.padding(vertical = 4.dp)) {
                        Icon(
                            if (step.done) Icons.Default.CheckCircle else Icons.Default.RadioButtonUnchecked,
                            contentDescription = if (step.done) "Done" else "To do",
                            tint = if (step.done) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
                            modifier = Modifier.size(20.dp),
                        )
                        Spacer(Modifier.width(8.dp))
                        Column {
                            Text(step.title, style = MaterialTheme.typography.bodyMedium)
                            Text(step.instructions, style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
            Row {
                when (r.status) {
                    AppRequestStatus.INSTALLED -> TextButton(onClick = { vm.remove(r.id) }) { Text("Remove") }
                    AppRequestStatus.INSTALLING -> {
                        TextButton(onClick = vm::refreshNow) { Text("Check again") }
                        TextButton(onClick = { vm.cancel(r.id) }) { Text("Cancel") }
                    }
                    else -> TextButton(onClick = vm::refreshNow) { Text("Check again") }
                }
            }
        }
    }
}

@Composable
private fun CooldownCard(r: AppRequestEntry, vm: AppsViewModel, tick: Long) {
    val remaining = (r.eligibleAt ?: 0) - maxOf(tick, System.currentTimeMillis())
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp)) {
            Text(r.appName, style = MaterialTheme.typography.titleSmall)
            Text(r.decisionReason, style = MaterialTheme.typography.bodySmall)
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (remaining > 0) {
                    Text("Eligible in ${formatDuration(remaining)}", style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.weight(1f))
                } else {
                    Text("Cooldown over", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                    TextButton(onClick = { vm.reconfirm(r.id) }) { Text("I still want it") }
                }
                TextButton(onClick = { vm.cancel(r.id) }) { Text("Never mind") }
            }
        }
    }
}

@Composable
private fun HistoryRow(r: AppRequestEntry) {
    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Text("${r.appName} — ${statusLabel(r.status)}", style = MaterialTheme.typography.bodyMedium)
        Text("${formatTime(r.createdAt)} · \"${r.reason}\"", style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(r.decisionReason, style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(text, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 8.dp))
}

private val ACTIVE_STATUSES = setOf(AppRequestStatus.INSTALLING, AppRequestStatus.INSTALLED, AppRequestStatus.REMOVING)

private fun statusLabel(s: AppRequestStatus) = when (s) {
    AppRequestStatus.DENIED -> "Denied"
    AppRequestStatus.COOLDOWN -> "Cooldown"
    AppRequestStatus.INSTALLING -> "Approved, installing"
    AppRequestStatus.INSTALLED -> "Installed"
    AppRequestStatus.REMOVING -> "Removing"
    AppRequestStatus.REMOVED -> "Removed"
    AppRequestStatus.CANCELLED -> "Cancelled"
}
