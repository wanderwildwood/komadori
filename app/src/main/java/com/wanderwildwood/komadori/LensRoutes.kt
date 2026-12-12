package com.wanderwildwood.komadori

import kotlin.math.abs

/**
 * The last way into a lens: its logical camera, steered there by CONTROL_ZOOM_RATIO.
 *
 * Fused, and said so wherever it shows. A zoom ratio asks the logical camera for a
 * field of view, not for a sensor: the phone may switch the physical sensor under
 * the stream (in low light, close up, or whenever its own logic prefers), and an
 * exposure or focus lock may drift when it does. Used only when the lens will not
 * open alone, through its logical camera with pinned streams, or as another id.
 */
data class ZoomRoute(
    /** The logical camera to open. */
    val logicalId: String,
    /** CONTROL_ZOOM_RATIO that frames this lens, already inside the camera's range. */
    val ratio: Float,
    /** Whether the logical camera itself offers RAW; DNG is refused when it does not. */
    val hasRaw: Boolean,
)

/**
 * One way to reach a lens: the camera to open, the physical id every stream is
 * pinned to (for a lens only reachable through its logical camera), or the zoom
 * ratio that frames it (the fused last resort).
 */
internal data class LensRoute(
    val openId: String,
    val physical: String? = null,
    val zoom: Float? = null,
) {
    /** Whose characteristics describe the streams: the sensor they come from. */
    val charsId: String get() = physical ?: openId

    /** True for the zoom-ratio route, whose sensor is the phone's choice, not ours. */
    val fused: Boolean get() = zoom != null

    /** For logcat and the applied-settings record. */
    override fun toString(): String = when {
        zoom != null -> "camera $openId at zoom ${"%.2f".format(java.util.Locale.US, zoom)}x " +
            "(FUSED: the phone may switch sensors, locks may drift)"
        physical != null -> "camera $openId with streams pinned to $physical"
        else -> "camera $openId"
    }
}

/** What discovery needs to know of one camera id, free of Android types so it can be tested. */
internal data class CameraFacts(
    val id: String,
    val back: Boolean,
    /** Null when the id reports no focal length or sensor size: never a lens of its own. */
    val equivMm: Int?,
    /** Physical sensors behind it; empty for a camera that is not a logical one. */
    val physicalIds: List<String> = emptyList(),
    /** CONTROL_ZOOM_RATIO_RANGE, when the camera advertises one. */
    val zoomRange: ClosedFloatingPointRange<Float>? = null,
    /** Whether it declares the RAW capability. */
    val hasRaw: Boolean = false,
)

/** Which id a lens is shot through, and every other way in. */
internal data class LensChoice(
    val id: String,
    val equivMm: Int,
    val via: String?,
    val alternates: List<String>,
    val zoom: ZoomRoute?,
)

internal object LensRoutes {

    /**
     * A zoom ratio outside the camera's range is still taken when it is within this
     * factor of an end (clamped to that end); further out the logical camera cannot
     * frame the lens at all and there is no zoom route.
     */
    private const val ZOOM_SLACK = 1.1f

    /**
     * Keep one lens per focal length, preferring a real single sensor over a logical
     * wrapper, and record every other way to reach it.
     *
     * [facts] in the order the ids were probed; [listed] is getCameraIdList().
     */
    fun choose(listed: List<String>, facts: List<CameraFacts>): List<LensChoice> {
        val byId = facts.associateBy { it.id }
        val listedSet = listed.toSet()

        // Which logical camera each physical sensor can be streamed through. Only
        // advertised rear cameras qualify; the first one to claim a sensor wins.
        val viaFor = HashMap<String, String>()
        for (id in listed) {
            val f = byId[id] ?: continue
            if (f.back) for (p in f.physicalIds) viaFor.putIfAbsent(p, id)
        }

        // Several ids can be the same physical lens: a logical camera and the
        // physical sensor behind it report identical focal lengths.
        return facts
            .filter { it.back && it.equivMm != null }
            .groupBy { it.equivMm!! }
            .values
            .map { group ->
                val sorted = group.sortedWith(
                    compareBy({ it.physicalIds.isNotEmpty() }, { it.id.toIntOrNull() ?: 99 })
                )
                val best = sorted.first()
                val owner = viaFor[best.id]
                LensChoice(
                    id = best.id,
                    equivMm = best.equivMm!!,
                    via = if (best.id in listedSet) null else owner,
                    alternates = sorted.drop(1).map { it.id }.filter { it in listedSet },
                    zoom = owner?.let { byId[it] }?.let { zoomFor(best, it) },
                )
            }
            .sortedBy { it.equivMm }
    }

