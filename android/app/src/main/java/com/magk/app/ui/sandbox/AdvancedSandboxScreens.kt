@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.magk.app.ui.sandbox

import android.text.format.Formatter
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.magk.app.R
import com.magk.app.sandbox.RootfsManager
import com.magk.app.sandbox.ShellExecutor
import com.magk.app.sandbox.distro.DistroManager
import com.magk.app.sandbox.engine.EngineRuntime
import com.magk.app.sandbox.engine.GVisorPlatform
import com.magk.app.sandbox.engine.GVisorStatus
import com.magk.app.sandbox.engine.NetworkMode
import com.magk.app.sandbox.engine.SandboxEngine
import com.magk.app.sandbox.engine.limits.LimitProfile
import com.magk.app.sandbox.engine.limits.ResourceLimits
import com.magk.app.sandbox.engine.net.ForwardProtocol
import com.magk.app.sandbox.engine.net.PortForwardRule
import com.magk.app.sandbox.engine.snapshot.SnapshotInfo
import com.magk.app.sandbox.engine.toolchain.InstalledToolchain
import com.magk.app.sandbox.engine.toolchain.ToolchainCatalog
import com.magk.app.sandbox.engine.toolchain.ToolchainSpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Routes of the advanced sandbox pages (registered in AppNavigation). */
object AdvancedSandboxRoutes {
    const val HUB = "adv_sandbox"
    const val ENGINE = "adv_sandbox_engine"
    const val NETWORK = "adv_sandbox_network"
    const val SNAPSHOTS = "adv_sandbox_snapshots"
    const val LIMITS = "adv_sandbox_limits"
    const val TOOLCHAINS = "adv_sandbox_toolchains"
}

@Composable
private fun AdvScaffold(title: String, onBack: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(title) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.common_back))
                    }
                },
            )
        },
    ) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            content = content,
        )
    }
}

@Composable
private fun Section(title: String, content: @Composable ColumnScope.() -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
            content()
        }
    }
}

@Composable
private fun Hint(text: String) = Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

@Composable
private fun ChoiceRow(selected: Boolean, enabled: Boolean = true, title: String, desc: String? = null, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(enabled = enabled, onClick = onClick).padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = onClick, enabled = enabled)
        Column(Modifier.padding(start = 8.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            if (desc != null) Hint(desc)
        }
    }
}

@Composable
private fun SwitchRow(title: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

// ---------------------------------------------------------------------------
// Hub
// ---------------------------------------------------------------------------

@Composable
fun AdvancedSandboxHubScreen(onBack: () -> Unit, onOpen: (String) -> Unit) {
    val context = LocalContext.current
    remember { EngineRuntime.init(context) }
    var pending by remember { mutableStateOf(EngineRuntime.requests.pending()) }
    AdvScaffold(stringResource(R.string.adv_hub_title), onBack) {
        Hint(stringResource(R.string.adv_hub_intro))
        if (pending.isNotEmpty()) Section(stringResource(R.string.adv_req_title)) {
            pending.forEach { r ->
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("${r.kind.id} → ${r.value}", style = MaterialTheme.typography.titleMedium, fontFamily = FontFamily.Monospace)
                    if (r.reason.isNotBlank()) Hint(r.reason)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = {
                            EngineRuntime.requests.resolve(r.id, com.magk.app.sandbox.engine.RequestStatus.APPROVED)
                            applyAgentRequest(context, r)
                            pending = EngineRuntime.requests.pending()
                        }) { Text(stringResource(R.string.adv_req_approve)) }
                        OutlinedButton(onClick = {
                            EngineRuntime.requests.resolve(r.id, com.magk.app.sandbox.engine.RequestStatus.DENIED)
                            pending = EngineRuntime.requests.pending()
                        }) { Text(stringResource(R.string.adv_req_deny)) }
                    }
                }
                HorizontalDivider()
            }
        }
        Card(Modifier.fillMaxWidth()) {
            Column {
                HubRow(stringResource(R.string.adv_engine_title), stringResource(R.string.adv_engine_summary)) { onOpen(AdvancedSandboxRoutes.ENGINE) }
                HorizontalDivider()
                HubRow(stringResource(R.string.adv_net_title), stringResource(R.string.adv_net_summary)) { onOpen(AdvancedSandboxRoutes.NETWORK) }
                HorizontalDivider()
                HubRow(stringResource(R.string.adv_snap_title), stringResource(R.string.adv_snap_summary)) { onOpen(AdvancedSandboxRoutes.SNAPSHOTS) }
                HorizontalDivider()
                HubRow(stringResource(R.string.adv_lim_title), stringResource(R.string.adv_lim_summary)) { onOpen(AdvancedSandboxRoutes.LIMITS) }
                HorizontalDivider()
                HubRow(stringResource(R.string.adv_tools_title), stringResource(R.string.adv_tools_summary)) { onOpen(AdvancedSandboxRoutes.TOOLCHAINS) }
            }
        }
    }
}

