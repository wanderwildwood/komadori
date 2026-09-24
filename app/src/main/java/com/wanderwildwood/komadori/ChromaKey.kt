package com.wanderwildwood.komadori

import android.graphics.Color
import android.graphics.RenderEffect
import android.graphics.RuntimeShader
import android.os.Build
import android.view.View

/**
 * A live green-screen matte over the preview.
 *
 * The algorithm follows OBS Studio's chroma_key_filter_v2 (GPL-2.0-or-later): work
 * in chroma space rather than RGB, box-filter the chroma before measuring distance,
 * and suppress spill separately from the key itself. See docs/ATTRIBUTION.md.
 *
 * Two of those matter more than they sound. Box-filtering means sensor noise in the
 * backdrop does not make the matte edge crawl frame to frame — which on a
 * stop-motion sequence is the difference between a clean hold and a shimmering one.
 * Spill suppression removes the green bounce on the puppet, which a plain key leaves
 * behind and which reads as a green rim once composited.
 */
object ChromaKey {

    /** The tolerances that actually held on this practice's own footage. */
    const val DEFAULT_SIMILARITY = 0.08f
    const val DEFAULT_SMOOTHNESS = 0.05f
    const val DEFAULT_SPILL = 0.10f

    /** Studio green, matching what the export command keys against. */
    const val DEFAULT_KEY = 0x00B140

    val supported: Boolean get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU

    private const val SRC = """
        uniform shader content;
        uniform float2 keyChroma;
        uniform float similarity;
        uniform float smoothness;
        uniform float spill;

        // BT.601, the space the key is defined in.
        float2 chromaOf(half4 c) {
            float cb = -0.168736 * c.r - 0.331264 * c.g + 0.5 * c.b;
            float cr =  0.5 * c.r - 0.418688 * c.g - 0.081312 * c.b;
            return float2(cb, cr);
        }

        half4 main(float2 coord) {
            half4 src = content.eval(coord);

            // Five-tap box filter on chroma only. Measuring a single pixel makes the
            // matte edge follow sensor noise; averaging first is what stops it
            // crawling between otherwise identical frames.
            float2 c = chromaOf(src);
            c += chromaOf(content.eval(coord + float2(-1.0,  0.0)));
            c += chromaOf(content.eval(coord + float2( 1.0,  0.0)));
            c += chromaOf(content.eval(coord + float2( 0.0, -1.0)));
            c += chromaOf(content.eval(coord + float2( 0.0,  1.0)));
            c /= 5.0;

            float dist = distance(c, keyChroma);
            float alpha = smoothstep(similarity, similarity + smoothness, dist);

            // Spill: where the pixel is being kept but still leans towards the key,
            // pull it back to luminance by the spill amount.
            half4 outp = src;
            float lean = 1.0 - smoothstep(similarity, similarity + smoothness * 4.0, dist);
            float luma = 0.299 * src.r + 0.587 * src.g + 0.114 * src.b;
            outp.rgb = mix(outp.rgb, half3(luma), half(lean * spill));

            outp.rgb *= half(alpha);   // premultiplied, so the matte shows as black
            outp.a = half(alpha);
            return outp;
        }
    """

    /**
     * Apply the key to [view], or clear it when [enabled] is false.
     *
     * Returns false when the device is too old for AGSL, so the caller can say so
     * rather than silently doing nothing.
     */
    fun apply(
        view: View,
        enabled: Boolean,
        keyColor: Int = DEFAULT_KEY,
        similarity: Float = DEFAULT_SIMILARITY,
        smoothness: Float = DEFAULT_SMOOTHNESS,
        spill: Float = DEFAULT_SPILL,
    ): Boolean {
        if (!enabled) { view.setRenderEffect(null); return true }
        if (!supported) return false

        val r = Color.red(keyColor) / 255f
        val g = Color.green(keyColor) / 255f
        val b = Color.blue(keyColor) / 255f
        val cb = -0.168736f * r - 0.331264f * g + 0.5f * b
        val cr = 0.5f * r - 0.418688f * g - 0.081312f * b

        val shader = RuntimeShader(SRC)
        shader.setFloatUniform("keyChroma", cb, cr)
        shader.setFloatUniform("similarity", similarity)
        shader.setFloatUniform("smoothness", smoothness)
        shader.setFloatUniform("spill", spill)
        view.setRenderEffect(RenderEffect.createRuntimeShaderEffect(shader, "content"))
        return true
    }
}
