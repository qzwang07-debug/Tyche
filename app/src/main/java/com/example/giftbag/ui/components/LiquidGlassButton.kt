package com.example.giftbag.ui.components

import android.graphics.RuntimeShader
import android.os.Build
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.GraphicsContext
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.CompositingStrategy
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalGraphicsContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.theme.MiuixTheme
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Port of Leibox's tinted liquid-glass GLSL droplet shader to Android AGSL (API 33+).
 * Produces the convex curved bevel thinning (`edgeClear`), velvety top shading,
 * 3-band sculpted inner contour ring, studio Fresnel specular rim, diagonal edge catchlight,
 * and warm bottom caustic — matching the circular right-half droplet button aesthetic.
 */
object LiquidGlassSphereShader {
    val SOURCE: String = """
        uniform float2 uSize;
        uniform float uRadiusPx;
        uniform float3 uColor;
        uniform float3 uSurface;
        uniform float uPress;

        float dim1(float k) {
            return pow(clamp(k, 0.0, 1.0), 0.45454545);
        }

        float3 dim3(float3 k) {
            return pow(clamp(k, 0.0, 1.0), float3(0.45454545));
        }

        float circleDist(float2 p) {
            return length(p) - 60.0;
        }

        float bevelHeight(float2 p, float bevel) {
            float t = pow(clamp(-circleDist(p) / bevel, 0.0, 1.0), 0.71428571);
            return sqrt(max(0.0, 1.0 - (1.0 - t) * (1.0 - t)));
        }

        half4 main(float2 fragCoord) {
            float2 centerPx = uSize * 0.5;
            float unit = max(uRadiusPx / 60.0, 0.001);
            float2 local = (fragCoord - centerPx) / unit;
            float dist = circleDist(local);

            float aa = 1.0 / unit;
            float mask = 1.0 - smoothstep(-aa * 0.75, aa * 0.75, dist);
            if (mask <= 0.001) {
                return half4(0.0);
            }

            float bevel = mix(50.4, 60.0, uPress);
            float e = 1.25;
            float h = bevelHeight(local, bevel);
            float2 grad = float2(
                bevelHeight(local + float2(e, 0.0), bevel) - h,
                bevelHeight(local + float2(0.0, e), bevel) - h
            ) / e;
            float3 normal = normalize(float3(-grad * 42.0, 1.0));
            float depth = clamp(1.0 - h, 0.0, 1.0);
            float edge = 1.0 - smoothstep(0.0, bevel * 0.35, -dist);
            float2 dir = normalize(local + float2(1e-5, 0.0));

            // 1. Tinted liquid core thinning luminously toward the curved bevel rim
            float3 rimTint = mix(uSurface, float3(1.0), 0.34);
            float3 glass = mix(rimTint, uColor, 1.0 - edge * 0.26);

            // 2. Top reflection shading (preserves rich hue saturation on upper dome)
            float nx = local.x / 60.0;
            float ny = local.y / 60.0;
            float top = (1.0 - smoothstep(-0.05, 0.75, ny)) * (1.0 - nx * 0.12) * 0.18 + 0.02;
            glass *= dim3(1.0 - float3(1.0, 1.0, 0.72) * top);

            // 3. Sculpted 3-band inner shading (innerBand + left depth + convex inner ring)
            float up = clamp(-dir.y, 0.0, 1.0);
            float right = clamp(dir.x, 0.0, 1.0);
            float left = clamp(-dir.x, 0.0, 1.0);
            float down = clamp(dir.y, 0.0, 1.0);
            float inner = 0.105;
            float innerBand = smoothstep(bevel * -0.19, bevel * -0.024, dist);
            glass *= dim1(1.0 - innerBand * (up + left * 0.6 + right * 0.3 + down * 0.15) * inner * 2.2);
            float deepBand = smoothstep(bevel * -0.73, bevel * -0.13, dist);
            glass *= dim1(1.0 - deepBand * left * inner * 2.0);
            float hx = (dist + bevel * 0.45) / (bevel * 0.26);
            float ring = exp(-hx * hx);
            glass *= dim1(1.0 - ring * (right * 0.9 + up * 0.5 + left * 0.4 + down * 0.3) * inner * 1.5);

            // 4. Studio rim light + Fresnel + crisp curved bevel specular arc
            float fresnel = pow(clamp(1.0 - normal.z, 0.0, 1.0), 6.0);
            float rimW = max(1.1 / unit, 1.0);
            float rimLine = 1.0 - smoothstep(0.0, rimW * 1.65, abs(dist + rimW * 1.8));
            float fall = exp(-(local.y / 30.0) * (local.y / 30.0));
            float studio = right * right * fall * 0.92 + down * down * 0.22 + left * left * 0.55 + up * up * 0.32;
            float3 rimCol = mix(float3(1.0), float3(0.88, 0.95, 1.0), left * 0.35);
            glass += rimCol * (rimLine * studio * 0.54 + fresnel * right * 0.04);

            // Crisp diagonal bevel glint (upper-left highlight & lower-right bounce)
            float diag = abs(dir.x + dir.y);
            float rimArc = 1.0 - smoothstep(0.0, 3.8, abs(dist + 2.4));
            glass += float3(1.0) * (rimArc * pow(clamp(diag, 0.0, 1.0), 1.35) * 0.26);

            // 5. Warm bottom internal caustic glow
            glass += float3(1.0, 0.93, 0.87) * smoothstep(0.72, 0.98, depth) * down * 0.09;

            // 6. Subtle internal luminescence on press
            if (uPress > 0.001) {
                float glassL = max(dot(glass, float3(0.2126, 0.7152, 0.0722)), 1e-4);
                float glow = uPress * 0.36 * exp(-dot(local / 58.0, local / 58.0));
                glass *= pow(glassL, 1.0 / (1.0 + glow)) / glassL;
                glass = mix(glass, float3(1.0), uPress * 0.09);
            }

            float3 finalRgb = clamp(glass, 0.0, 1.0);
            return half4(finalRgb * mask, mask);
        }
    """.trimIndent()