@Composable
private fun HubRow(title: String, summary: String, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Hint(summary)
        }
        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null)
    }
}

// ---------------------------------------------------------------------------
// Engine
// ---------------------------------------------------------------------------

@Composable
fun EngineSettingsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    remember { EngineRuntime.init(context) }
    val mgr = EngineRuntime.manager
    val settings = mgr.settings
    var engine by remember { mutableStateOf(settings.engine) }
    var fallback by remember { mutableStateOf(settings.allowFallback) }
    var platform by remember { mutableStateOf(settings.platform) }
    var overlay by remember { mutableStateOf(settings.nativeOverlay) }
    var status by remember { mutableStateOf<GVisorStatus?>(mgr.cachedGVisorStatus()) }
    var testing by remember { mutableStateOf(false) }
    var tick by remember { mutableIntStateOf(0) }
    val decision = remember(engine, fallback, status, tick) { mgr.decision() }

    AdvScaffold(stringResource(R.string.adv_engine_title), onBack) {
        Section(stringResource(R.string.adv_engine_title)) {
            ChoiceRow(engine == SandboxEngine.PROOT, title = stringResource(R.string.adv_engine_proot), desc = stringResource(R.string.adv_engine_proot_desc)) {
                engine = SandboxEngine.PROOT; settings.engine = engine
            }
            ChoiceRow(engine == SandboxEngine.GVISOR, title = stringResource(R.string.adv_engine_gvisor), desc = stringResource(R.string.adv_engine_gvisor_desc)) {
                engine = SandboxEngine.GVISOR; settings.engine = engine
                if (status == null) {
                    testing = true
                    scope.launch { status = withContext(Dispatchers.IO) { mgr.probeNow() }; testing = false; tick++ }
                }
            }
            HorizontalDivider()
            Text(stringResource(R.string.adv_engine_active_fmt, decision.effective.id.uppercase()), style = MaterialTheme.typography.titleMedium)
            Hint(decision.reason)
            Hint(stringResource(R.string.adv_engine_hint))
        }
        Section(stringResource(R.string.adv_engine_gvisor)) {
            Text(stringResource(R.string.adv_engine_status_fmt, status?.let { "${it.state} — ${it.detail}" } ?: "?"), style = MaterialTheme.typography.bodyMedium)
            if (testing) LinearProgressIndicator(Modifier.fillMaxWidth())
            OutlinedButton(
                enabled = !testing,
                onClick = {
                    testing = true
                    scope.launch {
                        status = withContext(Dispatchers.IO) { mgr.invalidateProbe(); mgr.probeNow() }
                        testing = false; tick++
                    }
                },
            ) { Text(if (testing) stringResource(R.string.adv_engine_testing) else stringResource(R.string.adv_engine_test)) }
            SwitchRow(stringResource(R.string.adv_engine_fallback), fallback) { fallback = it; settings.allowFallback = it }
            SwitchRow(stringResource(R.string.adv_engine_overlay), overlay) { overlay = it; settings.nativeOverlay = it }
            Text(stringResource(R.string.adv_engine_platform), style = MaterialTheme.typography.bodyLarge)
            GVisorPlatform.entries.forEach { p ->
                ChoiceRow(platform == p, title = p.id) {
                    platform = p; settings.platform = p
                    scope.launch { withContext(Dispatchers.IO) { mgr.invalidateProbe() }; status = null }
                }
            }
        }
    }
}

// ---------------------------------------------------------------------------
// Network
// ---------------------------------------------------------------------------

