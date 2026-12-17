package com.magk.app.sandbox.engine.limits

import java.io.File

/**
 * The few fields of /proc/<pid>/stat the governor needs.
 *
 * [childTicks] is cutime+cstime: CPU time of children this process has already
 * waited for. A short-lived process (a compiler invoked by make, a `sh -c`) is
 * gone before the next sample, so its own row is never seen; its CPU time is
 * only visible here, in its parent's row.
 */
data class ProcStat(val pid: Int, val ppid: Int, val state: Char, val cpuTicks: Long, val rssPages: Long, val childTicks: Long = 0)

interface ProcSource {
    fun listPids(): List<Int>
    fun stat(pid: Int): ProcStat?
}

object ProcStatParser {
    /**
     * Parses `pid (comm) S ppid ... utime stime ... rss ...`. The command name
     * may contain spaces and parentheses, so fields are counted from the LAST ')'.
     */
    fun parse(line: String): ProcStat? {
        val open = line.indexOf('(')
        val close = line.lastIndexOf(')')
        if (open < 1 || close < open) return null
        val pid = line.substring(0, open).trim().toIntOrNull() ?: return null
        val rest = line.substring(close + 1).trim().split(' ')
        if (rest.size < 22) return null
        return try {
            ProcStat(
                pid = pid,
                state = rest[0][0],
                ppid = rest[1].toInt(),
                cpuTicks = rest[11].toLong() + rest[12].toLong(),
                rssPages = rest[21].toLong(),
                childTicks = (rest[13].toLong() + rest[14].toLong()).coerceAtLeast(0),
            )
        } catch (_: Exception) { null }
    }
}

/** Real /proc reader. Same-uid processes are always readable, which covers everything the app spawns. */
class ProcFs(private val procRoot: File = File("/proc")) : ProcSource {
    override fun listPids(): List<Int> = procRoot.list()?.mapNotNull { it.toIntOrNull() } ?: emptyList()
    override fun stat(pid: Int): ProcStat? = try {
        ProcStatParser.parse(File(procRoot, "$pid/stat").readText())
    } catch (_: Exception) { null }
}

object ProcTree {
    /** [root] and every descendant, from one consistent snapshot of [all]. */
    fun subtree(root: Int, all: Collection<ProcStat>): List<ProcStat> {
        val byParent = all.groupBy { it.ppid }
        val byPid = all.associateBy { it.pid }
        val out = ArrayList<ProcStat>()
        val seen = HashSet<Int>()
        val queue = ArrayDeque<Int>()
        byPid[root]?.let { queue.add(root) }
        while (queue.isNotEmpty()) {
            val p = queue.removeFirst()
            if (!seen.add(p)) continue
            byPid[p]?.let { out.add(it) }
            byParent[p]?.forEach { queue.add(it.pid) }
        }
        return out
    }
}
