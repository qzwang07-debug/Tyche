package com.example.giftbag.ui.components

import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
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
import androidx.compose.foundation.layout.BoxScope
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.graphics.shadow.Shadow
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Android 13+ (API 33+) AGSL Optical Soft-Light / Liquid Glass Lens Shader.
 *
 * Replaces flat cloudy frosted blur ("磨砂玻璃") with genuine optical refraction:
 *  - Glisse / Apple Liquid Glass circular-arc SDF bezel refraction along the perimeter
 *  - Subtle optical chromatic dispersion confined to the curved bevel
 *  - Crystal-clear low-fog interior with gentle vibrancy lift
 *  - Diagonal specular bevel catchlight (upper-left incident + lower-right echo)
 *  - Soft luminous internal ring ("柔光") + subtle lower optical thickness shading
 */
private val OPTICAL_SOFT_GLASS_AGSL = """
    uniform shader content;
    uniform float2 uLayerSize;
    uniform float2 uCenter;
    uniform float2 uHalf;
    uniform float uRadius;
    uniform float uDensity;
    uniform float uIsDark;
    uniform float3 uSurface;

    float sdRoundRect(float2 p, float2 b, float r) {
        float2 q = abs(p) - b + r;
        return length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - r;
    }

    float3 sampleBackdrop(float2 uv) {
        half4 c = content.eval(uv);
        return float3(c.rgb) + (1.0 - float(c.a)) * uSurface;
    }

    half4 main(float2 fragCoord) {
        float2 minC = float2(1.0);
        float2 maxC = max(uLayerSize - float2(1.0), float2(2.0));
        float2 p = fragCoord - uCenter;
        float r = min(uRadius, min(uHalf.x, uHalf.y) - 0.5);
        float dist = sdRoundRect(p, uHalf, r);

        if (dist > 2.0) {
            return half4(sampleBackdrop(clamp(fragCoord, minC, maxC)), 1.0);
        }

        // Smooth SDF outward normal for curved bezel refraction
        float eps = max(1.25 * uDensity, 1.0);
        float2 grad = float2(
            sdRoundRect(p + float2(eps, 0.0), uHalf, r) - sdRoundRect(p - float2(eps, 0.0), uHalf, r),
            sdRoundRect(p + float2(0.0, eps), uHalf, r) - sdRoundRect(p - float2(0.0, eps), uHalf, r)
        );
        float2 dir = grad / max(length(grad), 1e-4);

        // Convex glass bezel optics (circular-arc lens pull + subtle center dome zoom)
        float bevelDepth = min(16.0 * uDensity, min(uHalf.x, uHalf.y) * 0.58);
        float x = clamp(-dist / max(bevelDepth, 1.0), 0.0, 1.0);
        float lensArc = 1.0 - sqrt(max(0.0, (2.0 - x) * x));
        float pull = bevelDepth * 0.88 * lensArc;

        float2 magP = p / 1.036;
        float2 base = uCenter + magP - dir * pull;

        // Subtle optical chromatic dispersion confined to the curved bevel rim
        float disp = pull * 0.11;
        float3 refracted = float3(
            sampleBackdrop(clamp(base + dir * disp, minC, maxC)).r,
            sampleBackdrop(clamp(base, minC, maxC)).g,
            sampleBackdrop(clamp(base - dir * disp, minC, maxC)).b
        );

        // Vibrancy boost so refracted colors glow crisply instead of looking muddy matte
        float luma = dot(refracted, float3(0.2126, 0.7152, 0.0722));
        float satBoost = mix(1.32, 1.25, uIsDark);
        float3 glass = max(mix(float3(luma), refracted, satBoost), float3(0.0));

        float edgeFactor = 1.0 - smoothstep(0.0, bevelDepth, -dist);
        float ny = clamp(p.y / max(uHalf.y, 1.0), -1.0, 1.0);

        if (uIsDark < 0.5) {
            // Crystal luminous pearlescent soft-light glass (sheer core, bright refractive rim)
            float3 pearlTint = mix(float3(0.99, 0.995, 1.0), float3(1.0, 1.0, 1.0), edgeFactor);
            float veil = mix(0.28, 0.50, edgeFactor * edgeFactor);
            glass = mix(glass, pearlTint, veil);
            // Soft sunlit top convex dome glow
            float topGlow = (1.0 - smoothstep(-0.85, 0.25, ny)) * 0.10;
            glass += float3(1.0) * topGlow;
            // Delicate cool optical rim contour so glass volume reads crisply over pure white
            float rimContour = smoothstep(-bevelDepth * 0.42, -1.6 * uDensity, dist) * (clamp(dir.y, 0.0, 1.0) * 0.85 + 0.15);
            glass *= (1.0 - rimContour * 0.055);
        } else {
            // Luminous smoked obsidian liquid glass for dark mode
            float3 darkTint = mix(float3(0.11, 0.13, 0.17), float3(0.19, 0.22, 0.29), edgeFactor);
            float veil = mix(0.36, 0.48, edgeFactor * edgeFactor);
            glass = mix(glass, darkTint, veil);
            float topGlow = (1.0 - smoothstep(-0.9, 0.2, ny)) * 0.10;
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
        float ringGain = mix(0.16, 0.11, uIsDark);
        glass += float3(1.0) * softRing * (upLeft + downRight * 0.68) * ringGain;

        return half4(clamp(glass, 0.0, 1.0), 1.0);
    }
""".trimIndent()

