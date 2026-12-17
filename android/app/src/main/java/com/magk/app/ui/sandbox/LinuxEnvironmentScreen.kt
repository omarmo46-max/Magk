package com.magk.app.ui.sandbox

import android.text.format.Formatter
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.magk.app.R
import com.magk.app.sandbox.distro.DistroInstallProgress
import com.magk.app.sandbox.distro.LinuxDistro
import com.magk.app.ui.components.SettingsRowDivider
import com.magk.app.ui.components.SettingsSection

/**
 * Settings > Rootfs Management > Linux Environment: choose the distribution
 * the sandbox runs (Alpine bundled; Debian / Ubuntu downloaded and verified),
 * opt in to /sdcard, and see the environment tools available to the agent.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LinuxEnvironmentScreen(
    onBack: () -> Unit,
    onOpenAdvanced: () -> Unit = {},
    viewModel: LinuxEnvironmentViewModel = viewModel(),
) {
    val state by viewModel.uiState.collectAsState()
    val context = LocalContext.current
    var confirmRemove by remember { mutableStateOf<LinuxDistro?>(null) }
    var confirmRestore by remember { mutableStateOf<com.magk.app.sandbox.distro.DistroManager.Backup?>(null) }

    LaunchedEffect(Unit) { viewModel.refresh(context) }

    val groupedBg = MaterialTheme.colorScheme.surfaceContainerLowest
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.linux_env_title)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.common_back))
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = groupedBg),
            )
        },
        containerColor = groupedBg,
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .background(groupedBg)
                .verticalScroll(rememberScrollState()),
        ) {
            Spacer(Modifier.height(8.dp))

            if (state.restartPending) {
                SettingsSection(title = stringResource(R.string.linux_env_restart_section)) {
                    ListItem(
                        headlineContent = { Text(stringResource(R.string.linux_env_restart_needed)) },
                        trailingContent = {
                            TextButton(onClick = { viewModel.restart(context) }) {
                                Text(stringResource(R.string.linux_env_restart_now))
                            }
                        },
                        colors = clearColors(),
                    )
                }
            }

            // [advanced-sandbox] engine, networking, snapshots, limits, toolchains
            SettingsSection(title = stringResource(R.string.adv_hub_row_title)) {
                ListItem(
                    headlineContent = { Text(stringResource(R.string.adv_hub_row_title)) },
                    supportingContent = { Text(stringResource(R.string.adv_hub_row_summary)) },
                    modifier = Modifier.clickable(onClick = onOpenAdvanced),
                    colors = clearColors(),
                )
            }

            SettingsSection(title = stringResource(R.string.linux_env_distros_section)) {
                state.rows.forEachIndexed { index, row ->
                    if (index > 0) SettingsRowDivider()
                    DistroRow(
                        row = row,
                        busy = state.busyDistro ?: if (state.backupBusy) row.distro else null,
                        progress = if (state.busyDistro == row.distro) state.progress else null,
                        onInstall = { viewModel.install(context, row.distro) },
                        onCancel = { viewModel.cancel() },
                        onSelect = { viewModel.select(context, row.distro) },
                        onRemove = { confirmRemove = row.distro },
                        onBackup = { viewModel.backup(context, row.distro) },
                    )
                }
            }
            Text(
                stringResource(R.string.linux_env_distros_footer),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 32.dp, vertical = 4.dp),
            )

            SettingsSection(title = stringResource(R.string.linux_env_backups_section)) {
                if (state.backupBusy) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth().padding(16.dp))
                }
                if (state.backups.isEmpty()) {
                    ListItem(headlineContent = { Text(stringResource(R.string.linux_env_backups_empty)) }, colors = clearColors())
                }
                state.backups.forEachIndexed { i, b ->
                    if (i > 0) SettingsRowDivider()
                    val date = android.text.format.DateFormat.getMediumDateFormat(context).format(java.util.Date(b.createdAt)) + " " +
                        android.text.format.DateFormat.getTimeFormat(context).format(java.util.Date(b.createdAt))
                    ListItem(
                        headlineContent = { Text(b.distro.displayName) },
                        supportingContent = { Text("$date · ${Formatter.formatShortFileSize(context, b.sizeBytes)}") },
                        trailingContent = {
                            Row {
                                val idle = !state.backupBusy && state.busyDistro == null
                                val canRestore = state.rows.none { it.distro == b.distro && it.running }
                                TextButton(onClick = { confirmRestore = b }, enabled = idle && canRestore) {
                                    Text(stringResource(R.string.linux_env_restore))
                                }
                                TextButton(onClick = { viewModel.deleteBackup(context, b) }, enabled = idle) {
                                    Text(stringResource(R.string.linux_env_remove), color = MaterialTheme.colorScheme.error)
                                }
                            }
                        },
                        colors = clearColors(),
                    )
                }
            }

            SettingsSection(title = stringResource(R.string.linux_env_storage_section)) {
                ListItem(
                    headlineContent = { Text(stringResource(R.string.linux_env_sdcard_label)) },
                    supportingContent = {
                        Text(
                            stringResource(
                                if (state.hasAllFilesAccess) R.string.linux_env_sdcard_description
                                else R.string.linux_env_sdcard_needs_access,
                            ),
                        )
                    },
                    trailingContent = {
                        Switch(
                            checked = state.exposeSharedStorage && state.hasAllFilesAccess,
                            enabled = state.hasAllFilesAccess,
                            onCheckedChange = { viewModel.setExposeSharedStorage(context, it) },
                        )
                    },
                    colors = clearColors(),
                )
            }

            SettingsSection(title = stringResource(R.string.linux_env_tools_section)) {
                val tools = listOf(
                    "magk-bootstrap" to R.string.linux_env_tool_bootstrap,
                    "magk-pkg" to R.string.linux_env_tool_pkg,
                    "magk-service" to R.string.linux_env_tool_service,
                    "magk-sshd" to R.string.linux_env_tool_sshd,
                    "magk-desktop" to R.string.linux_env_tool_desktop,
                    "magk-doctor" to R.string.linux_env_tool_doctor,
                )
                tools.forEachIndexed { i, (cmd, desc) ->
                    if (i > 0) SettingsRowDivider()
                    ListItem(
                        headlineContent = { Text(cmd, fontFamily = FontFamily.Monospace) },
                        supportingContent = { Text(stringResource(desc)) },
                        colors = clearColors(),
                    )
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }

    confirmRemove?.let { distro ->
        AlertDialog(
            onDismissRequest = { confirmRemove = null },
            title = { Text(stringResource(R.string.linux_env_remove_title, distro.displayName)) },
            text = { Text(stringResource(R.string.linux_env_remove_message)) },
            confirmButton = {
                TextButton(onClick = { confirmRemove = null; viewModel.remove(context, distro) }) {
                    Text(stringResource(R.string.linux_env_remove), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmRemove = null }) { Text(stringResource(R.string.linux_env_cancel)) }
            },
        )
    }

    confirmRestore?.let { b ->
        AlertDialog(
            onDismissRequest = { confirmRestore = null },
            title = { Text(stringResource(R.string.linux_env_restore_title, b.distro.displayName)) },
            text = { Text(stringResource(R.string.linux_env_restore_message)) },
            confirmButton = {
                TextButton(onClick = { confirmRestore = null; viewModel.restore(context, b) }) {
                    Text(stringResource(R.string.linux_env_restore))
                }
            },
            dismissButton = { TextButton(onClick = { confirmRestore = null }) { Text(stringResource(R.string.linux_env_cancel)) } },
        )
    }

    state.error?.let { message ->
        AlertDialog(
            onDismissRequest = { viewModel.dismissError() },
            title = { Text(stringResource(R.string.linux_env_error_title)) },
            text = { Text(message) },
            confirmButton = { TextButton(onClick = { viewModel.dismissError() }) { Text(stringResource(R.string.linux_env_ok)) } },
        )
    }
}

@Composable
private fun DistroRow(
    row: DistroRowState,
    busy: LinuxDistro?,
    progress: DistroInstallProgress?,
    onInstall: () -> Unit,
    onCancel: () -> Unit,
    onSelect: () -> Unit,
    onRemove: () -> Unit,
    onBackup: () -> Unit,
) {
    val context = LocalContext.current
    val d = row.distro
    val details = buildString {
        append(d.libc).append(" · ").append(d.packageManager)
        if (row.installed && row.sizeBytes > 0) append(" · ").append(Formatter.formatShortFileSize(context, row.sizeBytes))
        else if (!row.installed) append(" · ~").append(d.approxDownloadMb).append(" MB")
    }
    Column {
        ListItem(
            headlineContent = { Text(d.displayName) },
            supportingContent = {
                Column {
                    Text(details)
                    val status = when {
                        row.running && row.selected -> stringResource(R.string.linux_env_status_running)
                        row.running -> stringResource(R.string.linux_env_status_running_until_restart)
                        row.selected -> stringResource(R.string.linux_env_status_after_restart)
                        row.installed -> stringResource(R.string.linux_env_status_installed)
                        else -> stringResource(R.string.linux_env_status_not_installed)
                    }
                    Text(status, color = if (row.running) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                }
            },
            colors = clearColors(),
        )
        if (progress != null) {
            val (label, fraction) = progressText(progress)
            Column(Modifier.padding(horizontal = 16.dp)) {
                if (fraction != null) LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth())
                else LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Text(label, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                    TextButton(onClick = onCancel) { Text(stringResource(R.string.linux_env_cancel)) }
                }
            }
        } else {
            Row(
                horizontalArrangement = Arrangement.End,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp),
            ) {
                val idle = busy == null
                if (!d.bundled && !row.running) {
                    TextButton(onClick = onInstall, enabled = idle) {
                        Text(stringResource(if (row.installed) R.string.linux_env_reinstall else R.string.linux_env_install))
                    }
                }
                if (row.installed && !row.selected) {
                    TextButton(onClick = onSelect, enabled = idle) { Text(stringResource(R.string.linux_env_use)) }
                }
                if (row.installed) {
                    TextButton(onClick = onBackup, enabled = idle) { Text(stringResource(R.string.linux_env_backup)) }
                }
                if (!d.bundled && row.installed && !row.running) {
                    TextButton(onClick = onRemove, enabled = idle) {
                        Text(stringResource(R.string.linux_env_remove), color = MaterialTheme.colorScheme.error)
                    }
                }
            }
        }
    }
}

@Composable
private fun progressText(p: DistroInstallProgress): Pair<String, Float?> = when (p) {
    is DistroInstallProgress.Resolving -> stringResource(R.string.linux_env_progress_resolving) to null
    is DistroInstallProgress.Downloading -> {
        val ctx = LocalContext.current
        val done = Formatter.formatShortFileSize(ctx, p.bytes)
        val label = if (p.total > 0) "$done / ${Formatter.formatShortFileSize(ctx, p.total)}" else done
        stringResource(R.string.linux_env_progress_downloading, label) to p.fraction
    }
    is DistroInstallProgress.Verifying -> stringResource(R.string.linux_env_progress_verifying) to null
    is DistroInstallProgress.Extracting -> stringResource(R.string.linux_env_progress_extracting, p.entries) to null
    is DistroInstallProgress.Finalizing -> stringResource(R.string.linux_env_progress_finalizing) to null
}

@Composable
private fun clearColors() = ListItemDefaults.colors(containerColor = Color.Transparent)