@Composable
fun NetworkSettingsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    remember { EngineRuntime.init(context) }
    val settings = EngineRuntime.manager.settings
    var mode by remember { mutableStateOf(settings.networkMode) }
    var rules by remember { mutableStateOf(EngineRuntime.loadRules()) }
    var tick by remember { mutableIntStateOf(0) }
    var showAdd by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    AdvScaffold(stringResource(R.string.adv_net_title), onBack) {
        Section(stringResource(R.string.adv_net_title)) {
            ChoiceRow(mode == NetworkMode.HOST, title = stringResource(R.string.adv_net_mode_host), desc = stringResource(R.string.adv_net_mode_host_desc)) { mode = NetworkMode.HOST; settings.networkMode = mode }
            ChoiceRow(mode == NetworkMode.VIRTUAL, title = stringResource(R.string.adv_net_mode_virtual), desc = stringResource(R.string.adv_net_mode_virtual_desc)) { mode = NetworkMode.VIRTUAL; settings.networkMode = mode }
            ChoiceRow(mode == NetworkMode.PASST, title = stringResource(R.string.adv_net_mode_slirp), desc = stringResource(R.string.adv_net_mode_slirp_desc)) { mode = NetworkMode.PASST; settings.networkMode = mode }
            Hint(stringResource(R.string.adv_engine_hint))
        }
        Section(stringResource(R.string.adv_net_forwards)) {
            Hint(stringResource(R.string.adv_net_forwards_desc))
            if (rules.isEmpty()) Hint(stringResource(R.string.adv_net_empty))
            rules.forEach { rule ->
                val st = remember(rule, tick) { EngineRuntime.portForwards.status(rule) }
                Column(Modifier.fillMaxWidth()) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("${rule.protocol.name} ${rule.bindHost}:${if (st.boundPort != null) st.boundPort else rule.listenPort} → ${rule.targetHost}:${rule.targetPort}", fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodyMedium)
                            Hint(
                                st.error?.let { stringResource(R.string.adv_net_error_fmt, it) }
                                    ?: if (st.running) stringResource(R.string.adv_net_running_fmt, st.boundPort ?: 0) else stringResource(R.string.adv_net_stopped),
                            )
                        }
                        Switch(checked = st.running, onCheckedChange = { on ->
                            scope.launch(Dispatchers.IO) {
                                if (on) runCatching { EngineRuntime.portForwards.start(rule) } else EngineRuntime.portForwards.stop(rule.id)
                                val updated = rules.map { if (it.id == rule.id) it.copy(enabled = on) else it }
                                EngineRuntime.saveRules(updated)
                                withContext(Dispatchers.Main) { rules = updated; tick++ }
                            }
                        })
                    }
                    TextButton(onClick = {
                        EngineRuntime.portForwards.stop(rule.id)
                        rules = rules.filter { it.id != rule.id }; EngineRuntime.saveRules(rules)
                    }) { Text(stringResource(R.string.adv_snap_delete)) }
                }
                HorizontalDivider()
            }
            Button(onClick = { showAdd = true }) { Text(stringResource(R.string.adv_net_add)) }
        }
    }
    if (showAdd) {
        var listen by remember { mutableStateOf("0") }
        var target by remember { mutableStateOf("8080") }
        var lan by remember { mutableStateOf(false) }
        var udp by remember { mutableStateOf(false) }
        val valid = listen.toIntOrNull() in 0..65535 && target.toIntOrNull() in 1..65535
        AlertDialog(
            onDismissRequest = { showAdd = false },
            title = { Text(stringResource(R.string.adv_net_add)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(listen, { listen = it.filter(Char::isDigit).take(5) }, label = { Text(stringResource(R.string.adv_net_listen_port)) }, singleLine = true)
                    OutlinedTextField(target, { target = it.filter(Char::isDigit).take(5) }, label = { Text(stringResource(R.string.adv_net_target_port)) }, singleLine = true)
                    SwitchRow(stringResource(R.string.adv_net_expose_lan), lan) { lan = it }
                    SwitchRow(stringResource(R.string.adv_net_udp), udp) { udp = it }
                }
            },
            confirmButton = {
                TextButton(enabled = valid, onClick = {
                    val rule = PortForwardRule(
                        id = java.util.UUID.randomUUID().toString().take(8),
                        protocol = if (udp) ForwardProtocol.UDP else ForwardProtocol.TCP,
                        bindHost = if (lan) "0.0.0.0" else "127.0.0.1",
                        listenPort = listen.toInt(), targetHost = "127.0.0.1", targetPort = target.toInt(), enabled = true,
                    )
                    showAdd = false
                    scope.launch(Dispatchers.IO) {
                        runCatching { EngineRuntime.portForwards.start(rule) }
                        val updated = rules + rule
                        EngineRuntime.saveRules(updated)
                        withContext(Dispatchers.Main) { rules = updated; tick++ }
                    }
                }) { Text(stringResource(R.string.adv_ok)) }
            },
            dismissButton = { TextButton(onClick = { showAdd = false }) { Text(stringResource(R.string.adv_cancel)) } },
        )
    }
}

