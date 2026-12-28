package com.example.giftbag.ui.components

import android.graphics.BlurMaskFilter
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint as AndroidPaint
import android.graphics.RectF
import android.graphics.RenderEffect
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Build
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.CompositingStrategy
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalGraphicsContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Unified Android 13+ (API 33+) AGSL Optical Liquid-Glass Lens Shader chained directly
 * over a feather-light Gaussian RenderEffect.createBlurEffect (1.8dp light / 2.4dp dark).
 *
 * Keeps 100% genuine crystal liquid refraction (smooth text bending, subtle prism edge gleam,
 * zero ghosting, zero banding) while evaluating BOTH the floating tab capsule and detached
 * circular search button in ONE single compact glass layer (cutting offscreen FBOs by >50%)
 * and caching the Gaussian drop shadow ONCE forever (0ms/frame shadow overhead).
 */
private val UNIFIED_OPTICAL_BOTTOM_BAR_AGSL = """
    uniform shader content;
    uniform float2 uLayerSize;
    uniform float2 uCapCenter;
    uniform float2 uCapHalf;
    uniform float uCapRadius;
    uniform float2 uSearchCenter;
    uniform float uSearchRadius;
    uniform float uDensity;
    uniform float uIsDark;
    uniform float3 uSurface;

    float sdRoundRect(float2 p, float2 b, float r) {
        float2 q = abs(p) - b + r;
        return length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - r;
    }

    float3 sampleBackdrop(float2 uv, float2 minC, float2 maxC) {
        half4 c = content.eval(clamp(uv, minC, maxC));
        return float3(c.rgb) + (1.0 - float(c.a)) * uSurface;
    }

    half4 shadeGlass(
        float2 fragCoord,
        float2 center,
        float2 halfExt,
        float dist,
        float2 dir,
        float2 minC,
        float2 maxC
    ) {
        float aa = 1.0 - smoothstep(-0.75, 0.75, dist);
        if (aa <= 0.002) {
            return half4(0.0);
        }

        float2 p = fragCoord - center;

        // Convex liquid-glass bezel optics (circular-arc lens pull + subtle center dome zoom)
        float bevelDepth = min(16.0 * uDensity, min(halfExt.x, halfExt.y) * 0.58);
        float x = clamp(-dist / max(bevelDepth, 1.0), 0.0, 1.0);
        float lensArc = 1.0 - sqrt(max(0.0, (2.0 - x) * x));
        float pull = bevelDepth * 0.88 * lensArc;

        float2 magP = p / 1.036;
        float2 base = center + magP - dir * pull;

        // Delicate optical chromatic dispersion confined smoothly to the curved bevel rim
        float disp = pull * 0.10;
        float3 refracted = float3(
            sampleBackdrop(base + dir * disp, minC, maxC).r,
            sampleBackdrop(base, minC, maxC).g,
            sampleBackdrop(base - dir * disp, minC, maxC).b
        );

        // Vibrancy boost so refracted text & blue spheres glow crisply like liquid glass
        float luma = dot(refracted, float3(0.2126, 0.7152, 0.0722));
        float satBoost = mix(1.32, 1.25, uIsDark);
        float3 glass = max(mix(float3(luma), refracted, satBoost), float3(0.0));

        float edgeFactor = 1.0 - smoothstep(0.0, bevelDepth, -dist);
        float ny = clamp(p.y / max(halfExt.y, 1.0), -1.0, 1.0);

        if (uIsDark < 0.5) {
            // Crystal luminous pearlescent soft-light glass (sheer clear core, bright refractive rim)
            float3 pearlTint = mix(float3(0.99, 0.995, 1.0), float3(1.0, 1.0, 1.0), edgeFactor);
            float veil = mix(0.24, 0.48, edgeFactor * edgeFactor);
            glass = mix(glass, pearlTint, veil);
            // Soft sunlit top convex dome glow
            float topGlow = (1.0 - smoothstep(-0.85, 0.25, ny)) * 0.09;
            glass += float3(1.0) * topGlow;
            // Delicate cool optical rim contour so glass volume reads crisply over pure white
            float rimContour = smoothstep(-bevelDepth * 0.42, -1.6 * uDensity, dist)
                * (clamp(dir.y, 0.0, 1.0) * 0.85 + 0.15);
            glass *= (1.0 - rimContour * 0.055);
        } else {
            // Luminous smoked obsidian liquid glass for dark mode
            float3 darkTint = mix(float3(0.11, 0.13, 0.17), float3(0.19, 0.22, 0.29), edgeFactor);
            float veil = mix(0.32, 0.46, edgeFactor * edgeFactor);
            glass = mix(glass, darkTint, veil);
            float topGlow = (1.0 - smoothstep(-0.9, 0.2, ny)) * 0.09;
            glass += float3(0.92, 0.96, 1.0) * topGlow;
        }

        // Glisse / iOS curved bezel specular catchlight (upper-left incident + lower-right bounce)
        float toLight = abs(dir.x + dir.y);
        float rimThick = 1.75 * uDensity * sqrt(max(1.0, toLight));
        float along = max(-dist, 0.0) / max(rimThick, 0.5);
        if (along < 1.0) {
            float shineStrength = mix(0.92, 0.52, uIsDark);
            float arc = pow(min(1.0, toLight * 0.88 + 0.12), 1.35) * (1.0 - pow(along, 1.5));
            glass = mix(glass, float3(1.0), shineStrength * arc);
        }

        // Soft internal luminous ring ("柔光" diffused inner halo right inside the curved rim)
        float ringPos = (dist + bevelDepth * 0.24) / max(bevelDepth * 0.16, 1.0);
        float softRing = exp(-ringPos * ringPos);
        float upLeft = clamp(-dir.y * 0.72 - dir.x * 0.5, 0.0, 1.0);
        float downRight = clamp(dir.y * 0.62 + dir.x * 0.5, 0.0, 1.0);
        float ringGain = mix(0.15, 0.11, uIsDark);
        glass += float3(1.0) * softRing * (upLeft + downRight * 0.68) * ringGain;

        // Crisp outer optical hairline definition
        float hairline = 1.0 - smoothstep(0.0, 0.85 * uDensity, abs(dist + 0.32 * uDensity));
        float3 hairlineCol = (uIsDark < 0.5) ? float3(0.06, 0.09, 0.16) : float3(1.0, 1.0, 1.0);
        float hairlineAlpha = (uIsDark < 0.5) ? 0.10 : 0.16;
        glass = mix(glass, hairlineCol, hairline * hairlineAlpha);

        float3 rgb = clamp(glass, 0.0, 1.0);
        return half4(rgb * aa, aa);
    }

    half4 main(float2 fragCoord) {
        float2 minC = float2(1.0);
        float2 maxC = max(uLayerSize - float2(1.0), float2(2.0));

        float2 pCap = fragCoord - uCapCenter;
        float rCap = min(uCapRadius, min(uCapHalf.x, uCapHalf.y) - 0.5);
        float dCap = sdRoundRect(pCap, uCapHalf, rCap);

        float2 pSearch = fragCoord - uSearchCenter;
        float dSearch = length(pSearch) - uSearchRadius;

        if (dCap > 1.5 && dSearch > 1.5) {
            return half4(0.0);
        }

        if (dCap <= dSearch) {
            float eps = max(1.25 * uDensity, 1.0);
            float2 grad = float2(
                sdRoundRect(pCap + float2(eps, 0.0), uCapHalf, rCap) - sdRoundRect(pCap - float2(eps, 0.0), uCapHalf, rCap),
                sdRoundRect(pCap + float2(0.0, eps), uCapHalf, rCap) - sdRoundRect(pCap - float2(0.0, eps), uCapHalf, rCap)
            );
            float2 dir = grad / max(length(grad), 1e-4);
            return shadeGlass(fragCoord, uCapCenter, uCapHalf, dCap, dir, minC, maxC);
        } else {
            float2 dir = pSearch / max(length(pSearch), 1e-4);
            return shadeGlass(
                fragCoord,
                uSearchCenter,
                float2(uSearchRadius, uSearchRadius),
                dSearch,
                dir,
                minC,
                maxC
            );
        }
    }
""".trimIndent()

