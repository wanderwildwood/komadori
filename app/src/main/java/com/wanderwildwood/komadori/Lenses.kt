package com.wanderwildwood.komadori

import android.graphics.ImageFormat
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.util.Log
import android.util.Size
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * One physical lens the app can open and shoot with.
 *
 * [id] is a Camera2 camera id that can be opened directly as its own device, so a
 * session on it is one sensor with no logical-camera fusion behind it. That is what
 * keeps a locked exposure actually locked: when a logical camera hands off between
 * physical sensors, AOSP is explicit that exposure, sensitivity and lens properties
 * may change even while AE/AF is locked.
 */
data class Lens(
    val id: String,
    val focalMm: Float,
    val equivMm: Int,
    val minFocusCm: Int?,
    val hasManualSensor: Boolean,
    val hasRaw: Boolean,
    /** Largest JPEG the ordinary stream map offers. */
    val maxJpeg: Size,
    /**
     * Largest JPEG offered only under SENSOR_PIXEL_MODE_MAXIMUM_RESOLUTION, or null
     * when this sensor has no such mode. On a quad-bayer sensor the ordinary map
     * reports the *binned* size, so shooting without checking this silently throws
     * away three quarters of the pixels.
     *
     * Measured null on all three rear lenses of the Leitzphone (2026-08-31), which
     * declare no ULTRA_HIGH_RESOLUTION_SENSOR capability -- 4096x3072 really is the
     * ceiling here. Kept because it costs one query and the answer is device
     * specific.
     */
    val maxJpegHiRes: Size?,
    /** Raw REQUEST_AVAILABLE_CAPABILITIES, for the startup report only. */
    val capsDebug: String = "",
    /** Degrees the sensor readout is rotated from the device's natural orientation. */
    val sensorOrientation: Int = 0,
    /**
     * The logical camera this lens belongs to, when [id] is one of its physical
     * sensors and not on the advertised list. Many phones (Pixels among them) refuse
     * openCamera for such an id, and give the lens only as a stream of its logical
     * camera, by OutputConfiguration.setPhysicalCameraId. Null when [id] is listed.
     */
    val via: String? = null,
    /**
     * Other advertised ids that are this same lens (a logical camera reporting the
     * same focal length), tried last when neither [id] nor [via] will open.
     */
    val alternates: List<String> = emptyList(),
    /**
     * The fused last resort: this lens's logical camera framed to it by
     * CONTROL_ZOOM_RATIO, tried only when every route above fails. See [ZoomRoute].
     */
    val zoom: ZoomRoute? = null,
) {
    /** What the picker shows. Focal length, never an opaque camera id. */
    val label: String get() = "${equivMm}mm"

    val minFocusLabel: String get() = minFocusCm?.let { "${it}cm" } ?: "fixed"
}

object Lenses {

    /** 35mm film diagonal, for equivalent-focal-length arithmetic. */
    private const val FULL_FRAME_DIAGONAL_MM = 43.267

    const val TAG = "komadori.lenses"