// ---------------------------------------------------------------------------
// Snapshots
// ---------------------------------------------------------------------------

@Composable
fun SnapshotsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var snaps by remember { mutableStateOf<List<SnapshotInfo>>(emptyList()) }
    var storeBytes by remember { mutableStateOf(0L) }
    var busy by remember { mutableStateOf(false) }
    var showCreate by remember { mutableStateOf(false) }
    var confirmRollback by remember { mutableStateOf<SnapshotInfo?>(null) }
    var lastRollback by remember { mutableStateOf<com.magk.app.sandbox.engine.snapshot.RollbackOutcome?>(null) }
    var createError by remember { mutableStateOf<String?>(null) }
    var changes by remember { mutableStateOf<Map<String, com.magk.app.sandbox.engine.snapshot.ChangeSummary>>(emptyMap()) }

    fun reload() = scope.launch {
        lastRollback = withContext(Dispatchers.IO) { EngineRuntime.lastRollback(context) }
        val (l, b) = withContext(Dispatchers.IO) {
            val st = EngineRuntime.snapshotStore(context); st.list() to st.storeBytes()
        }
        snaps = l; storeBytes = b
        val ch = withContext(Dispatchers.IO) {
            val st = EngineRuntime.snapshotStore(context)
            l.take(1).associate { it.id to st.changesSince(it.id) }
        }
        changes = ch
    }
    remember { EngineRuntime.init(context) }
    LaunchedEffect(Unit) { reload() }

    AdvScaffold(stringResource(R.string.adv_snap_title), onBack) {
        Hint(stringResource(R.string.adv_snap_intro))
        Hint(stringResource(R.string.adv_snap_store_fmt, Formatter.formatShortFileSize(context, storeBytes)))
        // The result of the last rollback is kept (it runs while the app starts, where nobody is watching):
        // a rollback that had problems must be visible here, not only in the log.
        lastRollback?.let { o ->
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        if (o.success) stringResource(R.string.adv_snap_last_ok_fmt, o.restoredFiles, o.deletedEntries)
                        else stringResource(R.string.adv_snap_last_fail_fmt, o.problems.size, o.problems.firstOrNull().orEmpty()),
                        color = if (o.success) androidx.compose.ui.graphics.Color.Unspecified else MaterialTheme.colorScheme.error,
                    )
                    TextButton(onClick = {
                        scope.launch { withContext(Dispatchers.IO) { EngineRuntime.dismissLastRollback(context) }; lastRollback = null }
                    }) { Text(stringResource(R.string.adv_snap_dismiss)) }
                }
            }
        }
        createError?.let { Text(stringResource(R.string.adv_snap_create_failed_fmt, it), color = MaterialTheme.colorScheme.error) }
        if (busy) { Text(stringResource(R.string.adv_snap_creating)); LinearProgressIndicator(Modifier.fillMaxWidth()) }
        Button(enabled = !busy, onClick = { showCreate = true }) { Text(stringResource(R.string.adv_snap_create)) }
        if (snaps.isEmpty() && !busy) Hint(stringResource(R.string.adv_snap_empty))
        snaps.forEach { s ->
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(s.name + if (s.auto) " (${stringResource(R.string.adv_snap_auto)})" else "", style = MaterialTheme.typography.titleMedium)
                    Hint(android.text.format.DateFormat.getMediumDateFormat(context).format(java.util.Date(s.createdAt)) + " " + android.text.format.DateFormat.getTimeFormat(context).format(java.util.Date(s.createdAt)))
                    Hint(stringResource(R.string.adv_snap_info_fmt, s.files, Formatter.formatShortFileSize(context, s.bytes)))
                    if (s.skipped > 0) Text(stringResource(R.string.adv_snap_skipped_fmt, s.skipped), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                    changes[s.id]?.let { Hint(stringResource(R.string.adv_snap_changes_fmt, it.added, it.modified, it.removed)) }
                    Row {
                        TextButton(enabled = !busy, onClick = { confirmRollback = s }) { Text(stringResource(R.string.adv_snap_rollback)) }
                        TextButton(enabled = !busy, onClick = {
                            scope.launch { withContext(Dispatchers.IO) { EngineRuntime.snapshotStore(context).delete(s.id) }; reload() }
                        }) { Text(stringResource(R.string.adv_snap_delete)) }
                    }
                }
            }
        }
    }
    if (showCreate) {
        var name by remember { mutableStateOf(context.getString(R.string.adv_snap_default_name)) }
        AlertDialog(
            onDismissRequest = { showCreate = false },
            title = { Text(stringResource(R.string.adv_snap_create)) },
            text = { OutlinedTextField(name, { name = it.take(60) }, label = { Text(stringResource(R.string.adv_snap_name)) }, singleLine = true) },
            confirmButton = {
                TextButton(onClick = {
                    showCreate = false; busy = true; createError = null
                    scope.launch {
                        val r = withContext(Dispatchers.IO) { runCatching { EngineRuntime.snapshotStore(context).create(name) } }
                        createError = r.exceptionOrNull()?.let { it.message ?: it.javaClass.simpleName }
                        busy = false; reload()
                    }
                }) { Text(stringResource(R.string.adv_ok)) }
            },
            dismissButton = { TextButton(onClick = { showCreate = false }) { Text(stringResource(R.string.adv_cancel)) } },
        )
    }
    confirmRollback?.let { s ->
        AlertDialog(
            onDismissRequest = { confirmRollback = null },
            title = { Text(stringResource(R.string.adv_snap_rollback_title)) },
            text = { Text(stringResource(R.string.adv_snap_rollback_body)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmRollback = null
                    EngineRuntime.requestRollback(context, s.id)
                    DistroManager.getInstance(context).restartApp()
                }) { Text(stringResource(R.string.adv_snap_rollback)) }
            },
            dismissButton = { TextButton(onClick = { confirmRollback = null }) { Text(stringResource(R.string.adv_cancel)) } },
        )
    }
}