    // Exact cobalt-blue droplet tint from Leibox GlassActionButton (#0A6CFF)
    val CobaltBlue = Color(0xFF0A6CFF)
    // Vibrant amber-gold droplet tint for expired-link refresh sphere
    val RefreshAmber = Color(0xFFF0960A)
    // Refined titanium-slate tint for Edit sphere
    val EditSlateLight = Color(0xFF56677F)
    val EditSlateDark = Color(0xFF516178)
    // Neutral cool-gray tint for inactive Loop Patrol sphere (bright CobaltBlue when active)
    val LoopInactiveLight = Color(0xFF7B8798)
    val LoopInactiveDark = Color(0xFF475569)
    // Rich liquid crimson for Delete sphere
    val DeleteCrimson = Color(0xFFE53946)
}

private data class SphereCacheKey(
    val sizePx: Int,
    val padPx: Int,
    val tintArgb: Int,
    val surfaceArgb: Int,
    val isDark: Boolean,
)

/**
 * Shared GPU texture cache for resting LiquidGlassSphereButtons.
 *
 * Across a 60-room list there are only ~4 distinct sphere variants (CobaltBlue, RefreshAmber,
 * EditSlate, DeleteCrimson). Recording each variant ONCE into an offscreen GPU GraphicsLayer
 * (including its soft color glow + contact shadow + exact AGSL droplet shader) replaces
 * dozens of per-frame RuntimeShader & dropShadow FBO passes with a single textured quad blit.
 */
@Stable
class SphereLayerCache(
    private val graphicsContext: GraphicsContext,
) {
    private val layers = LinkedHashMap<SphereCacheKey, GraphicsLayer>(8)
    private val sharedShader: RuntimeShader? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        RuntimeShader(LiquidGlassSphereShader.SOURCE)
    } else {
        null
    }

    fun getOrCreate(
        sizePx: Int,
        padPx: Int,
        tintColor: Color,
        surfaceColor: Color,
        isDark: Boolean,
        density: Density,
        layoutDirection: LayoutDirection,
    ): GraphicsLayer {
        val key = SphereCacheKey(
            sizePx = sizePx,
            padPx = padPx,
            tintArgb = tintColor.toArgb(),
            surfaceArgb = surfaceColor.toArgb(),
            isDark = isDark,
        )
        layers[key]?.let { return it }

        val layer = graphicsContext.createGraphicsLayer().apply {
            compositingStrategy = CompositingStrategy.Offscreen
        }
        val totalPx = sizePx + padPx * 2
        layer.record(
            density = density,
            layoutDirection = layoutDirection,
            size = IntSize(totalPx, totalPx),
        ) {
            drawBakedSphereWithSoftShadow(
                sizePx = sizePx.toFloat(),
                padPx = padPx.toFloat(),
                tintColor = tintColor,
                surfaceColor = surfaceColor,
                isDark = isDark,
                shader = sharedShader,
            )
        }
        layers[key] = layer
        return layer
    }

    fun clear() {
        for (layer in layers.values) {
            graphicsContext.releaseGraphicsLayer(layer)
        }
        layers.clear()
    }
}