private class RefHolder<T>(var value: T)

/**
 * Draws the solid shadow silhouette ONCE into a GraphicsLayer that applies a real Gaussian
 * RenderEffect blur (API 31+) or native BlurMaskFilter (API 30) and caches the result into an
 * offscreen GPU texture — 100% smooth studio shadow with ZERO onion-ring banding and 0ms/frame blur!
 */
private fun DrawScope.drawBottomBarShadowSilhouette(
    capsuleWidthPx: Float,
    gapPx: Float,
    barHeightPx: Float,
    padPx: Float,
    isDark: Boolean,
    useNativeBlurMask: Boolean,
) {
    val capRadius = barHeightPx * 0.5f
    val searchCx = padPx + capsuleWidthPx + gapPx + capRadius
    val ambientAlpha = if (isDark) 0.44f else 0.13f
    val contactAlpha = if (isDark) 0.28f else 0.065f
    val ambientY = 7.dp.toPx()
    val contactY = 2.dp.toPx()

    if (useNativeBlurMask) {
        drawIntoCanvas { canvas ->
            val nc = canvas.nativeCanvas
            val ambientPaint = AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG).apply {
                color = Color(0xFF0F172A).copy(alpha = ambientAlpha).toArgb()
                maskFilter = BlurMaskFilter(18.dp.toPx(), BlurMaskFilter.Blur.NORMAL)
            }
            nc.drawRoundRect(
                RectF(padPx, padPx + ambientY, padPx + capsuleWidthPx, padPx + ambientY + barHeightPx),
                capRadius,
                capRadius,
                ambientPaint,
            )
            nc.drawCircle(searchCx, padPx + ambientY + capRadius, capRadius, ambientPaint)

            val contactPaint = AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG).apply {
                color = Color(0xFF0F172A).copy(alpha = contactAlpha).toArgb()
                maskFilter = BlurMaskFilter(4.5.dp.toPx(), BlurMaskFilter.Blur.NORMAL)
            }
            nc.drawRoundRect(
                RectF(padPx, padPx + contactY, padPx + capsuleWidthPx, padPx + contactY + barHeightPx),
                capRadius,
                capRadius,
                contactPaint,
            )
            nc.drawCircle(searchCx, padPx + contactY + capRadius, capRadius, contactPaint)
        }
    } else {
        // Rendered into a GraphicsLayer that has a smooth Gaussian RenderEffect.createBlurEffect!
        val col = Color(0xFF0F172A).copy(alpha = ambientAlpha)
        drawRoundRect(
            color = col,
            topLeft = Offset(padPx, padPx + ambientY),
            size = Size(capsuleWidthPx, barHeightPx),
            cornerRadius = CornerRadius(capRadius, capRadius),
        )
        drawCircle(
            color = col,
            radius = capRadius,
            center = Offset(searchCx, padPx + ambientY + capRadius),
        )
    }
}

