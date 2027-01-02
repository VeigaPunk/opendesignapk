package com.opdcode.engine.files

/** One file as a branch changed it. [lines] is null when there is no text to compare. */
data class FileDiff(val path: String, val kind: Kind, val lines: List<DiffLine>?, val added: Int = 0, val removed: Int = 0) {
    enum class Kind { ADDED, CHANGED, REMOVED }
}

/** A line of a comparison, or the gap between two places that changed. */
data class DiffLine(val kind: Kind, val text: String, val number: Int = 0) {
    enum class Kind { SAME, ADDED, REMOVED, GAP }
}

/** What a merge did. With [conflicts] nothing was merged, or the files named there hold both sides between markers. */
data class MergeResult(val changed: List<String>, val conflicts: List<String> = emptyList())

/**
 * A second copy of a project's files on a branch of its own, like a git worktree: work in it touches nothing
 * else until it is merged. [versions] keeps what the copy started from, so a merge can tell who changed what.
 */
class Worktree(val files: ProjectFiles, val versions: Versions) {
    /** False before [start] and after [remove]. */
    val exists: Boolean get() = versions.base() != null

    /** Copies everything in [main] here. */
    fun start(main: ProjectFiles) {
        remove()
        main.list().forEach { files.write(it.path, main.read(it.path)) }
        // From the copy: whoever works on the main files does not stop for this.
        versions.setBase(versions.snapshot(files))
    }

    fun remove() {
        files.list().forEach { files.delete(it.path) }
        versions.clear()
    }

    /** What differs from the start of the branch. */
    fun changes(): VersionChange = VersionChange.between(versions.base().orEmpty(), hashes(files))

    /** The same for the same files, whatever happened in between. */
    fun fingerprint(): String = hashOf(hashes(files).entries.sortedBy { it.key }.joinToString("\n") { "${it.key} ${it.value}" }.encodeToByteArray())

    /**
     * Brings the branch's changes into [main]. Lines that both sides changed stop it before anything is written,
     * unless [mark] is set: then both sides end up in the file for somebody to settle.
     */
    fun mergeInto(main: ProjectFiles, branch: String, mark: Boolean = false): MergeResult {
        val open = unsettled()
        if (open.isNotEmpty() && !mark) throw FileRuleException("${open.joinToString()} still ${if (open.size == 1) "has" else "have"} both sides of an earlier conflict. Settle that first.")
        val plan = plan(side(main), side(files), intoMain = true, branch)
        if (plan.conflicts.isNotEmpty() && !mark) return MergeResult(emptyList(), plan.conflicts)
        return plan.write(main)
    }

    /**
     * Brings what changed in [main] since the start into the branch, which counts as started from there afterwards.
     * Lines that both sides changed are kept twice between markers in the files it names.
     */
    fun updateFrom(main: ProjectFiles, branch: String): MergeResult {
        // One look at the main files for both the merge and the new start; a change that lands in between must not get lost.
        val now = versions.snapshot(main)
        val result = plan(Side(now) { versions.content(now.getValue(it)) }, side(files), intoMain = false, branch).write(files)
        versions.setBase(now)
        return result
    }

    /** Files in which an update left markers. */
    fun unsettled(): List<String> = changes().let { it.added + it.changed }.filter { path -> Lines.of(path, files.read(path))?.let(Lines::unsettled) == true }

    private class Plan(val write: Map<String, ByteArray>, val delete: List<String>, val conflicts: List<String>) {
        fun write(to: ProjectFiles): MergeResult {
            // Checked before the first write, so that a full project is not left half merged.
            val after = to.list().filter { it.path !in write && it.path !in delete }
            if (after.size + write.size > to.limits.count) throw FileRuleException("Together that is more than ${to.limits.count} files, so nothing was merged.")
            if (after.sumOf { it.size } + write.values.sumOf { it.size.toLong() } > to.limits.project) throw FileRuleException("Together the files are too large for one project, so nothing was merged.")
            delete.forEach(to::delete)
            write.forEach { (path, bytes) -> to.write(path, bytes) }
            return MergeResult((write.keys + delete).sorted(), conflicts)
        }
    }

    private class Side(val hashes: Map<String, String>, val read: (String) -> ByteArray)

    private fun side(files: ProjectFiles) = Side(hashes(files), files::read)