    /**
     * The zoom ratio on [logical] that frames [lens], or null when there is none.
     *
     * At ratio 1.0 a logical camera shows its own default field of view, which is
     * what its reported focal length describes; the lens is then that ratio of
     * equivalent focal lengths away. A best guess from two reported numbers, logged
     * with the route so a tester can compare it with what the phone shows.
     */
    fun zoomFor(lens: CameraFacts, logical: CameraFacts): ZoomRoute? {
        if (logical.id == lens.id) return null
        val range = logical.zoomRange ?: return null
        val lensMm = lens.equivMm ?: return null
        val logicalMm = logical.equivMm ?: return null
        if (lensMm <= 0 || logicalMm <= 0) return null
        if (range.start <= 0f || range.endInclusive < range.start) return null
        val ratio = lensMm.toFloat() / logicalMm
        if (ratio < range.start / ZOOM_SLACK || ratio > range.endInclusive * ZOOM_SLACK) return null
        return ZoomRoute(logical.id, ratio.coerceIn(range.start, range.endInclusive), logical.hasRaw)
    }

    /**
     * Every way to try, in order, each once. Opening the lens on its own comes
     * first: one sensor and nothing fused behind it is what keeps a lock locked.
     * Phones that refuse that for an unlisted physical id get it through its logical
     * camera with every stream pinned to the sensor; a logical camera that is the
     * same lens comes next, and the fused zoom route only when all of those fail.
     */
    fun routesFor(id: String, via: String?, alternates: List<String>, zoom: ZoomRoute?): List<LensRoute> {
        val out = LinkedHashSet<LensRoute>()
        out += LensRoute(id)
        via?.takeIf { it != id }?.let { out += LensRoute(it, physical = id) }
        for (a in alternates) out += LensRoute(a)
        zoom?.let { z ->
            // At 1.0 it is the logical camera exactly as already tried plainly.
            val samePlain = abs(z.ratio - 1f) < 0.05f && LensRoute(z.logicalId) in out
            if (!samePlain) out += LensRoute(z.logicalId, zoom = z.ratio)
        }
        return out.toList()
    }

    fun routesFor(lens: Lens): List<LensRoute> = routesFor(lens.id, lens.via, lens.alternates, lens.zoom)

    /**
     * Which route to try after [attempt] answered, or null to give the answer to the
     * caller. A route that worked is final; so is a timeout, which says another app
     * holds the camera (and whose own teardown is queued behind it, so a retry
     * started now would be torn down by it).
     */
    fun nextAttempt(routeCount: Int, attempt: Int, ok: Boolean, timedOut: Boolean): Int? =
        if (!ok && !timedOut && attempt + 1 < routeCount) attempt + 1 else null

    /**
     * Whether a DNG can be written on this route, or why not. Through the zoom route
     * the stream is the logical camera's, so it is the logical camera that has to
     * offer RAW; the lens's own capability says nothing about it.
     */
    fun rawRefusal(route: LensRoute, lensHasRaw: Boolean, zoomHasRaw: Boolean): String? = when {
        route.fused && !zoomHasRaw ->
            "DNG off: this lens is only reachable fused, through a logical camera that offers no RAW"
        !route.fused && !lensHasRaw -> "DNG off: this lens offers no RAW"
        else -> null
    }
}
