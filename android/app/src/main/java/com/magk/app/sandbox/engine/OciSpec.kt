package com.magk.app.sandbox.engine

/**
 * Minimal JSON writer + OCI runtime-spec generator for `runsc run --bundle`.
 * Self-contained (no org.json) so it works in plain JVM unit tests.
 */
internal object Json {
    fun write(v: Any?): String = StringBuilder().also { append(it, v) }.toString()

    private fun append(sb: StringBuilder, v: Any?) {
        when (v) {
            null -> sb.append("null")
            is Boolean -> sb.append(v)
            is Int, is Long -> sb.append(v)
            is Double -> sb.append(v)
            is String -> quote(sb, v)
            is Map<*, *> -> {
                sb.append('{')
                var first = true
                for ((k, value) in v) {
                    if (!first) sb.append(',')
                    first = false
                    quote(sb, k.toString()); sb.append(':'); append(sb, value)
                }
                sb.append('}')
            }
            is Iterable<*> -> {
                sb.append('[')
                var first = true
                for (e in v) { if (!first) sb.append(','); first = false; append(sb, e) }
                sb.append(']')
            }
            else -> quote(sb, v.toString())
        }
    }

    private fun quote(sb: StringBuilder, s: String) {
        sb.append('"')
        for (c in s) when (c) {
            '"' -> sb.append("\\\"")
            '\\' -> sb.append("\\\\")
            '\n' -> sb.append("\\n")
            '\r' -> sb.append("\\r")
            '\t' -> sb.append("\\t")
            '\b' -> sb.append("\\b")
            '\u000c' -> sb.append("\\f")
            else -> if (c < ' ') sb.append("\\u%04x".format(c.code)) else sb.append(c)
        }
        sb.append('"')
    }
}

object OciSpec {
    /**
     * @param env guest environment (already stripped of PRoot-only variables)
     * @param hostname UTS hostname inside the sandbox
     * @param ownNetNamespace true when the sandbox gets its own network stack
     *        (gVisor netstack, used with `--network=sandbox`)
     * @param limits optional rlimits (RLIMIT_NOFILE, RLIMIT_NPROC) applied inside the sandbox
     */
    fun build(
        spec: SandboxSpec,
        env: Map<String, String>,
        hostname: String = "magk",
        ownNetNamespace: Boolean = false,
        maxProcesses: Int = 0,
        terminal: Boolean = false,
    ): String {
        val namespaces = mutableListOf(
            mapOf("type" to "pid"), mapOf("type" to "ipc"), mapOf("type" to "uts"), mapOf("type" to "mount"),
        )
        if (ownNetNamespace) namespaces.add(mapOf("type" to "network"))

        val rlimits = mutableListOf<Map<String, Any>>(
            mapOf("type" to "RLIMIT_NOFILE", "hard" to 65536L, "soft" to 65536L),
        )
        if (maxProcesses > 0) {
            rlimits.add(mapOf("type" to "RLIMIT_NPROC", "hard" to maxProcesses.toLong(), "soft" to maxProcesses.toLong()))
        }

        val mounts = mutableListOf<Map<String, Any>>()
        for ((host, guest) in spec.binds) {
            mounts.add(mapOf("destination" to guest, "type" to "bind", "source" to host, "options" to listOf("rbind", "rw")))
        }

        val doc = linkedMapOf<String, Any>(
            "ociVersion" to "1.0.0",
            "process" to linkedMapOf(
                "terminal" to terminal,
                "user" to mapOf("uid" to 0, "gid" to 0),
                "args" to spec.guestArgv,
                "env" to env.entries.sortedBy { it.key }.map { "${it.key}=${it.value}" },
                "cwd" to spec.workdir,
                "rlimits" to rlimits,
                "noNewPrivileges" to true,
            ),
            "root" to mapOf("path" to spec.rootfs, "readonly" to false),
            "hostname" to hostname,
            "mounts" to mounts,
            "linux" to mapOf("namespaces" to namespaces),
        )
        return Json.write(doc)
    }
}