    /** What has to change in the main files, or else in the branch, to have both. Markers always name the main files first. */
    private fun plan(main: Side, own: Side, intoMain: Boolean, branch: String): Plan {
        val base = versions.base() ?: throw FileRuleException("This branch has no files of its own.")
        val there = if (intoMain) main.hashes else own.hashes
        val other = if (intoMain) own else main
        val write = LinkedHashMap<String, ByteArray>()
        val delete = mutableListOf<String>()
        val conflicts = mutableListOf<String>()
        (base.keys + main.hashes.keys + own.hashes.keys).sorted().forEach { path ->
            val was = base[path]
            val new = other.hashes[path]
            if (new == was || new == there[path]) return@forEach
            if (there[path] == was) {
                if (new == null) delete += path else write[path] = other.read(path)
                return@forEach
            }
            val merged = if (new == null || there[path] == null) null else merge(path, was, main.read(path), own.read(path), branch)
            if (merged == null) {
                // One side deleted it, or there are no lines to merge: the side with content wins over none, and the files there win over others.
                conflicts += path
                if (there[path] == null) write[path] = other.read(path)
            } else {
                if (merged.conflicts > 0) conflicts += path
                val both = merged.lines.joinToString("\n").encodeToByteArray()
                if (hashOf(both) != there[path]) write[path] = both
            }
        }
        // A file cannot lie where the other side has a folder of the same name.
        val kept = there.keys - delete.toSet() + write.keys
        kept.firstOrNull { path -> kept.any { it.startsWith("$path/") } }?.let { throw FileRuleException("$it is a file on one side and a folder on the other. Rename one of them first.") }
        return Plan(write, delete, conflicts)
    }

    private fun merge(path: String, was: String?, mine: ByteArray, theirs: ByteArray, branch: String): Lines.Merged? {
        val base = if (was == null) emptyList() else Lines.of(path, versions.content(was)) ?: return null
        return Lines.merge(base, Lines.of(path, mine) ?: return null, Lines.of(path, theirs) ?: return null, MAIN, branch)
    }

    /** Every change since the start of the branch, with [around] unchanged lines on both sides of it. */
    fun diff(around: Int = 3): List<FileDiff> {
        val base = versions.base().orEmpty()
        val change = changes()
        fun old(path: String) = Lines.of(path, versions.content(base.getValue(path)))
        fun now(path: String) = Lines.of(path, files.read(path))
        val all = change.added.map { compare(it, FileDiff.Kind.ADDED, emptyList(), now(it), around) } +
            change.changed.map { compare(it, FileDiff.Kind.CHANGED, old(it), now(it), around) } +
            change.removed.map { compare(it, FileDiff.Kind.REMOVED, old(it), emptyList(), around) }
        return all.sortedWith { a, b -> compareInTree(a.path, b.path) }
    }

    private fun compare(path: String, kind: FileDiff.Kind, before: List<String>?, after: List<String>?, around: Int): FileDiff {
        if (before == null || after == null) return FileDiff(path, kind, null)
        // The empty piece after the last line break is no line.
        val old = if (before.lastOrNull() == "") before.dropLast(1) else before
        val new = if (after.lastOrNull() == "") after.dropLast(1) else after
        val changes = Lines.changes(old, new)
        val out = mutableListOf<DiffLine>()
        var shown = 0
        changes.forEachIndexed { index, change ->
            val from = maxOf(shown, change.start - around)
            if (from > shown) out += DiffLine(DiffLine.Kind.GAP, "")
            for (at in from until change.start) out += DiffLine(DiffLine.Kind.SAME, new[at], at + 1)
            for (at in change.from until change.to) out += DiffLine(DiffLine.Kind.REMOVED, old[at], at + 1)
            for (at in change.start until change.end) out += DiffLine(DiffLine.Kind.ADDED, new[at], at + 1)
            val next = changes.getOrNull(index + 1)?.start ?: new.size
            shown = minOf(next, change.end + around)
            for (at in change.end until shown) out += DiffLine(DiffLine.Kind.SAME, new[at], at + 1)
        }
        if (changes.isNotEmpty() && shown < new.size) out += DiffLine(DiffLine.Kind.GAP, "")
        return FileDiff(path, kind, out, changes.sumOf { it.end - it.start }, changes.sumOf { it.to - it.from })
    }

    private fun hashes(files: ProjectFiles): Map<String, String> = files.list().associate { it.path to hashOf(files.read(it.path)) }

    companion object {
        /** What the files of the project itself are called in a conflict. */
        const val MAIN = "main"
    }
}
