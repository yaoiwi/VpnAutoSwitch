package com.vpnautoswitch.module.ui.effect

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.dp
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sin
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.blur.asBrush
import top.yukonga.miuix.kmp.blur.isRuntimeShaderSupported
import top.yukonga.miuix.kmp.shader.RuntimeShader as ShaderHandle
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 关于页的环境光背景：四团柔和色光在页面上半部缓慢游走，叠一层低频噪声做明暗呼吸，
 * 颜色在三组配色之间循环过渡，并混入当前主题主色。
 *
 * 着色器与配色均为本项目自绘，只依赖 Android 13 的 AGSL RuntimeShader；
 * 老设备或驱动编译失败时退回调用方提供的 [fallback]，不会留白或崩溃。
 */
@Composable
fun AmbientGlowBackground(
    modifier: Modifier = Modifier,
    animated: Boolean = true,
    alpha: () -> Float = { 1f },
    fallback: @Composable () -> Unit = {},
    content: @Composable BoxScope.() -> Unit,
) {
    val shaderReady = remember {
        isRuntimeShaderSupported() &&
            runCatching { top.yukonga.miuix.kmp.blur.RuntimeShader(GLOW_SHADER) }.isSuccess
    }
    if (!shaderReady) {
        Box(modifier = modifier) {
            fallback()
            content()
        }
        return
    }

    Box(modifier = modifier) {
        val dark = isSystemInDarkTheme()
        val wide = with(LocalDensity.current) {
            LocalWindowInfo.current.containerSize.width.toDp() >= 600.dp
        }
        val theme = AmbientGlowPalette.themeOf(wide = wide, dark = dark)
        val surface = MiuixTheme.colorScheme.surface
        val tint = MiuixTheme.colorScheme.primary
        val tintRgb = remember(tint) { floatArrayOf(tint.red, tint.green, tint.blue) }
        val painter = remember { AmbientGlowPainter() }

        // 色组在 0 → 1 → 2 → 3 ... 之间推进，每组之间用弹簧缓动过渡
        val stage = remember { Animatable(0f) }
        LaunchedEffect(animated, theme) {
            if (!animated) return@LaunchedEffect
            var next = floor(stage.value) + 1f
            while (isActive) {
                delay((AmbientGlowPalette.cycleSeconds(theme) * 500f).toLong())
                stage.animateTo(next, spring(dampingRatio = 0.9f, stiffness = 35f))
                next += 1f
            }
        }

        Spacer(
            modifier = Modifier
                .fillMaxSize()
                .glowDraw(
                    painter = painter,
                    theme = theme,
                    surface = surface,
                    tintRgb = tintRgb,
                    animated = animated,
                    stage = { stage.value },
                    alpha = alpha,
                ),
        )
        content()
    }
}

// ---------------------------------------------------------------- 着色器

private const val GLOW_SHADER = """
    uniform float2 uSize;
    uniform float uSeconds;
    uniform float2 uAreaOrigin;
    uniform float2 uAreaSize;
    uniform float4 uBlobs[4];
    uniform float4 uTints[4];
    uniform float uBreathScale;
    uniform float uDesatAmount;
    uniform float uLiftAmount;
    uniform float uOpacity;

    float cellHash(float2 p) {
        return fract(sin(dot(p, float2(41.7, 289.3))) * 43758.5453);
    }

    float valueNoise(float2 p) {
        float2 i = floor(p);
        float2 f = fract(p);
        float2 s = f * f * (3.0 - 2.0 * f);
        float a = cellHash(i);
        float b = cellHash(i + float2(1.0, 0.0));
        float c = cellHash(i + float2(0.0, 1.0));
        float d = cellHash(i + float2(1.0, 1.0));
        return mix(mix(a, b, s.x), mix(c, d, s.x), s.y);
    }

    float4 main(float2 fragCoord) {
        float2 uv = fragCoord / uSize;
        uv = (uv - uAreaOrigin) / uAreaSize;

        float3 weighted = float3(0.0);
        float mass = 0.0;
        for (int i = 0; i < 4; i++) {
            float4 blob = uBlobs[i];
            float t = clamp(1.0 - distance(uv, blob.xy) / blob.z, 0.0, 1.0);
            float w = t * t * (3.0 - 2.0 * t) * blob.w;
            weighted += uTints[i].rgb * w;
            mass += w;
        }
        float3 rgb = weighted / max(mass, 0.0001);
        float coverage = clamp(mass, 0.0, 1.0);

        // 两层错位漂移的低频噪声，让饱和度与亮度缓慢呼吸
        float drift = uSeconds * 0.07;
        float n = 0.6 * valueNoise(uv * uBreathScale + float2(drift, -drift * 0.8))
                + 0.4 * valueNoise(uv * uBreathScale * 1.9 + float2(-drift * 0.6, drift * 1.1));
        float gray = dot(rgb, float3(0.2126, 0.7152, 0.0722));
        rgb = mix(rgb, float3(gray), n * uDesatAmount);
        rgb = clamp(rgb + n * uLiftAmount, 0.0, 1.0);

        float alpha = coverage * uOpacity;
        float dither = (cellHash(fragCoord) - 0.5) * (1.0 / 255.0);
        rgb = clamp(rgb + dither, 0.0, 1.0);
        return float4(rgb * alpha, alpha);
    }
"""