    /**
     * Find every rear lens this device will actually let us open.
     *
     * Deliberately does NOT trust `getCameraIdList()`. On the Leitzphone that list
     * returns only "0" and "1", yet ids 2, 3 and 4 — the main, ultrawide and tele —
     * return characteristics and open perfectly well. Any app that trusts the list
     * sees one rear lens and concludes the others are unreachable.
     */
    fun discoverRear(cm: CameraManager): List<Lens> {
        // Each id's characteristics read once; null when it will not report any.
        val charsOf = HashMap<String, CameraCharacteristics?>()
        fun chars(id: String): CameraCharacteristics? =
            if (charsOf.containsKey(id)) charsOf[id]
            else runCatching { cm.getCameraCharacteristics(id) }.getOrNull().also { charsOf[id] = it }
        fun physicalsOf(c: CameraCharacteristics?): List<String> =
            c?.let { runCatching { it.physicalCameraIds.toList() }.getOrNull() } ?: emptyList()

        val candidates = LinkedHashSet<String>()

        val listed = runCatching { cm.cameraIdList.toList() }.getOrDefault(emptyList())
        candidates += listed

        // Physical sub-cameras of any logical camera.
        for (id in listed) candidates += physicalsOf(chars(id))

        // And ids the platform simply does not advertise. Cheap to probe, and on
        // this hardware it is the difference between one lens and three.
        for (n in 0..9) candidates += n.toString()

        val described = HashMap<String, Lens>()
        val facts = candidates.mapNotNull { id ->
            val c = chars(id) ?: return@mapNotNull null
            val lens = describe(c, id)?.also { described[id] = it }
            CameraFacts(
                id = id,
                back = c.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK,
                equivMm = lens?.equivMm,
                physicalIds = physicalsOf(c),
                zoomRange = runCatching { c.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE) }
                    .getOrNull()?.let { it.lower..it.upper },
                hasRaw = (c.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES) ?: IntArray(0))
                    .contains(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_RAW),
            )
        }

        // Which id each lens is shot through, and every other way in: LensRoutes.
        return LensRoutes.choose(listed, facts)
            .mapNotNull { ch ->
                described[ch.id]?.copy(via = ch.via, alternates = ch.alternates, zoom = ch.zoom)
            }
            .also { lenses ->
                for (l in lenses) {
                    Log.i(TAG, "lens ${l.id} ${l.label} jpeg=${l.maxJpeg.width}x${l.maxJpeg.height}" +
                        " hires=" + (l.maxJpegHiRes?.let { "${it.width}x${it.height}" } ?: "none") +
                        " raw=${l.hasRaw} manual=${l.hasManualSensor} minFocus=${l.minFocusLabel}" +
                        " sensorOrientation=${l.sensorOrientation}" +
                        " via=${l.via ?: "-"} alternates=${l.alternates}" +
                        " zoom=" + (l.zoom?.let { "${it.logicalId}@${"%.2f".format(java.util.Locale.US, it.ratio)}x raw=${it.hasRaw}" } ?: "-") +
                        " caps=${l.capsDebug}")
                }
            }
    }

    private fun describe(c: CameraCharacteristics, id: String): Lens? {
        if (c.get(CameraCharacteristics.LENS_FACING) != CameraCharacteristics.LENS_FACING_BACK) return null

        val focal = c.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.firstOrNull() ?: return null
        val sensor = c.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE) ?: return null
        val diagonal = sqrt(
            sensor.width.toDouble() * sensor.width + sensor.height.toDouble() * sensor.height
        )
        if (diagonal <= 0.0) return null
        val equiv = (focal * (FULL_FRAME_DIAGONAL_MM / diagonal)).roundToInt()

        // Reported in dioptres; 0 means the lens is fixed focus.
        val diopters = c.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE)
        val minFocusCm = if (diopters != null && diopters > 0f) (100f / diopters).roundToInt() else null

        val caps = c.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES) ?: IntArray(0)

        val maxJpeg = c.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            ?.getOutputSizes(ImageFormat.JPEG)
            ?.maxByOrNull { it.width.toLong() * it.height }
            ?: Size(4096, 3072)

        // Only meaningful on a sensor that declares ULTRA_HIGH_RESOLUTION_SENSOR; the
        // maximum-resolution map is null everywhere else.
        val hiRes = runCatching {
            c.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP_MAXIMUM_RESOLUTION)
                ?.getOutputSizes(ImageFormat.JPEG)
                ?.maxByOrNull { it.width.toLong() * it.height }
        }.getOrNull()

        return Lens(
            id = id,
            focalMm = focal,
            equivMm = equiv,
            minFocusCm = minFocusCm,
            hasManualSensor = caps.contains(
                CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR
            ),
            hasRaw = caps.contains(
                CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_RAW
            ),
            maxJpeg = maxJpeg,
            capsDebug = caps.joinToString(","),
            sensorOrientation = c.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 0,
            // Ignore a "hi-res" size that is not actually bigger.
            maxJpegHiRes = hiRes?.takeIf {
                it.width.toLong() * it.height > maxJpeg.width.toLong() * maxJpeg.height
            },
        )
    }
}
