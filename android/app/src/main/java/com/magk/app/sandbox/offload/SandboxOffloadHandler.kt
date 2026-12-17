package com.magk.app.sandbox.offload

import android.content.Context
import com.magk.app.sandbox.NativeOffloadHandler
import com.magk.app.sandbox.NativeOffloadRequest
import com.magk.app.sandbox.NativeOffloadResult
import com.magk.app.sandbox.RootfsManager
import com.magk.app.sandbox.engine.AgentRequests
import com.magk.app.sandbox.engine.EngineRuntime
import com.magk.app.sandbox.engine.RequestKind
import com.magk.app.sandbox.engine.toolchain.ToolchainCatalog
import org.json.JSONArray
import org.json.JSONObject

/**
 * android-sandbox — the assistant's view of the Advanced sandbox.
 *
 *   android-sandbox status
 *   android-sandbox snapshot list
 *   android-sandbox snapshot create [--name N]
 *   android-sandbox request <engine|limits|network|rollback> <value> --reason "why"
 *   android-sandbox requests
 *
 * Reading state and taking a snapshot are always allowed. Changing the engine,
 * resource profile or network mode, or rolling back, is only ever a REQUEST: the
 * user approves or denies it in Settings > Linux Environment > Advanced sandbox.
 */
class SandboxOffloadHandler(private val context: Context) : NativeOffloadHandler {
    override fun handle(request: NativeOffloadRequest): NativeOffloadResult {
        val args = OffloadArgs(request.argv.drop(1))
        if (args.hasFlag("h", "help")) return NativeOffloadResult(0, HELP)
        return try {
            EngineRuntime.init(context)
            val pos = args.positional
            when (pos.firstOrNull() ?: "status") {
                "status" -> ok(status(), args)
                "snapshot" -> snapshot(pos.drop(1), args)
                "request" -> request(pos.drop(1), args)
                "requests" -> ok(JSONObject().put("requests", requestsJson()), args)
                else -> NativeOffloadResult(2, "android-sandbox: unknown subcommand '${pos.first()}'\n$HELP")
            }
        } catch (t: Throwable) {
            val body = JSONObject().put("error", "internal").put("message", t.message ?: t.javaClass.simpleName).toString()
            NativeOffloadResult(1, OffloadOutput.formatBody(body, args) + "\n")
        }
    }

    private fun ok(o: JSONObject, args: OffloadArgs) = NativeOffloadResult(0, OffloadOutput.formatBody(o.toString(), args) + "\n")
    private fun fail(code: String, msg: String, args: OffloadArgs) =
        NativeOffloadResult(1, OffloadOutput.formatBody(JSONObject().put("error", code).put("message", msg).toString(), args) + "\n")

    private fun status(): JSONObject {
        val mgr = EngineRuntime.manager
        val d = mgr.decision()
        val g = mgr.cachedGVisorStatus()
        val lim = EngineRuntime.effectiveLimits(context)
        val rootfs = RootfsManager.getInstance(context.applicationContext).rootfsDir
        return JSONObject()
            .put("engine", JSONObject().put("requested", d.requested.id).put("effective", d.effective.id).put("reason", d.reason)
                .put("gvisor", g?.let { JSONObject().put("state", it.state.name).put("detail", it.detail) } ?: JSONObject.NULL))
            .put("network_mode", mgr.settings.networkMode.id)
            .put("limits", JSONObject().put("profile", EngineRuntime.limitSettings.profile.id)
                .put("cpu_percent", lim.cpuPercent).put("memory_mb", lim.memoryMb).put("max_processes", lim.maxProcesses))
            .put("live", JSONArray().also { a -> EngineRuntime.governor.usage().forEach {
                a.put(JSONObject().put("label", it.label).put("rss_mb", it.rssMb).put("cpu_percent", it.cpuPercent.toInt()).put("processes", it.processes)) } })
            .put("protection_events", JSONArray().also { a -> EngineRuntime.recentEvents().take(5).forEach {
                a.put(JSONObject().put("kind", it.kind.name).put("detail", it.detail)) } })
            .put("snapshots", EngineRuntime.snapshotStore(context).list().size)
            .put("last_rollback", EngineRuntime.lastRollback(context)?.let { o ->
                JSONObject().put("snapshot", o.snapshotId).put("at", o.atMs).put("success", o.success)
                    .put("restored_files", o.restoredFiles).put("deleted_entries", o.deletedEntries)
                    .put("problems", JSONArray(o.problems.take(5)))
            } ?: JSONObject.NULL)
            .put("toolchains_installed", JSONArray(ToolchainCatalog.installed(rootfs).keys.toList()))
            .put("pending_requests", EngineRuntime.requests.pending().size)
    }

    private fun snapshot(rest: List<String>, args: OffloadArgs): NativeOffloadResult {
        val store = EngineRuntime.snapshotStore(context)
        return when (rest.firstOrNull()) {
            "list" -> ok(JSONObject().put("snapshots", JSONArray().also { a -> store.list().forEach {
                a.put(JSONObject().put("id", it.id).put("name", it.name).put("created_at", it.createdAt).put("files", it.files).put("auto", it.auto).put("skipped", it.skipped)) } }), args)
            "create" -> {
                val name = args.get("name") ?: "Assistant snapshot"
                val info = store.create(name, auto = false, note = "created by the assistant")
                // `skipped` > 0 means some paths could not be read and are NOT in this snapshot; say which.
                ok(JSONObject().put("id", info.id).put("name", info.name).put("files", info.files).put("bytes", info.bytes)
                    .put("skipped", info.skipped)
                    .put("skipped_paths", JSONArray(store.skippedEntries(info.id).take(20))), args)
            }
            else -> NativeOffloadResult(2, "android-sandbox snapshot: expected list | create\n$HELP")
        }
    }

    private fun request(rest: List<String>, args: OffloadArgs): NativeOffloadResult {
        val kind = RequestKind.fromId(rest.getOrNull(0)) ?: return fail("bad_kind", "kind must be one of: engine, limits, network, rollback", args)
        val value = rest.getOrNull(1) ?: return fail("missing_value", "usage: android-sandbox request <kind> <value> --reason \"why\"", args)
        val ids = if (kind == RequestKind.ROLLBACK) EngineRuntime.snapshotStore(context).list().map { it.id }.toSet() else emptySet()
        AgentRequests.validate(kind, value, ids)?.let { return fail("invalid_value", it, args) }
        val reason = args.get("reason").orEmpty()
        if (reason.isBlank()) return fail("missing_reason", "--reason is required so the user knows why you are asking", args)
        val r = EngineRuntime.requests.add(kind, value, reason)
        return ok(JSONObject().put("request_id", r.id).put("status", "pending")
            .put("next", "Nothing changed yet. Tell the user to open Settings > Storage > Linux Environment > Advanced sandbox and approve the request."), args)
    }

    private fun requestsJson() = JSONArray().also { a -> EngineRuntime.requests.all().forEach {
        a.put(JSONObject().put("id", it.id).put("kind", it.kind.id).put("value", it.value).put("status", it.status.name.lowercase()).put("reason", it.reason)) } }

    companion object {
        const val HELP = """android-sandbox — advanced sandbox status, snapshots and change requests
  status                                  engine, network mode, limits, live usage, protection events
  snapshot list | create [--name N]       list or take a rootfs snapshot (safe, always allowed)
  request <kind> <value> --reason "..."   ask the USER to change something; nothing changes until they approve
      engine   proot | gvisor
      limits   unlimited | light | balanced | performance
      network  host | virtual | passt
      rollback <snapshot id>
  requests                                the state of your requests
"""
    }
}
