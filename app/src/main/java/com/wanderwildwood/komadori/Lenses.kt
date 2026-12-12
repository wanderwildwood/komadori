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
) {
    /** What the picker shows. Focal length, never an opaque camera id. */
    val label: String get() = "${equivMm}mm"

    val minFocusLabel: String get() = minFocusCm?.let { "${it}cm" } ?: "fixed"
}

object Lenses {

    /** 35mm film diagonal, for equivalent-focal-length arithmetic. */
    private const val FULL_FRAME_DIAGONAL_MM = 43.267

    private const val TAG = "komadori.lenses"

    /**
     * Find every rear lens this device will actually let us open.
     *
     * Deliberately does NOT trust `getCameraIdList()`. On the Leitzphone that list
     * returns only "0" and "1", yet ids 2, 3 and 4 — the main, ultrawide and tele —
     * return characteristics and open perfectly well. Any app that trusts the list
     * sees one rear lens and concludes the others are unreachable.
     */
    fun discoverRear(cm: CameraManager): List<Lens> {
        val candidates = LinkedHashSet<String>()

        val listed = runCatching { cm.cameraIdList.toList() }.getOrDefault(emptyList())
        candidates += listed

        // Physical sub-cameras of any logical camera, and which logical camera each
        // can be streamed through when it will not open on its own.
        val viaFor = HashMap<String, String>()
        for (id in listed) {
            val c = runCatching { cm.getCameraCharacteristics(id) }.getOrNull() ?: continue
            val physicals = runCatching { c.physicalCameraIds }.getOrDefault(emptySet())
            candidates += physicals
            if (c.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK) {
                for (p in physicals) viaFor.putIfAbsent(p, id)
            }
        }

        // And ids the platform simply does not advertise. Cheap to probe, and on
        // this hardware it is the difference between one lens and three.
        for (n in 0..9) candidates += n.toString()

        val found = candidates.mapNotNull { describe(cm, it) }

        // Several ids can be the same physical lens: a logical camera and the
        // physical sensor behind it report identical focal lengths. Keep one per
        // focal length, preferring a real single sensor over a logical wrapper.
        return found
            .groupBy { it.second.equivMm }
            .values
            .mapNotNull { group ->
                val sorted = group.sortedWith(
                    compareBy({ it.first.isLogical }, { it.first.id.toIntOrNull() ?: 99 })
                )
                val best = sorted.firstOrNull() ?: return@mapNotNull null
                best.second.copy(
                    via = if (best.first.id in listed) null else viaFor[best.first.id],
                    alternates = sorted.drop(1).map { it.first.id }.filter { it in listed },
                )
            }
            .sortedBy { it.equivMm }
            .also { lenses ->
                for (l in lenses) {
                    Log.i(TAG, "lens ${l.id} ${l.label} jpeg=${l.maxJpeg.width}x${l.maxJpeg.height}" +
                        " hires=" + (l.maxJpegHiRes?.let { "${it.width}x${it.height}" } ?: "none") +
                        " raw=${l.hasRaw} manual=${l.hasManualSensor} minFocus=${l.minFocusLabel}" +
                        " sensorOrientation=${l.sensorOrientation}" +
                        " via=${l.via ?: "-"} alternates=${l.alternates}" +
                        " caps=${l.capsDebug}")
                }
            }
    }

    private data class Meta(val id: String, val isLogical: Boolean)

    private fun describe(cm: CameraManager, id: String): Pair<Meta, Lens>? {
        val c = runCatching { cm.getCameraCharacteristics(id) }.getOrNull() ?: return null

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
        val physicals = runCatching { c.physicalCameraIds }.getOrDefault(emptySet())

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

        return Meta(id, physicals.isNotEmpty()) to Lens(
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