// ---------------------------------------------------------------- 配色与运动（纯计算，便于单测）

internal enum class GlowTheme(val dark: Boolean, val wide: Boolean) {
    PHONE_LIGHT(false, false),
    PHONE_DARK(true, false),
    PAD_LIGHT(false, true),
    PAD_DARK(true, true),
}

internal object AmbientGlowPalette {

    /** 每组 3 套配色，每套 4 个 vec4(r, g, b, a)；光斑顺序为左上 / 右上 / 右下 / 左下 */
    private val LIGHT_SETS = arrayOf(
        floatArrayOf(
            0.98f, 0.76f, 0.85f, 0.72f,
            0.72f, 0.84f, 0.99f, 0.74f,
            0.85f, 0.78f, 0.99f, 0.68f,
            0.99f, 0.87f, 0.76f, 0.62f,
        ),
        floatArrayOf(
            0.76f, 0.86f, 0.99f, 0.74f,
            0.92f, 0.77f, 0.97f, 0.70f,
            0.99f, 0.80f, 0.84f, 0.66f,
            0.80f, 0.78f, 0.99f, 0.66f,
        ),
        floatArrayOf(
            0.99f, 0.81f, 0.78f, 0.68f,
            0.78f, 0.80f, 0.99f, 0.72f,
            0.74f, 0.88f, 0.98f, 0.68f,
            0.93f, 0.76f, 0.96f, 0.66f,
        ),
    )

    private val DARK_SETS = arrayOf(
        floatArrayOf(
            0.36f, 0.24f, 0.78f, 0.42f,
            0.13f, 0.45f, 0.86f, 0.44f,
            0.10f, 0.62f, 0.72f, 0.36f,
            0.66f, 0.26f, 0.68f, 0.34f,
        ),
        floatArrayOf(
            0.22f, 0.32f, 0.82f, 0.42f,
            0.12f, 0.58f, 0.86f, 0.40f,
            0.52f, 0.25f, 0.78f, 0.42f,
            0.18f, 0.40f, 0.76f, 0.36f,
        ),
        floatArrayOf(
            0.62f, 0.28f, 0.76f, 0.38f,
            0.16f, 0.50f, 0.88f, 0.44f,
            0.14f, 0.66f, 0.78f, 0.36f,
            0.36f, 0.30f, 0.82f, 0.40f,
        ),
    )

    fun themeOf(wide: Boolean, dark: Boolean): GlowTheme = when {
        wide && dark -> GlowTheme.PAD_DARK
        wide -> GlowTheme.PAD_LIGHT
        dark -> GlowTheme.PHONE_DARK
        else -> GlowTheme.PHONE_LIGHT
    }

    fun cycleSeconds(theme: GlowTheme): Float = if (theme.dark) 8f else 6f

    /** 按 stage 在 3 套配色之间循环插值，并混入主题主色；平板略微收敛亮度避免铺满 */
    fun colors(theme: GlowTheme, stage: Float, tintRgb: FloatArray): FloatArray {
        val sets = if (theme.dark) DARK_SETS else LIGHT_SETS
        val base = floor(stage).toInt()
        val fraction = stage - base
        val from = sets[base.mod(sets.size)]
        val to = sets[(base + 1).mod(sets.size)]
        val spread = if (theme.wide) 0.88f else 1f
        return FloatArray(16) { i ->
            val channel = i % 4
            val value = from[i] + (to[i] - from[i]) * fraction
            if (channel < 3) {
                (value * 0.88f + tintRgb[channel] * 0.12f).coerceIn(0f, 1f)
            } else {
                value * spread
            }
        }
    }
}

internal object AmbientGlowMotion {

    /** 四个光斑的基准位置、半径与权重，位置在光晕区域的归一化坐标内 */
    private val ANCHORS = floatArrayOf(
        0.10f, 0.14f, 0.62f, 0.88f,
        0.90f, 0.12f, 0.60f, 0.82f,
        0.80f, 0.88f, 0.66f, 0.76f,
        0.18f, 0.84f, 0.64f, 0.72f,
    )

    /** 每个光斑各自按不同相位与速度做闭环漂移，避免同步跳动 */
    fun blobs(seconds: Float, wide: Boolean): FloatArray {
        val out = FloatArray(16)
        for (i in 0 until 4) {
            val phase = i * 1.37f
            val bx = ANCHORS[i * 4]
            val by = ANCHORS[i * 4 + 1]
            out[i * 4] = bx + sin(seconds * (0.17f + i * 0.031f) + phase) * 0.10f
            out[i * 4 + 1] = by + cos(seconds * (0.13f + i * 0.041f) + phase * 0.7f) * 0.09f
            out[i * 4 + 2] = ANCHORS[i * 4 + 2] * (if (wide) 1.08f else 1f)
            out[i * 4 + 3] = ANCHORS[i * 4 + 3]
        }
        return out
    }
}