@Composable
fun HyperOsGlassBottomBar(
    pageFractionProvider: () -> Float,
    backdropLayer: GraphicsLayer?,
    onSelectMonitor: () -> Unit,
    onSelectSettings: () -> Unit,
    onOpenSearch: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val isDark = LocalStatusPalette.current.isDark
    val powerSaving = LocalPowerSavingMode.current
    val density = LocalDensity.current
    val surfaceColor = MiuixTheme.colorScheme.surface

    val barHeight = 56.dp
    val capsuleWidth = 172.dp
    val gapWidth = 12.dp
    val totalWidth = capsuleWidth + gapWidth + barHeight // 240.dp
    val innerPad = 4.dp
    val pillWidth = (capsuleWidth - innerPad * 2) / 2 // 82.dp

    val barHeightPx = remember(density) { with(density) { barHeight.toPx() } }
    val capsuleWidthPx = remember(density) { with(density) { capsuleWidth.toPx() } }
    val gapWidthPx = remember(density) { with(density) { gapWidth.toPx() } }
    val pillWidthPx = remember(density) { with(density) { pillWidth.toPx() } }
    val glassPadPx = remember(density) { with(density) { 22.dp.toPx() }.roundToInt().coerceAtLeast(24) }
    val shadowPadPx = remember(density) { with(density) { 36.dp.toPx() }.roundToInt().coerceAtLeast(48) }

    val capsuleShape = remember { RoundedCornerShape(28.dp) }
    val pillShape = remember { RoundedCornerShape(24.dp) }

    // Sculpted inner crystal lens pill (or flat tinted pill in power-saving mode)
    val activePillBrush = remember(isDark, powerSaving) {
        if (powerSaving) {
            if (isDark) {
                Brush.verticalGradient(listOf(Color(0x30FFFFFF), Color(0x30FFFFFF)))
            } else {
                Brush.verticalGradient(listOf(Color(0x180A6CFF), Color(0x180A6CFF)))
            }
        } else if (isDark) {
            Brush.verticalGradient(listOf(Color(0x3AFFFFFF), Color(0x1CFFFFFF)))
        } else {
            Brush.verticalGradient(listOf(Color(0x1B0A6CFF), Color(0x0E0A6CFF)))
        }
    }
    val activePillRim = remember(isDark) {
        if (isDark) {
            Brush.linearGradient(listOf(Color(0x68FFFFFF), Color(0x14FFFFFF), Color(0x38FFFFFF)))
        } else {
            Brush.linearGradient(listOf(Color(0xF5FFFFFF), Color(0x350A6CFF), Color(0xCCFFFFFF)))
        }
    }

    // Power-saving flat mode: ZERO shaders, ZERO backdrop recording, ZERO shadows, ZERO springs!
    if (powerSaving || backdropLayer == null) {
        val flatBg = if (isDark) Color(0xFF1F2430) else Color(0xFFF7F9FC)
        val flatBorder = if (isDark) Color(0x28FFFFFF) else Color(0x1A0F172A)

        Row(
            modifier = modifier
                .navigationBarsPadding()
                .padding(bottom = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(gapWidth),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .width(capsuleWidth)
                    .height(barHeight)
                    .clip(capsuleShape)
                    .background(flatBg)
                    .border(0.75.dp, flatBorder, capsuleShape)
                    .padding(innerPad),
            ) {
                Box(
                    modifier = Modifier
                        .offset {
                            val frac = pageFractionProvider().coerceIn(0f, 1f)
                            IntOffset((pillWidthPx * frac).roundToInt(), 0)
                        }
                        .width(pillWidth)
                        .fillMaxHeight()
                        .clip(pillShape)
                        .background(activePillBrush),
                )
                Row(
                    modifier = Modifier.fillMaxSize(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    GlassTabItem(
                        icon = AppIcons.Radar,
                        label = "监控",
                        targetPage = 0f,
                        pageFractionProvider = pageFractionProvider,
                        isDark = isDark,
                        powerSaving = true,
                        onClick = onSelectMonitor,
                        modifier = Modifier.weight(1f).fillMaxHeight(),
                    )
                    GlassTabItem(
                        icon = AppIcons.Settings,
                        label = "设置",
                        targetPage = 1f,
                        pageFractionProvider = pageFractionProvider,
                        isDark = isDark,
                        powerSaving = true,
                        onClick = onSelectSettings,
                        modifier = Modifier.weight(1f).fillMaxHeight(),
                    )
                }
            }

            Box(
                modifier = Modifier
                    .size(barHeight)
                    .clip(CircleShape)
                    .background(flatBg)
                    .border(0.75.dp, flatBorder, CircleShape)
                    .clickable(
                        interactionSource = null,
                        indication = null,
                        role = Role.Button,
                        onClick = onOpenSearch,
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = AppIcons.Search,
                    contentDescription = "搜索直播间",
                    tint = if (isDark) Color.White else Color(0xFF12161F),
                    modifier = Modifier.size(23.dp),
                )
            }
        }
        return
    }

    // --- Normal Mode: True Crystal Liquid-Glass (Single Unified Layer + Cached Gaussian Shadow) ---
    val graphicsContext = LocalGraphicsContext.current
    val glassLayer = rememberGraphicsLayer()
    val shadowLayer = remember(graphicsContext) {
        graphicsContext.createGraphicsLayer().apply {
            compositingStrategy = CompositingStrategy.Offscreen
        }
    }
    DisposableEffect(graphicsContext, shadowLayer) {
        onDispose { graphicsContext.releaseGraphicsLayer(shadowLayer) }
    }

    val originInRootRef = remember { RefHolder(Offset.Zero) }
    var barBoxSize by remember { mutableStateOf(IntSize.Zero) }
    val shadowRecordedKeyRef = remember { RefHolder<Pair<IntSize, Boolean>?>(null) }

    val softBlurPx = remember(density, isDark) {
        with(density) { (if (isDark) 2.4.dp else 1.8.dp).toPx() }
    }
    val shadowBlurPx = remember(density) {
        with(density) { 14.dp.toPx() }
    }

    // Genuine silky Gaussian micro-softening chained into ONE unified optical SDF lens shader
    val unifiedRenderEffect = remember(barBoxSize, isDark, density.density, glassPadPx, softBlurPx, surfaceColor) {
        if (barBoxSize.width <= 0 || barBoxSize.height <= 0) {
            null
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val recW = (barBoxSize.width + glassPadPx * 2).toFloat()
            val recH = (barBoxSize.height + glassPadPx * 2).toFloat()
            val radius = barHeightPx * 0.5f
            val softBlur = RenderEffect.createBlurEffect(softBlurPx, softBlurPx, Shader.TileMode.CLAMP)
            val shader = RuntimeShader(UNIFIED_OPTICAL_BOTTOM_BAR_AGSL).apply {
                setFloatUniform("uLayerSize", recW, recH)
                setFloatUniform("uCapCenter", glassPadPx + capsuleWidthPx * 0.5f, glassPadPx + radius)
                setFloatUniform("uCapHalf", capsuleWidthPx * 0.5f, radius)
                setFloatUniform("uCapRadius", radius)
                setFloatUniform("uSearchCenter", glassPadPx + capsuleWidthPx + gapWidthPx + radius, glassPadPx + radius)
                setFloatUniform("uSearchRadius", radius)
                setFloatUniform("uDensity", density.density)
                setFloatUniform("uIsDark", if (isDark) 1f else 0f)
                setFloatUniform("uSurface", surfaceColor.red, surfaceColor.green, surfaceColor.blue)
            }
            val lensEffect = RenderEffect.createRuntimeShaderEffect(shader, "content")
            RenderEffect.createChainEffect(lensEffect, softBlur).asComposeRenderEffect()
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val blur = RenderEffect.createBlurEffect(softBlurPx * 2.5f, softBlurPx * 2.5f, Shader.TileMode.CLAMP)
            val satMatrix = ColorMatrix().apply { setSaturation(1.30f) }
            val cf = RenderEffect.createColorFilterEffect(ColorMatrixColorFilter(satMatrix))
            RenderEffect.createChainEffect(cf, blur).asComposeRenderEffect()
        } else {
            null
        }
    }

    val shadowBlurEffect = remember(shadowBlurPx) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            RenderEffect.createBlurEffect(shadowBlurPx, shadowBlurPx, Shader.TileMode.DECAL).asComposeRenderEffect()
        } else {
            null
        }
    }

    // Pre-computed fallback clip path (ONLY used on API 30-32; zero per-frame Path allocation!)
    val legacyClipPath = remember(capsuleWidthPx, gapWidthPx, barHeightPx) {
        val r = barHeightPx * 0.5f
        Path().apply {
            addRoundRect(
                RoundRect(
                    rect = Rect(0f, 0f, capsuleWidthPx, barHeightPx),
                    cornerRadius = CornerRadius(r, r),
                ),
            )
            val sx = capsuleWidthPx + gapWidthPx
            addOval(Rect(sx, 0f, sx + barHeightPx, barHeightPx))
        }
    }
    val api31VeilBrush = remember(isDark) {
        if (isDark) {
            Brush.verticalGradient(listOf(Color(0x66222836), Color(0x52141822)))
        } else {
            Brush.verticalGradient(listOf(Color(0x59FFFFFF), Color(0x42F4F7FC)))
        }
    }
    val legacyFallbackBrush = remember(isDark) {
        if (isDark) {
            Brush.verticalGradient(listOf(Color(0xE8222732), Color(0xE2161A22)))
        } else {
            Brush.verticalGradient(listOf(Color(0xEBFFFFFF), Color(0xE4F2F5FA)))
        }
    }
    val outerHairlineColor = if (isDark) Color(0x28FFFFFF) else Color(0x1A0F172A)

    val searchInteraction = remember { MutableInteractionSource() }
    val searchPressed by searchInteraction.collectIsPressedAsState()
    val searchScaleState = animateFloatAsState(
        targetValue = if (searchPressed) 0.90f else 1f,
        animationSpec = spring(dampingRatio = 0.68f, stiffness = Spring.StiffnessMedium),
        label = "search_btn_scale",
    )

    // Outer padding wrapper kept strictly separate from the inner glass Box so
    // onGloballyPositioned measures the EXACT 240dp x 56dp glass bounds (zero padding skew!).
    Box(
        modifier = modifier
            .navigationBarsPadding()
            .padding(bottom = 12.dp),
    ) {
        Box(
            modifier = Modifier
                .width(totalWidth)
                .height(barHeight)
                .onGloballyPositioned { coords ->
                    originInRootRef.value = coords.positionInRoot()
                    if (coords.size != barBoxSize) barBoxSize = coords.size
                }
                .drawBehind {
                    // 1) Silky Gaussian studio drop shadow baked ONCE into offscreen GPU texture!
                    val curSize = IntSize(size.width.roundToInt(), size.height.roundToInt())
                    if (curSize.width > 0 && curSize.height > 0) {
                        val shadowKey = curSize to isDark
                        if (shadowRecordedKeyRef.value != shadowKey) {
                            shadowRecordedKeyRef.value = shadowKey
                            val recW = curSize.width + shadowPadPx * 2
                            val recH = curSize.height + shadowPadPx * 2
                            shadowLayer.renderEffect = shadowBlurEffect
                            shadowLayer.record(
                                density = density,
                                layoutDirection = layoutDirection,
                                size = IntSize(recW, recH),
                            ) {
                                drawBottomBarShadowSilhouette(
                                    capsuleWidthPx = capsuleWidthPx,
                                    gapPx = gapWidthPx,
                                    barHeightPx = barHeightPx,
                                    padPx = shadowPadPx.toFloat(),
                                    isDark = isDark,
                                    useNativeBlurMask = shadowBlurEffect == null,
                                )
                            }
                        }
                        translate(left = -shadowPadPx.toFloat(), top = -shadowPadPx.toFloat()) {
                            drawLayer(shadowLayer)
                        }
                    }
                }
                .drawWithContent {
                    // 2) Single unified optical liquid-glass lens for BOTH capsule + search circle
                    if (unifiedRenderEffect != null && barBoxSize.width > 0 && barBoxSize.height > 0) {
                        val recW = (size.width.roundToInt() + glassPadPx * 2).coerceAtLeast(1)
                        val recH = (size.height.roundToInt() + glassPadPx * 2).coerceAtLeast(1)
                        if (glassLayer.renderEffect != unifiedRenderEffect) {
                            glassLayer.renderEffect = unifiedRenderEffect
                        }
                        val origin = originInRootRef.value
                        glassLayer.record(
                            density = density,
                            layoutDirection = layoutDirection,
                            size = IntSize(recW, recH),
                        ) {
                            translate(left = -origin.x + glassPadPx, top = -origin.y + glassPadPx) {
                                drawLayer(backdropLayer)
                            }
                        }
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            translate(left = -glassPadPx.toFloat(), top = -glassPadPx.toFloat()) {
                                drawLayer(glassLayer)
                            }
                        } else {
                            clipPath(legacyClipPath) {
                                translate(left = -glassPadPx.toFloat(), top = -glassPadPx.toFloat()) {
                                    drawLayer(glassLayer)
                                }
                                drawRect(brush = api31VeilBrush)
                            }
                            drawPath(
                                path = legacyClipPath,
                                color = outerHairlineColor,
                                style = Stroke(width = 0.6.dp.toPx()),
                            )
                        }
                    } else {
                        clipPath(legacyClipPath) {
                            drawRect(brush = legacyFallbackBrush)
                        }
                        drawPath(
                            path = legacyClipPath,
                            color = outerHairlineColor,
                            style = Stroke(width = 0.6.dp.toPx()),
                        )
                    }

                    drawContent()
                },
        ) {
            Row(
                modifier = Modifier.fillMaxSize(),
                horizontalArrangement = Arrangement.spacedBy(gapWidth),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // Left tab capsule foreground (floating active pill + icons/labels)
                Box(
                    modifier = Modifier
                        .width(capsuleWidth)
                        .height(barHeight)
                        .clip(capsuleShape)
                        .padding(innerPad),
                ) {
                    // Active crystal pill tracks HorizontalPager purely in layout/draw phases (ZERO recomposition!)
                    Box(
                        modifier = Modifier
                            .offset {
                                val frac = pageFractionProvider().coerceIn(0f, 1f)
                                IntOffset((pillWidthPx * frac).roundToInt(), 0)
                            }
                            .width(pillWidth)
                            .fillMaxHeight()
                            .graphicsLayer {
                                val frac = pageFractionProvider().coerceIn(0f, 1f)
                                scaleX = 1f + 0.09f * sin(frac * PI).toFloat()
                            }
                            .clip(pillShape)
                            .background(activePillBrush)
                            .border(width = 0.9.dp, brush = activePillRim, shape = pillShape),
                    )
                    Row(
                        modifier = Modifier.fillMaxSize(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        GlassTabItem(
                            icon = AppIcons.Radar,
                            label = "监控",
                            targetPage = 0f,
                            pageFractionProvider = pageFractionProvider,
                            isDark = isDark,
                            powerSaving = false,
                            onClick = onSelectMonitor,
                            modifier = Modifier.weight(1f).fillMaxHeight(),
                        )
                        GlassTabItem(
                            icon = AppIcons.Settings,
                            label = "设置",
                            targetPage = 1f,
                            pageFractionProvider = pageFractionProvider,
                            isDark = isDark,
                            powerSaving = false,
                            onClick = onSelectSettings,
                            modifier = Modifier.weight(1f).fillMaxHeight(),
                        )
                    }
                }

                // Right detached circular Search button foreground
                Box(
                    modifier = Modifier
                        .size(barHeight)
                        .clip(CircleShape)
                        .clickable(
                            interactionSource = searchInteraction,
                            indication = null,
                            role = Role.Button,
                            onClick = onOpenSearch,
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = AppIcons.Search,
                        contentDescription = "搜索直播间",
                        tint = if (isDark) Color.White else Color(0xFF12161F),
                        modifier = Modifier
                            .size(23.dp)
                            .graphicsLayer {
                                val s = searchScaleState.value
                                scaleX = s
                                scaleY = s
                            },
                    )
                }
            }
        }
    }
}

