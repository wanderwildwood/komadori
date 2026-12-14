package com.wanderwildwood.komadori

/**
 * The app's palette, "Earth": a charcoal ground, surfaces a shade lighter with a thin edge,
 * off-white words, clay for the one main action, moss for whatever is switched on. Nothing
 * else is coloured; no gradients, no shadows.
 *
 * The app also runs on an E Ink phone, which shows only lightness. So every pair that has to
 * be told apart is held to a luminance bar, measured with the same arithmetic as the strip's
 * tints ([Tint.contrast]): 4.5 : 1 for words, 3 : 1 for a state (on against off, the chosen
 * segment against the others, the shutter against the ground). [PAIRS] is that table, and
 * EarthTest holds every line of it.
 *
 * Pure numbers, no Android: the views are dressed in EarthViews.kt.
 */
object Earth {

    /** The ground every screen stands on. */
    const val GROUND = 0xFF23211E.toInt()

    /** A button, a card, a panel: a shade up from the ground. */
    const val SURFACE = 0xFF2E2B27.toInt()

    /** The 1 dp edge round a surface. */
    const val EDGE = 0xFF4A453E.toInt()

    /** Words. */
    const val TEXT = 0xFFECE6DA.toInt()

    /** Quiet words: a count's unit, a hint, a value beside its name. */
    const val QUIET = 0xFFB5AC9C.toInt()

    /** The shutter's fill, and the one main action of a page (Save). */
    const val CLAY = 0xFFB9714A.toInt()

    /**
     * The shutter's ring, and the words of an action that cannot be taken back (Delete).
     * Clay, a step lighter, so caution stays in the one warm family rather than adding a red.
     */
    const val CLAY_EDGE = 0xFFD08A62.toInt()
    /** The shutter for the moment a frame is taken: clay, darker, as a pressed button. */
    const val CLAY_PRESSED = 0xFF855135.toInt()

    /**
     * Anything switched on: a toggle that is on, the chosen segment.
     *
     * ⚠ Lighter than the mock's #5F6B47, and carrying dark words instead of light ones. The
     * mock's moss measured **2.47 : 1** against a surface, so on an E Ink panel an Onion that
     * is on and a Lock that is off were two near-identical greys. No moss dark enough to keep
     * light words at 4.5 : 1 can also stand 3 : 1 off a surface (the two bars cross at about
     * 2.7 : 1), so the words went dark instead, the way they already are on clay: lit things
     * carry ink.
     */
    const val MOSS = 0xFF7C8B5C.toInt()

    /**
     * The shutter's fill while a press would be refused (a frame still landing, an edit
     * running): a bare surface inside the clay ring, so ready and refused differ by
     * lightness, not hue. The edge shade measured only 2.50 : 1 against clay.
     */
    const val SHUTTER_REFUSED = SURFACE

    /** Words on clay and on moss. */
    const val INK = 0xFF1B1917.toInt()

    /** The bar words are held to. */
    const val TEXT_MIN = 4.5

    /** The bar a state (on, chosen, current) is held to. */
    const val STATE_MIN = 3.0

    /** One pair that must be told apart, and how far apart it must be. */
    data class Need(val what: String, val front: Int, val back: Int, val min: Double) {
        val ratio: Double get() = Tint.contrast(front, back)
    }

    val PAIRS: List<Need> = listOf(
        Need("words on the ground", TEXT, GROUND, TEXT_MIN),
        Need("words on a surface", TEXT, SURFACE, TEXT_MIN),
        Need("quiet words on the ground", QUIET, GROUND, TEXT_MIN),
        Need("quiet words on a surface", QUIET, SURFACE, TEXT_MIN),
        Need("words on clay", INK, CLAY, TEXT_MIN),
        Need("words on moss", INK, MOSS, TEXT_MIN),
        Need("caution words on a surface", CLAY_EDGE, SURFACE, TEXT_MIN),
        Need("caution words on the ground", CLAY_EDGE, GROUND, TEXT_MIN),
        Need("on against off (moss and a surface)", MOSS, SURFACE, STATE_MIN),
        Need("on against the ground", MOSS, GROUND, STATE_MIN),
        Need("the shutter against the ground", CLAY, GROUND, STATE_MIN),
        Need("the shutter's ring against the ground", CLAY_EDGE, GROUND, STATE_MIN),
        Need("the shutter ready against refused", CLAY, SHUTTER_REFUSED, STATE_MIN),
        Need("the current frame against the strip", Tint.CURRENT, Tint.PLAIN, STATE_MIN),
        Need("a marked frame against the strip", Tint.MARKED, Tint.PLAIN, STATE_MIN),
        Need("the current frame against a marked one", Tint.CURRENT, Tint.MARKED, STATE_MIN),
    )
}
