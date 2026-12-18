package com.wanderwildwood.komadori

/**
 * Scenes (12-18): a film cut into named stretches.
 *
 * A scene is not a folder and not a file. It is a name on the frame it starts at
 * ([FrameMeta.scene]) and runs to the frame before the next name, or to the film's
 * end. The name is part of the frame's record, so it goes wherever the frame goes,
 * through every move, paste, undo and renumber, and a scene never has to be found
 * again by counting. The film stays one run of frames with one timing and one sound.
 *
 * Frames that stand before the first name are a scene nobody has named yet (the
 * opening). A film with no name on any frame has no scenes at all.
 */
object Scenes {

    /** As long as a scene's name can be: it has to fit a menu line beside its frames. */
    const val NAME_MAX = 40

    /** One scene: its [name] (empty for the opening) and the frames it covers, 0-based. */
    data class Scene(val name: String, val first: Int, val last: Int) {
        val count: Int get() = last - first + 1
        val range: IntRange get() = first..last
        /** The frames before the film's first named scene. */
        val opening: Boolean get() = name.isEmpty()
    }

    /** A typed name as it is kept: one line, no control characters, trimmed, at most [NAME_MAX]. */
    fun clean(s: String): String = s.filter { !it.isISOControl() }.trim().take(NAME_MAX).trim()

    /** The film's scenes in order, covering every one of its [n] frames; empty when none is named. */
    fun list(meta: List<FrameMeta>, n: Int): List<Scene> {
        val starts = (0 until n).filter { meta.getOrNull(it)?.scene?.isNotEmpty() == true }
        if (starts.isEmpty()) return emptyList()
        val out = ArrayList<Scene>(starts.size + 1)
        if (starts.first() > 0) out += Scene("", 0, starts.first() - 1)
        starts.forEachIndexed { k, s -> out += Scene(meta[s].scene, s, (starts.getOrNull(k + 1) ?: n) - 1) }
        return out
    }

    /** Which of [scenes] holds [frame], or -1. */
    fun indexAt(scenes: List<Scene>, frame: Int): Int = scenes.indexOfFirst { frame in it.range }

    /** The scene's place in the list a name at [frame] would make: 1 for the first. */
    fun numberFor(meta: List<FrameMeta>, n: Int, frame: Int): Int {
        val before = (0 until frame.coerceIn(0, n)).count { meta.getOrNull(it)?.scene?.isNotEmpty() == true }
        // The frames before the first name count as a scene too, once there is one.
        val opening = frame > 0 && meta.getOrNull(0)?.scene.isNullOrEmpty()
        return before + (if (opening) 1 else 0) + 1
    }

    /** A whole scene lifted and set down: these frames, before the frame now at [gap]. */
    data class Move(val picked: List<Int>, val gap: Int)

    /**
     * Scene [k] changing places with the one before it ([earlier]) or after it, or
     * null when there is no such neighbour.
     */
    fun move(scenes: List<Scene>, k: Int, earlier: Boolean): Move? {
        val s = scenes.getOrNull(k) ?: return null
        val other = scenes.getOrNull(if (earlier) k - 1 else k + 1) ?: return null
        return Move(s.range.toList(), if (earlier) other.first else other.last + 1)
    }

    /**
     * Whether that move takes the unnamed opening out of first place. It then needs a
     * name of its own, or its frames would simply join the scene they land behind.
     */
    fun moveNamesOpening(scenes: List<Scene>, k: Int, earlier: Boolean): Boolean =
        scenes.firstOrNull()?.opening == true && (k == 0 && !earlier || k == 1 && earlier)

    /** The beats [scene] runs for. */
    fun beats(scene: Scene, holdAt: (Int) -> Int): Long = scene.range.sumOf { holdAt(it).toLong() }

    /** The beats of film that come before [scene]: where its sound starts. */
    fun beatsBefore(scene: Scene, holdAt: (Int) -> Int): Long = (0 until scene.first).sumOf { holdAt(it).toLong() }

    /** [name] as part of a file name: nothing a file picker or a card would refuse. */
    fun fileWord(name: String): String =
        name.map { if (it.isLetterOrDigit() || it == ' ' || it == '-' || it == '_') it else '_' }
            .joinToString("").trim().ifEmpty { "scene" }

    /** What is remembered across the file picker: the scene's frames and the film's length then. */
    fun remembered(scene: Scene, n: Int): String = "${scene.first} ${scene.last} $n"

    /** The frames a remembered export names, or null when the film has changed length since or it is not one. */
    fun recall(text: String?, n: Int): IntRange? {
        val p = text?.trim()?.split(' ')?.map { it.toIntOrNull() ?: return null } ?: return null
        if (p.size != 3 || p[2] != n || p[0] < 0 || p[1] < p[0] || p[1] >= n) return null
        return p[0]..p[1]
    }
}