@Composable
fun HyperOsGlassSurface(
    backdropLayer: GraphicsLayer,
    shape: Shape,
    isDark: Boolean,
    modifier: Modifier = Modifier,
    cornerRadius: Dp? = null,
    surfaceColor: Color = MiuixTheme.colorScheme.surface,
    content: @Composable BoxScope.() -> Unit,
) {
    val density = LocalDensity.current
    val padPx = remember(density) { with(density) { 22.dp.toPx() }.roundToInt().coerceAtLeast(24) }
    val softBlurPx = remember(density, isDark) {
        with(density) { (if (isDark) 2.6.dp else 2.0.dp).toPx() }
    }
    val glassLayer = rememberGraphicsLayer()
    var originInRoot by remember { mutableStateOf(Offset.Zero) }
    var boxSize by remember { mutableStateOf(IntSize.Zero) }

    val cornerRadiusPx = remember(density, cornerRadius, boxSize) {
        if (cornerRadius != null) {
            with(density) { cornerRadius.toPx() }
        } else {
            min(boxSize.width, boxSize.height) * 0.5f
        }
    }

    // Android 13+: true AGSL optical SDF liquid-glass lens over a feather-light silk blur.
    // Android 12: crisp low-radius blur + vibrancy lift fallback.
    val composeRenderEffect = remember(boxSize, isDark, density.density, padPx, softBlurPx, cornerRadiusPx, surfaceColor) {
        if (boxSize.width <= 0 || boxSize.height <= 0) {
            null
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val recW = (boxSize.width + padPx * 2).toFloat()
            val recH = (boxSize.height + padPx * 2).toFloat()
            val softBlur = RenderEffect.createBlurEffect(softBlurPx, softBlurPx, Shader.TileMode.CLAMP)
            val shader = RuntimeShader(OPTICAL_SOFT_GLASS_AGSL).apply {
                setFloatUniform("uLayerSize", recW, recH)
                setFloatUniform("uCenter", padPx + boxSize.width * 0.5f, padPx + boxSize.height * 0.5f)
                setFloatUniform("uHalf", boxSize.width * 0.5f, boxSize.height * 0.5f)
                setFloatUniform("uRadius", cornerRadiusPx)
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
    val ambientShadow = remember(isDark) {
        Shadow(
            radius = 22.dp,
            color = Color(0xFF0F172A),
            alpha = if (isDark) 0.46f else 0.12f,
            offset = DpOffset(0.dp, 8.dp),
        )
    }
    val contactShadow = remember(isDark) {
        Shadow(
            radius = 6.dp,
            color = Color(0xFF0F172A),
            alpha = if (isDark) 0.30f else 0.06f,
            offset = DpOffset(0.dp, 2.dp),
        )
    }

    Box(
        modifier = modifier
            .onGloballyPositioned { coords ->
                originInRoot = coords.positionInRoot()
                boxSize = coords.size
            }
            .dropShadow(shape = shape, shadow = ambientShadow)
            .dropShadow(shape = shape, shadow = contactShadow)
            .clip(shape)
            .drawWithContent {
                val outline = shape.createOutline(size, layoutDirection, this)
                val path = Path().apply {
                    when (outline) {
                        is Outline.Rectangle -> addRect(outline.rect)
                        is Outline.Rounded -> addRoundRect(outline.roundRect)
                        is Outline.Generic -> addPath(outline.path)
                    }
                }

                if (composeRenderEffect != null && boxSize.width > 0 && boxSize.height > 0) {
                    val recW = (size.width.roundToInt() + padPx * 2).coerceAtLeast(1)
                    val recH = (size.height.roundToInt() + padPx * 2).coerceAtLeast(1)
                    glassLayer.renderEffect = composeRenderEffect
                    glassLayer.record(size = IntSize(recW, recH)) {
                        translate(left = -originInRoot.x + padPx, top = -originInRoot.y + padPx) {
                            drawLayer(backdropLayer)
                        }
                    }
                    clipPath(path) {
                        translate(left = -padPx.toFloat(), top = -padPx.toFloat()) {
                            drawLayer(glassLayer)
                        }
                        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                            drawRect(brush = api31VeilBrush)
                        }
                    }
                } else {
                    clipPath(path) {
                        drawRect(brush = legacyFallbackBrush)
                    }
                }

                // Crisp optical glass outer hairline definition
                drawPath(
                    path = path,
                    color = outerHairlineColor,
                    style = Stroke(width = 0.6.dp.toPx()),
                )

                drawContent()
            },
        content = content,
    )
}

@Composable
fun HyperOsGlassBottomBar(
    pageFraction: Float,
    backdropLayer: GraphicsLayer,
    onSelectMonitor: () -> Unit,
    onSelectSettings: () -> Unit,
    onOpenSearch: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val isDark = LocalStatusPalette.current.isDark
    val density = LocalDensity.current
    val barHeight = 56.dp
    val capsuleWidth = 172.dp
    val innerPad = 4.dp
    val pillWidth = (capsuleWidth - innerPad * 2) / 2 // 82.dp
    val pillWidthPx = remember(density) { with(density) { pillWidth.toPx() } }
    val capsuleShape = RoundedCornerShape(barHeight / 2)
    val pillShape = RoundedCornerShape((barHeight - innerPad * 2) / 2)

    val frac = pageFraction.coerceIn(0f, 1f)
    // Natural liquid jelly stretch synced 1:1 with finger drag / horizontal pager glide
    val stretchX = 1f + 0.09f * sin(frac * PI).toFloat()

    // Sculpted inner crystal lens pill (subtle sapphire-mist glass on light crystal, platinum on dark)
    val activePillBrush = remember(isDark) {
        if (isDark) {
            Brush.verticalGradient(
                listOf(Color(0x3AFFFFFF), Color(0x1CFFFFFF)),
            )
        } else {
            Brush.verticalGradient(
                listOf(Color(0x1B0A6CFF), Color(0x0E0A6CFF)),
            )
        }
    }
    val activePillRim = remember(isDark) {
        if (isDark) {
            Brush.linearGradient(
                listOf(Color(0x68FFFFFF), Color(0x14FFFFFF), Color(0x38FFFFFF)),
            )
        } else {
            Brush.linearGradient(
                listOf(Color(0xF5FFFFFF), Color(0x350A6CFF), Color(0xCCFFFFFF)),
            )
        }
    }
    val activePillShadow = remember(isDark) {
        Shadow(
            radius = 6.dp,
            color = if (isDark) Color(0xFF0F172A) else Color(0xFF0A6CFF),
            alpha = if (isDark) 0.28f else 0.09f,
            offset = DpOffset(0.dp, 2.dp),
        )
    }

    val searchInteraction = remember { MutableInteractionSource() }
    val searchPressed by searchInteraction.collectIsPressedAsState()
    val searchScale by animateFloatAsState(
        targetValue = if (searchPressed) 0.90f else 1f,
        animationSpec = spring(dampingRatio = 0.68f, stiffness = Spring.StiffnessMedium),
        label = "search_btn_scale",
    )

    Row(
        modifier = modifier
            .navigationBarsPadding()
            .padding(bottom = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // Left floating optical soft-glass tab capsule (MIUI Gallery proportions: 172dp × 56dp)
        HyperOsGlassSurface(
            backdropLayer = backdropLayer,
            shape = capsuleShape,
            isDark = isDark,
            cornerRadius = barHeight / 2,
            modifier = Modifier
                .width(capsuleWidth)
                .height(barHeight),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPad),
            ) {
                // Floating crystal active tab pill tracking HorizontalPager live
                Box(
                    modifier = Modifier
                        .offset { IntOffset((pillWidthPx * frac).roundToInt(), 0) }
                        .width(pillWidth)
                        .fillMaxHeight()
                        .graphicsLayer {
                            scaleX = stretchX
                        }
                        .dropShadow(shape = pillShape, shadow = activePillShadow)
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
                        selectionProgress = (1f - abs(frac - 0f)).coerceIn(0f, 1f),
                        isDark = isDark,
                        onClick = onSelectMonitor,
                        modifier = Modifier.weight(1f).fillMaxHeight(),
                    )
                    GlassTabItem(
                        icon = AppIcons.Settings,
                        label = "设置",
                        selectionProgress = (1f - abs(frac - 1f)).coerceIn(0f, 1f),
                        isDark = isDark,
                        onClick = onSelectSettings,
                        modifier = Modifier.weight(1f).fillMaxHeight(),
                    )
                }
            }
        }

        // Right detached circular optical soft-glass Search button (56dp × 56dp)
        HyperOsGlassSurface(
            backdropLayer = backdropLayer,
            shape = CircleShape,
            isDark = isDark,
            cornerRadius = barHeight / 2,
            modifier = Modifier
                .size(barHeight)
                .graphicsLayer {
                    scaleX = searchScale
                    scaleY = searchScale
                }
                .clickable(
                    interactionSource = searchInteraction,
                    indication = null,
                    role = Role.Button,
                    onClick = onOpenSearch,
                ),
        ) {
            Box(
                modifier = Modifier.fillMaxSize(),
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
    }
}

@Composable
private fun GlassTabItem(
    icon: ImageVector,
    label: String,
    selectionProgress: Float,
    isDark: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) 0.92f else 1f,
        animationSpec = spring(dampingRatio = 0.72f, stiffness = Spring.StiffnessMedium),
        label = "tab_scale",
    )
    val selectedColor = if (isDark) Color.White else Color(0xFF0A58F0)
    val unselectedColor = if (isDark) Color(0xFFADB6C4) else Color(0xFF3E4654)
    val contentColor = lerp(unselectedColor, selectedColor, selectionProgress)

    Column(
        modifier = modifier
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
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