// ---------------------------------------------------------------------------
// Resource limits
// ---------------------------------------------------------------------------

@Composable
fun ResourceLimitsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    remember { EngineRuntime.init(context) }
    val ls = EngineRuntime.limitSettings
    var profile by remember { mutableStateOf(ls.profile) }
    var protect by remember { mutableStateOf(ls.protectDevice) }
    var cpu by remember { mutableStateOf(ls.custom.cpuPercent.toString()) }
    var mem by remember { mutableStateOf(ls.custom.memoryMb.toString()) }
    var procs by remember { mutableStateOf(ls.custom.maxProcesses.toString()) }
    var effective by remember { mutableStateOf(EngineRuntime.effectiveLimits(context)) }
    var usage by remember { mutableStateOf(EngineRuntime.governor.usage()) }
    var events by remember { mutableStateOf(EngineRuntime.recentEvents()) }
    LaunchedEffect(Unit) { while (true) { usage = EngineRuntime.governor.usage(); events = EngineRuntime.recentEvents(); delay(1000) } }

    fun save() {
        ls.profile = profile; ls.protectDevice = protect
        ls.custom = ResourceLimits(cpu.toIntOrNull() ?: 0, mem.toIntOrNull() ?: 0, procs.toIntOrNull() ?: 0)
        effective = EngineRuntime.effectiveLimits(context)
    }
    val none = stringResource(R.string.adv_lim_none)

    AdvScaffold(stringResource(R.string.adv_lim_title), onBack) {
        Hint(stringResource(R.string.adv_lim_intro))
        Section(stringResource(R.string.adv_lim_profile)) {
            listOf(
                LimitProfile.UNLIMITED to R.string.adv_lim_unlimited, LimitProfile.LIGHT to R.string.adv_lim_light,
                LimitProfile.BALANCED to R.string.adv_lim_balanced, LimitProfile.PERFORMANCE to R.string.adv_lim_performance,
                LimitProfile.CUSTOM to R.string.adv_lim_custom,
            ).forEach { (p, label) -> ChoiceRow(profile == p, title = stringResource(label)) { profile = p; save() } }
            if (profile == LimitProfile.CUSTOM) {
                OutlinedTextField(cpu, { cpu = it.filter(Char::isDigit).take(5); save() }, label = { Text(stringResource(R.string.adv_lim_cpu)) }, singleLine = true)
                OutlinedTextField(mem, { mem = it.filter(Char::isDigit).take(6); save() }, label = { Text(stringResource(R.string.adv_lim_mem)) }, singleLine = true)
                OutlinedTextField(procs, { procs = it.filter(Char::isDigit).take(5); save() }, label = { Text(stringResource(R.string.adv_lim_procs)) }, singleLine = true)
            }
            Hint(
                stringResource(
                    R.string.adv_lim_effective_fmt,
                    if (effective.cpuPercent > 0) "${effective.cpuPercent}%" else none,
                    if (effective.memoryMb > 0) "${effective.memoryMb} MB" else none,
                    if (effective.maxProcesses > 0) effective.maxProcesses.toString() else none,
                ),
            )
            SwitchRow(stringResource(R.string.adv_lim_protect), protect) { protect = it; save() }
        }
        Section(stringResource(R.string.adv_lim_live)) {
            if (usage.isEmpty()) Hint(none)
            usage.forEach { Text(stringResource(R.string.adv_lim_live_row_fmt, it.label, it.rssMb, it.cpuPercent.toInt(), it.processes), style = MaterialTheme.typography.bodyMedium) }
        }
        if (events.isNotEmpty()) Section(stringResource(R.string.adv_lim_events)) {
            events.take(8).forEach { Hint("${it.kind}: ${it.detail}") }
        }
    }
}

