// SPDX-License-Identifier: GPL-3.0-or-later
package chromahub.rhythm.desktop.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import chromahub.rhythm.desktop.audio.AudioBands
import kotlinx.coroutines.isActive
import org.jetbrains.skia.ImageFilter
import org.jetbrains.skia.RuntimeEffect
import org.jetbrains.skia.RuntimeShaderBuilder
import kotlin.math.pow

// The phone's chromatic aberration shader (visualizer/ChromaticAberration.kt), as SkSL: each colour channel is pushed
// by a different part of the spectrum. Red outward by bass and kicks, blue inward by treble, green sideways by mids.
private const val CHROMATIC_SKSL = """
uniform shader content;
uniform float2 size;
uniform float3 amp;
uniform float time;

half4 main(float2 p) {
    float2 c = size * 0.5;
    float2 d = (p - c) / max(size.x, size.y);
    float2 dir = normalize(d + float2(0.0001, 0.0));
    float2 perp = float2(-dir.y, dir.x);
    float2 sway = float2(cos(time * 1.7), sin(time * 1.3)) * 0.35;
    float edge = 0.4 + length(d) * 1.6;
    half4 r = content.eval(p + (dir * edge + sway) * amp.x);
    half4 g = content.eval(p + perp * edge * amp.y);
    half4 b = content.eval(p - (dir * edge - sway) * amp.z);
    return half4(r.r, g.g, b.b, max(g.a, max(r.a, b.a)));
}
"""

internal const val CHROMATIC_SKSL_FOR_TEST = CHROMATIC_SKSL
private val effect by lazy { RuntimeEffect.makeForShader(CHROMATIC_SKSL) }

/**
 * Audio-reactive chromatic aberration over the whole window, as on the phone ([intensity] 0..1.5 like the phone's
 * slider; 1 = up to about 16 dp on a heavy kick). Costs nothing while it is off, paused or quiet.
 * [heardBehind] gives the frames written but not heard yet, so the split lands with the sound.
 */
@Composable
fun Modifier.audioChromatic(enabled: Boolean, intensity: Float, heardBehind: () -> Int): Modifier {
    if (!enabled) return this
    val bands = remember { AudioBands() }
    val frame = remember { mutableLongStateOf(0L) }
    LaunchedEffect(Unit) {
        while (isActive) withFrameNanos { now -> bands.update(heardBehind()); frame.longValue = now }
    }
    val density = LocalDensity.current.density
    val builder = remember { RuntimeShaderBuilder(effect) }
    return this.graphicsLayer {
        val now = frame.longValue
        val k = intensity * density
        val ampR = (bands.low.pow(1.6f) * 9f + bands.beat * 7f) * k
        val ampG = (bands.mid.pow(1.4f) * 4f) * k
        val ampB = (bands.high.pow(1.3f) * 8f + bands.beat * 3f) * k
        if (ampR + ampG + ampB < 0.5f) { renderEffect = null; return@graphicsLayer }
        builder.uniform("size", size.width, size.height)
        builder.uniform("amp", ampR, ampG, ampB)
        builder.uniform("time", ((now / 1_000_000L) % 1_000_000L) / 1000f)
        renderEffect = ImageFilter.makeRuntimeShader(builder, "content", null).asComposeRenderEffect()
    }
}