val LocalSphereLayerCache = staticCompositionLocalOf<SphereLayerCache?> { null }

@Composable
fun rememberSphereLayerCache(): SphereLayerCache {
    val graphicsContext = LocalGraphicsContext.current
    val cache = remember(graphicsContext) { SphereLayerCache(graphicsContext) }
    DisposableEffect(cache) {
        onDispose { cache.clear() }
    }
    return cache
}

private fun DrawScope.drawSoftSphereShadows(
    centerX: Float,
    centerY: Float,
    radius: Float,
    tintColor: Color,
    isDark: Boolean,
) {
    // 1. Ambient colored caustic glow (replaces expensive blur FBO dropShadow #1)
    val glowRadius = radius * 1.48f
    val glowCenter = Offset(centerX, centerY + 3.8.dp.toPx())
    val glowAlpha = if (isDark) 0.34f else 0.26f
    drawCircle(
        brush = Brush.radialGradient(
            0.0f to tintColor.copy(alpha = glowAlpha),
            0.52f to tintColor.copy(alpha = glowAlpha * 0.62f),
            0.78f to tintColor.copy(alpha = glowAlpha * 0.18f),
            1.0f to Color.Transparent,
            center = glowCenter,
            radius = glowRadius,
        ),
        radius = glowRadius,
        center = glowCenter,
    )

    // 2. Crisp contact grounding shadow (replaces blur FBO dropShadow #2)
    val contactRadius = radius * 1.18f
    val contactCenter = Offset(centerX, centerY + 1.8.dp.toPx())
    val contactAlpha = if (isDark) 0.36f else 0.12f
    val shadowBase = Color(0xFF0F172A)
    drawCircle(
        brush = Brush.radialGradient(
            0.0f to shadowBase.copy(alpha = contactAlpha),
            0.66f to shadowBase.copy(alpha = contactAlpha * 0.45f),
            1.0f to Color.Transparent,
            center = contactCenter,
            radius = contactRadius,
        ),
        radius = contactRadius,
        center = contactCenter,
    )
}

private fun DrawScope.drawBakedSphereWithSoftShadow(
    sizePx: Float,
    padPx: Float,
    tintColor: Color,
    surfaceColor: Color,
    isDark: Boolean,
    shader: RuntimeShader?,
) {
    val radius = sizePx * 0.5f
    if (radius <= 0f) return

    drawSoftSphereShadows(
        centerX = padPx + radius,
        centerY = padPx + radius,
        radius = radius,
        tintColor = tintColor,
        isDark = isDark,
    )

    translate(left = padPx, top = padPx) {
        drawLiquidSphereBody(
            widthPx = sizePx,
            heightPx = sizePx,
            radius = radius,
            tintColor = tintColor,
            surfaceColor = surfaceColor,
            pressFraction = 0f,
            shader = shader,
        )
    }
}

private fun DrawScope.drawLiquidSphereBody(
    widthPx: Float,
    heightPx: Float,
    radius: Float,
    tintColor: Color,
    surfaceColor: Color,
    pressFraction: Float,
    shader: RuntimeShader?,
) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && shader != null) {
        shader.setFloatUniform("uSize", widthPx, heightPx)
        shader.setFloatUniform("uRadiusPx", radius)
        shader.setFloatUniform("uColor", tintColor.red, tintColor.green, tintColor.blue)
        shader.setFloatUniform("uSurface", surfaceColor.red, surfaceColor.green, surfaceColor.blue)
        shader.setFloatUniform("uPress", pressFraction)
        drawRect(
            brush = ShaderBrush(shader),
            size = androidx.compose.ui.geometry.Size(widthPx, heightPx),
        )
    } else {
        val c = Offset(widthPx * 0.5f, heightPx * 0.5f)
        val coreBrush = Brush.radialGradient(
            0.0f to tintColor,
            0.72f to tintColor,
            0.88f to Color(
                red = (tintColor.red * 0.85f).coerceIn(0f, 1f),
                green = (tintColor.green * 0.88f).coerceIn(0f, 1f),
                blue = (tintColor.blue * 0.94f).coerceIn(0f, 1f),
                alpha = 1f,
            ),
            1.0f to Color(
                red = (tintColor.red + (1f - tintColor.red) * 0.34f).coerceIn(0f, 1f),
                green = (tintColor.green + (1f - tintColor.green) * 0.34f).coerceIn(0f, 1f),
                blue = (tintColor.blue + (1f - tintColor.blue) * 0.34f).coerceIn(0f, 1f),
                alpha = 1f,
            ),
            center = c,
            radius = radius,
        )
        drawCircle(brush = coreBrush, radius = radius, center = c)
        drawCircle(
            brush = Brush.linearGradient(
                0.0f to Color(0xCCFFFFFF),
                0.45f to Color(0x20FFFFFF),
                1.0f to Color(0x88FFFFFF),
                start = Offset.Zero,
                end = Offset(widthPx, heightPx),
            ),
            radius = radius - 1.dp.toPx(),
            center = c,
            style = Stroke(width = 1.4.dp.toPx()),
        )
    }
}