// ---------------------------------------------------------------------------
// Toolchains
// ---------------------------------------------------------------------------

@Composable
fun ToolchainsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var specs by remember { mutableStateOf<List<ToolchainSpec>>(emptyList()) }
    var installed by remember { mutableStateOf<Map<String, InstalledToolchain>>(emptyMap()) }
    var working by remember { mutableStateOf<String?>(null) }
    var log by remember { mutableStateOf("") }

    fun reload() = scope.launch {
        val (s, i) = withContext(Dispatchers.IO) {
            val root = RootfsManager.getInstance(context.applicationContext).rootfsDir
            ToolchainCatalog.load(root) to ToolchainCatalog.installed(root)
        }
        specs = s; installed = i
    }
    LaunchedEffect(Unit) { reload() }

    fun run(id: String, verb: String) {
        working = id; log = ""
        scope.launch {
            val sb = StringBuilder()
            withContext(Dispatchers.IO) {
                runCatching {
                    ShellExecutor.execute(context, "magk-toolchain $verb $id", timeout = 1_800_000L, lineCallback = { sb.appendLine(it); log = sb.toString() })
                }.onFailure { sb.appendLine(it.message); log = sb.toString() }
            }
            working = null; reload()
        }
    }

    AdvScaffold(stringResource(R.string.adv_tools_title), onBack) {
        Hint(stringResource(R.string.adv_tools_intro))
        if (specs.isEmpty()) Hint(stringResource(R.string.adv_tools_none))
        specs.forEach { s ->
            val inst = installed[s.id]
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("${s.id}  ${if (s.version != "latest") s.version else ""}", style = MaterialTheme.typography.titleMedium)
                    Hint(s.description)
                    if (inst != null) Text(stringResource(R.string.adv_tools_installed_fmt, inst.version), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                    if (working == s.id) { Text(stringResource(R.string.adv_tools_working)); LinearProgressIndicator(Modifier.fillMaxWidth()) }
                    Row {
                        if (inst == null) Button(enabled = working == null, onClick = { run(s.id, "install") }) { Text(stringResource(R.string.adv_tools_install)) }
                        else OutlinedButton(enabled = working == null, onClick = { run(s.id, "remove") }) { Text(stringResource(R.string.adv_tools_remove)) }
                    }
                }
            }
        }
        if (log.isNotBlank()) Section(stringResource(R.string.adv_tools_log)) {
            Text(log.takeLast(3000), fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
        }
        Spacer(Modifier.height(24.dp))
    }
}


/** Applies a request the user just approved. Rollback is applied at the next boot, so the app restarts. */
private fun applyAgentRequest(context: android.content.Context, r: com.magk.app.sandbox.engine.SandboxRequest) {
    val settings = EngineRuntime.manager.settings
    when (r.kind) {
        com.magk.app.sandbox.engine.RequestKind.ENGINE -> com.magk.app.sandbox.engine.SandboxEngine.fromId(r.value)?.let { e ->
            settings.engine = e
            if (e == SandboxEngine.GVISOR) EngineRuntime.manager.probeInBackgroundIfNeeded()
        }
        com.magk.app.sandbox.engine.RequestKind.LIMITS -> LimitProfile.fromId(r.value)?.let { EngineRuntime.limitSettings.profile = it }
        com.magk.app.sandbox.engine.RequestKind.NETWORK -> NetworkMode.fromId(r.value)?.let { settings.networkMode = it }
        com.magk.app.sandbox.engine.RequestKind.ROLLBACK -> {
            EngineRuntime.requestRollback(context, r.value)
            DistroManager.getInstance(context).restartApp()
        }
    }
}
