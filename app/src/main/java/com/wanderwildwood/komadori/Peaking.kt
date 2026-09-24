package com.wanderwildwood.komadori

import android.graphics.RenderEffect
import android.graphics.RuntimeShader
import android.os.Build
import android.view.View

/**
 * Focus peaking: paint the sharply focused edges.
 *
 * Standard equipment in Dragonframe and every cinema monitor, and missing from Stop
 * Motion Studio. On a phone screen a 12-megapixel frame is downscaled by a factor of
 * four or more, which is exactly enough to hide the difference between focused and
 * nearly focused — and with focus pinned and a puppet a few centimetres from a
 * 5cm-macro lens, nearly is not good enough.
 *
 * Detects local contrast rather than absolute edges: a genuinely sharp edge changes
 * fast over one pixel, a blurred one changes slowly over several. Sampling a pixel
 * against its immediate neighbours separates those cleanly and cheaply.
 */
object Peaking {

    val supported: Boolean get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU

    /** How much local contrast counts as "in focus". Lower catches more. */
    const val DEFAULT_THRESHOLD = 0.16f

    private const val SRC = """
        uniform shader content;
        uniform float threshold;
        uniform float3 tint;

        float luma(half4 c) { return 0.299 * c.r + 0.587 * c.g + 0.114 * c.b; }

        half4 main(float2 coord) {
            half4 src = content.eval(coord);
            float c = luma(src);

            // Gradient magnitude across one pixel in each direction. A soft edge
            // spreads its change over several pixels and barely registers here,
            // which is the whole distinction being drawn.
            float dx = abs(luma(content.eval(coord + float2( 1.0, 0.0))) - c)
                     + abs(luma(content.eval(coord + float2(-1.0, 0.0))) - c);
            float dy = abs(luma(content.eval(coord + float2(0.0,  1.0))) - c)
                     + abs(luma(content.eval(coord + float2(0.0, -1.0))) - c);
            float edge = sqrt(dx * dx + dy * dy);

            // Deliberately hard-edged rather than a gradient: peaking is a yes/no
            // answer about a plane of focus, and a soft glow is harder to read at a
            // glance than a crisp speckle.
            float hit = step(threshold, edge);
            return half4(mix(src.rgb, half3(tint), half(hit * 0.85)), src.a);
        }
    """

    /** Apply peaking to [view], or clear it. False when the device is too old for AGSL. */
    fun apply(
        view: View,
        enabled: Boolean,
        threshold: Float = DEFAULT_THRESHOLD,
        tint: Triple<Float, Float, Float> = Triple(1f, 0.2f, 0.6f),
    ): Boolean {
        if (!enabled) { view.setRenderEffect(null); return true }
        if (!supported) return false
        val shader = RuntimeShader(SRC)
        shader.setFloatUniform("threshold", threshold)
        shader.setFloatUniform("tint", tint.first, tint.second, tint.third)
        view.setRenderEffect(RenderEffect.createRuntimeShaderEffect(shader, "content"))
        return true
    }
}