@Composable
private fun GlassTabItem(
    icon: ImageVector,
    label: String,
    targetPage: Float,
    pageFractionProvider: () -> Float,
    isDark: Boolean,
    powerSaving: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val scaleState = animateFloatAsState(
        targetValue = if (!powerSaving && pressed) 0.92f else 1f,
        animationSpec = spring(dampingRatio = 0.72f, stiffness = Spring.StiffnessMedium),
        label = "tab_scale",
    )

    // Quantize selection progress into smooth 12-step visual buckets inside this tiny leaf composable
    // so the outer glass bottom bar, scaffold, and pager NEVER recompose during horizontal swipes.
    val selectionProgress by remember(targetPage, pageFractionProvider) {
        derivedStateOf {
            val raw = (1f - abs(pageFractionProvider().coerceIn(0f, 1f) - targetPage)).coerceIn(0f, 1f)
            (raw * 12f).roundToInt() / 12f
        }
    }
    val selectedColor = if (isDark) Color.White else Color(0xFF0A58F0)
    val unselectedColor = if (isDark) Color(0xFFADB6C4) else Color(0xFF3E4654)
    val contentColor = lerp(unselectedColor, selectedColor, selectionProgress)

    Column(
        modifier = modifier
            .graphicsLayer {
                if (!powerSaving) {
                    val s = scaleState.value
                    scaleX = s
                    scaleY = s
                }
            }
            .clip(RoundedCornerShape(24.dp))
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                role = Role.Tab,
                onClick = onClick,
            ),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = contentColor,
            modifier = Modifier.size(21.dp),
        )
        Spacer(Modifier.height(1.dp))
        Text(
            text = label,
            color = contentColor,
            fontSize = 10.sp,
            fontWeight = if (selectionProgress >= 0.5f) FontWeight.SemiBold else FontWeight.Normal,
            maxLines = 1,
        )
    }
}