@Composable
fun LiquidGlassSphereButton(
    icon: ImageVector,
    contentDescription: String,
    tintColor: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = 40.dp,
    iconSize: Dp = 18.dp,
    iconTint: Color = Color.White,
    surfaceColor: Color = MiuixTheme.colorScheme.surfaceContainer,
) {
    val powerSaving = LocalPowerSavingMode.current
    if (powerSaving) {
        // Ultra-low-power flat mode: zero shaders, zero shadows, zero coroutines/animations
        Box(
            modifier = modifier
                .size(size)
                .clickable(
                    interactionSource = null,
                    indication = null,
                    role = Role.Button,
                    onClick = onClick,
                ),
            contentAlignment = Alignment.Center,
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val radius = min(this.size.width, this.size.height) * 0.5f
                if (radius <= 0f) return@Canvas
                val c = Offset(this.size.width * 0.5f, this.size.height * 0.5f)
                drawCircle(color = tintColor, radius = radius, center = c)
                drawCircle(
                    color = Color(0x38FFFFFF),
                    radius = radius - 0.75.dp.toPx(),
                    center = c,
                    style = Stroke(width = 1.dp.toPx()),
                )
            }
            Icon(
                imageVector = icon,
                contentDescription = contentDescription,
                tint = iconTint,
                modifier = Modifier.size(iconSize),
            )
        }
        return
    }

    val isDark = LocalStatusPalette.current.isDark
    val density = LocalDensity.current
    val cache = LocalSphereLayerCache.current
    val padPx = remember(density) { with(density) { 12.dp.toPx() }.roundToInt().coerceAtLeast(16) }

    // Fast path for list scrolling: zero MutableInteractionSource / collectIsPressedAsState coroutine
    // allocation per recycled row! Blits the pre-baked AGSL GPU texture in a single drawLayer call.
    Box(
        modifier = modifier
            .size(size)
            .clickable(
                interactionSource = null,
                indication = null,
                role = Role.Button,
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val w = this.size.width
            val h = this.size.height
            val radius = min(w, h) * 0.5f
            if (radius <= 0f) return@Canvas

            if (cache != null) {
                // Pass LocalDensity (NEVER DrawScope `this`) to avoid CanvasDrawScope.getDensity recursion!
                val cachedLayer = cache.getOrCreate(
                    sizePx = min(w, h).roundToInt().coerceAtLeast(1),
                    padPx = padPx,
                    tintColor = tintColor,
                    surfaceColor = surfaceColor,
                    isDark = isDark,
                    density = density,
                    layoutDirection = layoutDirection,
                )
                translate(left = -padPx.toFloat(), top = -padPx.toFloat()) {
                    drawLayer(cachedLayer)
                }
            } else {
                drawSoftSphereShadows(
                    centerX = w * 0.5f,
                    centerY = h * 0.5f,
                    radius = radius,
                    tintColor = tintColor,
                    isDark = isDark,
                )
                drawLiquidSphereBody(
                    widthPx = w,
                    heightPx = h,
                    radius = radius,
                    tintColor = tintColor,
                    surfaceColor = surfaceColor,
                    pressFraction = 0f,
                    shader = null,
                )
            }
        }

        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = iconTint,
            modifier = Modifier.size(iconSize),
        )
    }
}