// ---------------------------------------------------------------- 绘制

internal class AmbientGlowPainter {

    private val shader: ShaderHandle by lazy {
        top.yukonga.miuix.kmp.blur.RuntimeShader(GLOW_SHADER).also {
            it.setFloatUniform("uAreaOrigin", 0f, 0f)
            it.setFloatUniform("uAreaSize", 1f, 0.5f)
            it.setFloatUniform("uBreathScale", 1.8f)
        }
    }

    val brush get() = shader.asBrush()

    private val resolution = FloatArray(2)

    fun update(
        width: Float,
        height: Float,
        seconds: Float,
        theme: GlowTheme,
        stage: Float,
        tintRgb: FloatArray,
        opacity: Float,
    ) {
        if (resolution[0] != width || resolution[1] != height) {
            resolution[0] = width
            resolution[1] = height
            shader.setFloatUniform("uSize", resolution)
        }
        shader.setFloatUniform("uSeconds", seconds)
        shader.setFloatUniform("uOpacity", opacity)
        shader.setFloatUniform("uDesatAmount", if (theme.dark) 0.18f else 0.24f)
        shader.setFloatUniform("uLiftAmount", if (theme.dark) 0.01f else 0.06f)
        shader.setFloatUniform("uBlobs", AmbientGlowMotion.blobs(seconds, theme.wide))
        shader.setFloatUniform("uTints", AmbientGlowPalette.colors(theme, stage, tintRgb))
    }
}

private fun Modifier.glowDraw(
    painter: AmbientGlowPainter,
    theme: GlowTheme,
    surface: Color,
    tintRgb: FloatArray,
    animated: Boolean,
    stage: () -> Float,
    alpha: () -> Float,
): Modifier = this then AmbientGlowElement(
    painter = painter,
    theme = theme,
    surface = surface,
    tintRgb = tintRgb,
    animated = animated,
    stage = stage,
    alpha = alpha,
)

private data class AmbientGlowElement(
    val painter: AmbientGlowPainter,
    val theme: GlowTheme,
    val surface: Color,
    val tintRgb: FloatArray,
    val animated: Boolean,
    val stage: () -> Float,
    val alpha: () -> Float,
) : ModifierNodeElement<AmbientGlowNode>() {
    override fun create(): AmbientGlowNode = AmbientGlowNode(
        painter = painter,
        theme = theme,
        surface = surface,
        tintRgb = tintRgb,
        animated = animated,
        stage = stage,
        alpha = alpha,
    )

    override fun update(node: AmbientGlowNode) {
        node.update(
            painter = painter,
            theme = theme,
            surface = surface,
            tintRgb = tintRgb,
            animated = animated,
            stage = stage,
            alpha = alpha,
        )
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "AmbientGlow"
        properties.set("animated", animated)
        properties.set("surface", surface)
    }
}

private class AmbientGlowNode(
    private var painter: AmbientGlowPainter,
    private var theme: GlowTheme,
    private var surface: Color,
    private var tintRgb: FloatArray,
    private var animated: Boolean,
    private var stage: () -> Float,
    private var alpha: () -> Float,
) : Modifier.Node(),
    DrawModifierNode {
    private var ticker: Job? = null
    private var seconds = 0f

    override fun onAttach() {
        syncTicker()
    }

    override fun onDetach() {
        ticker?.cancel()
        ticker = null
    }

    fun update(
        painter: AmbientGlowPainter,
        theme: GlowTheme,
        surface: Color,
        tintRgb: FloatArray,
        animated: Boolean,
        stage: () -> Float,
        alpha: () -> Float,
    ) {
        this.painter = painter
        this.theme = theme
        this.surface = surface
        this.tintRgb = tintRgb
        this.animated = animated
        this.stage = stage
        this.alpha = alpha
        syncTicker()
        invalidateDraw()
    }

    /** 帧循环绑在绘制节点上：页面不可见就停，滚回来自动恢复 */
    private fun syncTicker() {
        if (!animated || alpha() <= 0f) {
            ticker?.cancel()
            ticker = null
            return
        }
        if (ticker != null) return
        ticker = coroutineScope.launch {
            val minDeltaNanos = 1_000_000_000L / 60L
            val origin = withFrameNanos { it }
            var lastEmit = origin
            while (isActive) {
                val now = withFrameNanos { it }
                if (now - lastEmit < minDeltaNanos) continue
                seconds += (now - lastEmit) / 1_000_000_000f
                lastEmit = now
                invalidateDraw()
            }
        }
    }

    override fun ContentDrawScope.draw() {
        drawRect(surface)
        val opacity = alpha()
        if (opacity > 0f) {
            painter.update(size.width, size.height, seconds, theme, stage(), tintRgb, opacity)
            drawRect(painter.brush)
        }
        drawContent()
    }
}
