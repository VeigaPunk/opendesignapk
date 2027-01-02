package com.opdcode.engine.files

/** Lines [from] until [to] of the old text became lines [start] until [end] of the new one. */
internal data class LineChange(val from: Int, val to: Int, val start: Int, val end: Int)

/** Compares and merges texts line by line, the way git does. */
internal object Lines {
    /** Texts that differ in more lines than this count as changed in one piece. It bounds time and memory on a phone. */
    private const val MOST_EDITS = 1_200

    /** The text of a file, or null for one that is not text. A `\r` stays at the end of its line, so nothing is lost. */
    fun of(path: String, bytes: ByteArray): List<String>? {
        if (!ProjectPath.isText(path) || bytes.any { it == 0.toByte() }) return null
        val text = bytes.decodeToString()
        return if (text.encodeToByteArray().contentEquals(bytes)) text.split('\n') else null
    }

    /** What turns [old] into [new], from top to bottom. Changes never touch each other. */
    fun changes(old: List<String>, new: List<String>): List<LineChange> {
        var head = 0
        while (head < old.size && head < new.size && old[head] == new[head]) head++
        var tail = 0
        while (tail < old.size - head && tail < new.size - head && old[old.size - 1 - tail] == new[new.size - 1 - tail]) tail++
        val a = old.subList(head, old.size - tail)
        val b = new.subList(head, new.size - tail)
        if (a.isEmpty() && b.isEmpty()) return emptyList()
        if (a.isEmpty() || b.isEmpty()) return listOf(LineChange(head, head + a.size, head, head + b.size))
        val same = common(a, b) ?: return listOf(LineChange(head, head + a.size, head, head + b.size))
        val out = mutableListOf<LineChange>()
        var x = 0
        var y = 0
        (same + (a.size to b.size)).forEach { (i, j) ->
            if (i > x || j > y) out += LineChange(head + x, head + i, head + y, head + j)
            x = i + 1
            y = j + 1
        }
        return out
    }

    /** The pairs of equal lines on the shortest way from [a] to [b] (Myers), or null when that is too long. */
    private fun common(a: List<String>, b: List<String>): List<Pair<Int, Int>>? {
        val most = minOf(a.size + b.size, MOST_EDITS)
        val best = IntArray(2 * most + 3)
        val middle = most + 1
        // For every number of edits, how far each diagonal got before it.
        val steps = ArrayList<IntArray>()
        for (edits in 0..most) {
            steps += best.copyOfRange(middle - edits - 1, middle + edits + 2)
            for (k in -edits..edits step 2) {
                var x = if (k == -edits || (k != edits && best[middle + k - 1] < best[middle + k + 1])) best[middle + k + 1] else best[middle + k - 1] + 1
                while (x < a.size && x - k < b.size && a[x] == b[x - k]) x++
                best[middle + k] = x
                if (x >= a.size && x - k >= b.size) return back(steps, a.size, b.size)
            }
        }
        return null
    }

    private fun back(steps: List<IntArray>, width: Int, height: Int): List<Pair<Int, Int>> {
        val out = ArrayList<Pair<Int, Int>>()
        var x = width
        var y = height
        for (edits in steps.lastIndex downTo 0) {
            val best = steps[edits]
            val middle = edits + 1
            val k = x - y
            val before = if (k == -edits || (k != edits && best[middle + k - 1] < best[middle + k + 1])) k + 1 else k - 1
            val fromX = if (edits == 0) 0 else best[middle + before]
            val fromY = if (edits == 0) 0 else fromX - before
            while (x > fromX && y > fromY && x > 0 && y > 0) {
                x--
                y--
                out += x to y
            }
            x = fromX
            y = fromY
        }
        return out.asReversed()
    }

    class Merged(val lines: List<String>, val conflicts: Int)

    /**
     * Both changes to [base] in one text. Where the two touch the same lines in different ways, both stay in it
     * between markers that name [ourName] and [theirName].
     */
    fun merge(base: List<String>, ours: List<String>, theirs: List<String>, ourName: String, theirName: String): Merged {
        val left = changes(base, ours)
        val right = changes(base, theirs)
        val out = ArrayList<String>()
        var conflicts = 0
        var at = 0
        var i = 0
        var j = 0
        // How many lines each side is ahead of the base up to here.
        var leftShift = 0
        var rightShift = 0
        while (i < left.size || j < right.size) {
            val from = minOf(left.getOrNull(i)?.from ?: Int.MAX_VALUE, right.getOrNull(j)?.from ?: Int.MAX_VALUE)
            var to = from
            val firstLeft = i
            val firstRight = j
            val ourStart = from + leftShift
            val theirStart = from + rightShift
            while (true) {
                val a = left.getOrNull(i)?.takeIf { it.from <= to }
                val b = right.getOrNull(j)?.takeIf { it.from <= to }
                if (a != null) {
                    to = maxOf(to, a.to)
                    leftShift += (a.end - a.start) - (a.to - a.from)
                    i++
                } else if (b != null) {
                    to = maxOf(to, b.to)
                    rightShift += (b.end - b.start) - (b.to - b.from)
                    j++
                } else {
                    break
                }
            }
            out += base.subList(at, from)
            val mine = ours.subList(ourStart, to + leftShift)
            val other = theirs.subList(theirStart, to + rightShift)
            when {
                j == firstRight || mine == other -> out += mine
                i == firstLeft -> out += other
                else -> {
                    conflicts++
                    out += "$OURS $ourName"
                    out += mine
                    out += MIDDLE
                    out += other
                    out += "$THEIRS $theirName"
                }
            }
            at = to
        }
        out += base.subList(at, base.size)
        return Merged(out, conflicts)
    }

    /** Whether a text still has the markers of a merge that nobody has settled. */
    fun unsettled(lines: List<String>): Boolean = lines.any { it.startsWith("$OURS ") } && lines.any { it.trimEnd('\r') == MIDDLE } && lines.any { it.startsWith("$THEIRS ") }

    private const val OURS = "<<<<<<<"
    private const val MIDDLE = "======="
    private const val THEIRS = ">>>>>>>"
}
