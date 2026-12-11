package com.magk.app.ui.sandbox

import android.content.Context
import android.os.Build
import android.os.Environment
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.magk.app.sandbox.PRootKernel
import com.magk.app.sandbox.distro.DistroInstallProgress
import com.magk.app.sandbox.distro.DistroManager
import com.magk.app.sandbox.distro.LinuxDistro
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class DistroRowState(
    val distro: LinuxDistro,
    val installed: Boolean,
    val running: Boolean,
    val selected: Boolean,
    val sizeBytes: Long,
)

data class LinuxEnvironmentUiState(
    val rows: List<DistroRowState> = emptyList(),
    /** Distribution currently being downloaded/installed, if any. */
    val busyDistro: LinuxDistro? = null,
    val progress: DistroInstallProgress? = null,
    val error: String? = null,
    /** Selected distribution differs from the running one: a restart applies it. */
    val restartPending: Boolean = false,
    val exposeSharedStorage: Boolean = false,
    val hasAllFilesAccess: Boolean = false,
    val backups: List<DistroManager.Backup> = emptyList(),
    /** A backup or restore is running. */
    val backupBusy: Boolean = false,
)

class LinuxEnvironmentViewModel : ViewModel() {

    private val _uiState = MutableStateFlow(LinuxEnvironmentUiState())
    val uiState: StateFlow<LinuxEnvironmentUiState> = _uiState.asStateFlow()

    private var job: Job? = null

    fun refresh(context: Context) {
        val manager = DistroManager.getInstance(context)
        viewModelScope.launch {
            val rows = withContext(Dispatchers.IO) {
                LinuxDistro.entries.map { d ->
                    val installed = d.bundled || manager.isInstalled(d)
                    DistroRowState(
                        distro = d,
                        installed = installed,
                        running = d == manager.running,
                        selected = d == manager.selected,
                        sizeBytes = if (installed) manager.sizeOf(d) else 0L,
                    )
                }
            }
            val backups = withContext(Dispatchers.IO) { manager.listBackups() }
            _uiState.update {
                it.copy(
                    rows = rows,
                    backups = backups,
                    restartPending = manager.selected != manager.running,
                    exposeSharedStorage = manager.exposeSharedStorage,
                    hasAllFilesAccess = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && Environment.isExternalStorageManager(),
                )
            }
        }
    }

    fun install(context: Context, distro: LinuxDistro) {
        if (job?.isActive == true) return
        val manager = DistroManager.getInstance(context)
        job = viewModelScope.launch {
            _uiState.update { it.copy(busyDistro = distro, progress = DistroInstallProgress.Resolving, error = null) }
            try {
                manager.install(distro) { p -> _uiState.update { it.copy(progress = p) } }
            } catch (c: kotlinx.coroutines.CancellationException) {
                throw c
            } catch (t: Throwable) {
                _uiState.update { it.copy(error = t.message ?: t.javaClass.simpleName) }
            } finally {
                _uiState.update { it.copy(busyDistro = null, progress = null) }
                refresh(context)
            }
        }
    }

    fun cancel() {
        job?.cancel()
    }

    fun select(context: Context, distro: LinuxDistro) {
        runCatching { DistroManager.getInstance(context).select(distro) }
            .onFailure { t -> _uiState.update { it.copy(error = t.message) } }
        refresh(context)
    }

    fun remove(context: Context, distro: LinuxDistro) {
        if (job?.isActive == true) return
        job = viewModelScope.launch {
            runCatching { DistroManager.getInstance(context).remove(distro) }
                .onFailure { t -> _uiState.update { it.copy(error = t.message) } }
            refresh(context)
        }
    }

    fun setExposeSharedStorage(context: Context, enabled: Boolean) {
        DistroManager.getInstance(context).exposeSharedStorage = enabled
        // Applies to every shell started from now on.
        PRootKernel.applySharedStorageBind(context)
        refresh(context)
    }

    fun backup(context: Context, distro: LinuxDistro) = runBackupJob(context) {
        DistroManager.getInstance(context).backup(distro)
    }

    fun restore(context: Context, backup: DistroManager.Backup) = runBackupJob(context) {
        DistroManager.getInstance(context).restore(backup)
    }

    fun deleteBackup(context: Context, backup: DistroManager.Backup) {
        DistroManager.getInstance(context).deleteBackup(backup)
        refresh(context)
    }

    private fun runBackupJob(context: Context, block: suspend () -> Unit) {
        if (job?.isActive == true) return
        job = viewModelScope.launch {
            _uiState.update { it.copy(backupBusy = true, error = null) }
            try {
                block()
            } catch (c: kotlinx.coroutines.CancellationException) {
                throw c
            } catch (t: Throwable) {
                _uiState.update { it.copy(error = t.message ?: t.javaClass.simpleName) }
            } finally {
                _uiState.update { it.copy(backupBusy = false) }
                refresh(context)
            }
        }
    }

    fun dismissError() = _uiState.update { it.copy(error = null) }

    fun restart(context: Context) = DistroManager.getInstance(context).restartApp()
}
