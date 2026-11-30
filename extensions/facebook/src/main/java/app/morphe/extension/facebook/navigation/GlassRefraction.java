/*
 * Copyright 2026 Hushfacebook contributors
 * https://github.com/SysAdminDoc/Hushfacebook
 */
package app.morphe.extension.facebook.navigation;

import android.graphics.Canvas;
import android.graphics.RectF;
import android.graphics.RenderEffect;
import android.graphics.RenderNode;
import android.graphics.RuntimeShader;
import android.os.Build;

import androidx.annotation.Nullable;

import app.morphe.extension.facebook.settings.Settings;
import app.morphe.extension.shared.Logger;
import app.morphe.extension.shared.Utils;

/**
 * The bend in the see-through bars' liquid glass, on Android 13 and newer: the bar's blurred
 * backdrop, the same recording the frost draws, through a small shader that magnifies it a
 * little in the middle and bends it more toward the edge, as glass would — the way HushGram's
 * GlassLens works over its one blurred backdrop. It runs through the
 * shader into a render node of its own, so nothing is read back and no view is touched. Before
 * Android 13 there is no shader to run and the bars keep their plain frost. A failure turns the
 * bend off for that bar and the frost carries on.
 *
 * <p>Two shapes share the one shader: the pill's rim, the band at its edge mirrored the way the
 * edge of real glass bends what's behind it, and a bubble, the backdrop magnified inside a box, which
 * the rounded tab bar uses for the spot behind the selected tab. The top bar asks for its rim
 * with a box running past its other three edges, so only the bottom one bends, the way HushGram's
 * top bar borrows the pill's rim (#513 there).
 */
public final class GlassRefraction {
    /** How much the centre of a bubble magnifies, and how much more its rim bends the backdrop. */
    static final float CENTRE_MAGNIFY = 0.10f;
    static final float RIM_BEND = 0.14f;

    /**
     * The most the bend may pull the backdrop in toward its middle at the rim, centre and rim
     * together, so a strong bend magnifies without turning the picture inside out.
     */
    static final float MAX_PULL = 0.8f;

    /** How much the bubble's middle magnifies at [bend], the Glass bend slider's scale. */
    static float centre(float bend) {
        return Math.min(MAX_PULL, CENTRE_MAGNIFY * bend);
    }

    /** How much more the bubble's rim bends at [bend], within what {@link #centre} leaves of {@link #MAX_PULL}. */
    static float rimBend(float bend) {
        return Math.max(0f, Math.min(MAX_PULL - centre(bend), RIM_BEND * bend));
    }

    private static final String SHADER = ""
            + "uniform shader content;\n"
            + "uniform float4 box;\n"
            + "uniform float radius;\n"
            + "uniform float centre;\n"
            + "uniform float rim;\n"
            + "half4 main(float2 p) {\n"
            + "  float2 mid = (box.xy + box.zw) * 0.5;\n"
            + "  float2 hs = (box.zw - box.xy) * 0.5;\n"
            + "  float2 q = abs(p - mid) - (hs - float2(radius));\n"
            + "  float d = length(max(q, float2(0.0))) + min(max(q.x, q.y), 0.0) - radius;\n"
            + "  float inside = clamp(0.5 - d, 0.0, 1.0);\n"
            + "  if (inside <= 0.0) return half4(0.0);\n"
            + "  float depth = clamp(-d / max(1.0, min(hs.x, hs.y)), 0.0, 1.0);\n"
            + "  float bend = (1.0 - depth) * (1.0 - depth);\n"
            + "  float2 source = mid + (p - mid) * (1.0 - centre - rim * bend);\n"
            + "  return content.eval(source) * inside;\n"
            + "}\n";

    /**
     * The pill's rim, the way HushGram's GlassLens draws it: within {@link #RIM_BAND} of the edge
     * the blurred backdrop is mirrored across the band's inner line, as {@link #rimSource} works
     * out, so what runs under the edge shows upside down and moves the other way, as it does
     * through the edge of real glass. Past the band the shader draws the backdrop unchanged, so
     * only the band differs from the frost underneath.
     */
    private static final String RIM_SHADER = ""
            + "uniform shader content;\n"
            + "uniform float4 box;\n"
            + "uniform float radius;\n"
            + "uniform float band;\n"
            + "half4 main(float2 p) {\n"
            + "  float2 mid = (box.xy + box.zw) * 0.5;\n"
            + "  float2 hs = (box.zw - box.xy) * 0.5;\n"
            + "  float2 q = abs(p - mid) - (hs - float2(radius));\n"
            + "  float d = length(max(q, float2(0.0))) + min(max(q.x, q.y), 0.0) - radius;\n"
            + "  float inside = clamp(0.5 - d, 0.0, 1.0);\n"
            + "  if (inside <= 0.0) return half4(0.0);\n"
            + "  float2 side = sign(p - mid);\n"
            + "  float2 normal = q.x > 0.0 && q.y > 0.0 ? normalize(q) * side\n"
            + "      : (q.x > q.y ? float2(side.x, 0.0) : float2(0.0, side.y));\n"
            + "  float depth = max(0.0, -d);\n"
            + "  float2 source = depth < band ? p - normal * (2.0 * (band - depth)) : p;\n"
            + "  return content.eval(source) * inside;\n"
            + "}\n";

    /** How deep the rim's mirrored band reaches into the glass, as a share of half its shorter side. */
    static final float RIM_BAND = 0.42f;

    /**
     * The Zalo mod's liquid-glass lens, ported for the rim: the SDF edge slope drives the bend,
     * the RGB channels sample at split offsets for chromatic dispersion (the rainbow rim), plus
     * specular lobes, a saturation lift and adaptive brightening. Same uniforms as MagicAI's
     * PillGlassDrawable/TabDropletView port; lengths are layer pixels.
     */
    private static final String LENS_SHADER = ""
            + "uniform shader content;\n"
            + "uniform float2 center;\n"
            + "uniform float2 size;\n"
            + "uniform float4 radius;\n"
            + "uniform float thickness;\n"
            + "uniform float refract_px;\n"
            + "uniform float falloff;\n"
            + "uniform float dispersion;\n"
            + "uniform float rimSoft;\n"
            + "uniform float satFactor;\n"
            + "uniform float adaptiveTint;\n"
            + "uniform float4 glassTint;\n"
            + "uniform float dimAmount;\n"
            + "uniform float4 tintColor;\n"
            + "uniform float solidity;\n"
            + "uniform float specStrength;\n"
            + "uniform float2 lightDir;\n"
            + "uniform float rimBandMax;\n"
            + "uniform float refractDir;\n"
            + "uniform float press;\n"
            + "uniform float2 touchPos;\n"
            + "uniform float touchAmp;\n"
            + "uniform float2 sampleLo;\n"
            + "uniform float2 sampleHi;\n"
            + "float sdfRect(float2 p, float4 r) {\n"
            + "  r.xy = (p.x > 0.0) ? r.xy : r.zw;\n"
            + "  r.x  = (p.y > 0.0) ? r.x  : r.y;\n"
            + "  float2 q = abs(p) - size + r.x;\n"
            + "  return length(max(q, float2(0.0))) + min(max(q.x, q.y), 0.0) - r.x;\n"
            + "}\n"
            + "half4 main(float2 fragCoord) {\n"
            + "  float2 p = fragCoord - center;\n"
            + "  float d = sdfRect(p, radius);\n"
            + "  float cov = clamp(0.5 - d / 1.5, 0.0, 1.0);\n"
            + "  if (cov <= 0.004) return half4(0.0);\n"
            + "  float2 n = float2(\n"
            + "    sdfRect(p + float2(1.0, 0.0), radius) - sdfRect(p - float2(1.0, 0.0), radius),\n"
            + "    sdfRect(p + float2(0.0, 1.0), radius) - sdfRect(p - float2(0.0, 1.0), radius)\n"
            + "  );\n"
            + "  float nLen = length(n);\n"
            + "  n = nLen > 0.0001 ? n / nLen : float2(0.0, -1.0);\n"
            + "  float t = clamp(-d / max(thickness, 1.0), 0.0, 1.0);\n"
            + "  float edge = 1.0 - t;\n"
            + "  float slope;\n"
            + "  if (falloff > 0.001) {\n"
            + "    float gB = pow(5.0, -falloff);\n"
            + "    slope = (pow(1.0 + 4.0 * t, -falloff) - gB) / (1.0 - gB);\n"
            + "  } else {\n"
            + "    slope = edge * edge;\n"
            + "  }\n"
            + "  float refr = refract_px * (1.0 + 0.6 * press);\n"
            + "  float2 offset = n * (refractDir * slope * refr);\n"
            + "  if (touchAmp > 0.001) {\n"
            + "    float2 tp = p - touchPos;\n"
            + "    float tr = length(tp);\n"
            + "    float sigma = max(max(size.x, size.y), 1.0);\n"
            + "    float bump = touchAmp * exp(-(tr * tr) / (sigma * sigma * 0.30));\n"
            + "    if (tr > 1.0) offset -= (tp / tr) * (bump * refr * 0.5);\n"
            + "  }\n"
            + "  float spread = dispersion * slope;\n"
            + "  float2 lo = sampleLo;\n"
            + "  float2 hi = sampleHi;\n"
            + "  float3 col;\n"
            + "  if (spread < 0.004) {\n"
            + "    float2 c = clamp(fragCoord + offset, lo, hi);\n"
            + "    half4 s = content.eval(c);\n"
            + "    col = float3(s.r, s.g, s.b);\n"
            + "  } else {\n"
            + "    // Spectral dispersion (Kyant0 backdrop): seven taps strung along the\n"
            + "    // bend's offset, each feeding two channels, so the rim splits into a\n"
            + "    // real rainbow instead of an RGB fringe.\n"
            + "    float2 base = fragCoord + offset;\n"
            + "    half4 sP = content.eval(clamp(base - offset * (spread * 1.0), lo, hi));\n"
            + "    half4 sB = content.eval(clamp(base - offset * (spread * 0.667), lo, hi));\n"
            + "    half4 sC = content.eval(clamp(base - offset * (spread * 0.333), lo, hi));\n"
            + "    half4 sG = content.eval(clamp(base, lo, hi));\n"
            + "    half4 sY = content.eval(clamp(base + offset * (spread * 0.333), lo, hi));\n"
            + "    half4 sO = content.eval(clamp(base + offset * (spread * 0.667), lo, hi));\n"
            + "    half4 sR = content.eval(clamp(base + offset * (spread * 1.0), lo, hi));\n"
            + "    col = float3(\n"
            + "      sR.r / 3.5 + sO.r / 3.5 + sY.r / 3.5 + sP.r / 7.0,\n"
            + "      sO.g / 7.0 + sY.g / 3.5 + sG.g / 3.5 + sC.g / 3.5,\n"
            + "      sC.b / 3.0 + sB.b / 3.0 + sP.b / 3.0\n"
            + "    );\n"
            + "  }\n"
            + "  float3 raw = col;\n"
            + "  float3 graded = col;\n"
            + "  float lum = dot(graded, float3(0.2126, 0.7152, 0.0722));\n"
            + "  if (satFactor <= 1.0) {\n"
            + "    graded = mix(float3(lum), graded, satFactor);\n"
            + "  } else {\n"
            + "    float satNow = max(graded.r, max(graded.g, graded.b)) - min(graded.r, min(graded.g, graded.b));\n"
            + "    float room = 1.0 - smoothstep(0.2, 0.85, satNow);\n"
            + "    float hl = 1.0 - smoothstep(0.75, 0.98, lum);\n"
            + "    float amount = 1.0 + (satFactor - 1.0) * mix(0.3, 1.0, room * hl);\n"
            + "    graded = clamp(mix(float3(lum), graded, amount), float3(0.0), float3(1.0));\n"
            + "  }\n"
            + "  if (adaptiveTint > 0.5) {\n"
            + "    float lumT = dot(graded, float3(0.2126, 0.7152, 0.0722));\n"
            + "    float e = smoothstep(0.35, 0.75, lumT);\n"
            + "    graded = mix(graded, float3(1.0 - e), 0.14 + 0.08 * e);\n"
            + "  } else {\n"
            + "    graded = mix(graded, tintColor.rgb, tintColor.a);\n"
            + "  }\n"
            + "  graded = graded * (1.0 - dimAmount);\n"
            + "  if (glassTint.a > 0.002) {\n"
            + "    float lumTint = dot(graded, float3(0.2126, 0.7152, 0.0722));\n"
            + "    float3 absorbed = graded * mix(float3(1.0), glassTint.rgb, 0.85);\n"
            + "    float3 scattered = glassTint.rgb * (0.38 * (1.0 - lumTint));\n"
            + "    graded = mix(graded, clamp(absorbed + scattered, float3(0.0), float3(1.0)), glassTint.a);\n"
            + "  }\n"
            + "  float s = clamp(solidity, 0.0, 1.0);\n"
            + "  col = mix(raw, graded, s);\n"
            + "  if (solidity > 1.0) col *= 1.0 - min(0.6, (solidity - 1.0) * 0.3);\n"
            + "  float facing = dot(n, -lightDir);\n"
            + "  float lobeF = pow(max(facing, 0.0), 4.5);\n"
            + "  float lobeB = pow(max(-facing, 0.0), 4.5);\n"
            + "  float bandW = clamp(thickness * 0.3, 2.0, rimBandMax);\n"
            + "  float glowIn = clamp((-d - 1.0) / 2.0, 0.0, 1.0);\n"
            + "  float glow = glowIn * pow(clamp(1.0 - (-d - 3.0) / bandW, 0.0, 1.0), 1.5) * cov;\n"
            + "  float hair = clamp(1.0 - abs(d + 1.0) / 2.0, 0.0, 1.0) * cov;\n"
            + "  float spec = (hair * 0.70 * (lobeF + lobeB) + glow * 0.10 * lobeF)\n"
            + "               * specStrength * (1.0 - 0.35 * press);\n"
            + "  col += float3(spec);\n"
            + "  col = clamp(col, float3(0.0), float3(1.0));\n"
            + "  return half4(half3(col * cov), half(cov));\n"
            + "}\n";

    /**
     * How far in from the edge the rim samples the backdrop for a point [depth] in from it, in a
     * band [band] deep: past the band, the point itself, and within it, the mirror image across
     * the band's inner line, so the edge shows what's 2 x [band] in and the order runs backwards.
     * The same sum as {@link #RIM_SHADER}.
     */
    static float rimSource(float depth, float band) {
        return depth < band ? 2f * band - depth : depth;
    }

    /** The deepest the rim's band may reach, as a share of half the glass's shorter side. */
    static final float MAX_RIM_BAND = 0.95f;

    /** The lowest Glass bend a person can pick, in percent: no bend at all. */
    public static final int MIN_BEND = 0;
    /** The highest, twice the standard bend. */
    public static final int MAX_BEND = 200;
    /** What's picked with no Glass bend saved, in percent. */
    public static final int DEFAULT_BEND = 100;

    /** The lowest Glass opacity a person can pick, in percent: the bend shows nothing. */
    public static final int MIN_OPACITY = 0;
    /** The highest, twice the standard opacity. */
    public static final int MAX_OPACITY = 200;
    /** What's picked with no Glass opacity saved, in percent. */
    public static final int DEFAULT_OPACITY = 100;

    /** The lowest Rainbow rim a person can pick, in percent: no chromatic split at all. */
    public static final int MIN_RAINBOW = 0;
    /** The highest, twice the standard rainbow. */
    public static final int MAX_RAINBOW = 200;
    /** What's picked with no Rainbow rim saved, in percent. */
    public static final int DEFAULT_RAINBOW = 100;

    /** The Rainbow rim [saved] picks, in percent, held to {@link #MIN_RAINBOW} to {@link #MAX_RAINBOW}, or {@link #DEFAULT_RAINBOW} for blank or not a number. */
    public static int rainbowPercent(@Nullable String saved) {
        if (saved == null) return DEFAULT_RAINBOW;
        String text = saved.trim();
        if (text.isEmpty() || text.length() > 4) return DEFAULT_RAINBOW;
        try {
            return Math.max(MIN_RAINBOW, Math.min(MAX_RAINBOW, Integer.parseInt(text)));
        } catch (NumberFormatException notANumber) {
            return DEFAULT_RAINBOW;
        }
    }

    /** [percent] as the multiplier the bend is scaled by, kept inside the row's range. */
    static float scale(int percent) {
        return Math.max(MIN_BEND, Math.min(MAX_BEND, percent)) / 100f;
    }

    /** The rim's band at [percent] of its standard depth, as a share of half the glass's shorter side. */
    static float bandShare(int percent) {
        return Math.min(MAX_RIM_BAND, RIM_BAND * scale(percent));
    }

    /**
     * The Glass bend [saved] picks, in percent, held to {@link #MIN_BEND} to {@link #MAX_BEND}, or
     * {@link #DEFAULT_BEND} for blank or not a number. Its own parse, so the bend doesn't load the
     * bars' drawables for a number.
     */
    public static int bendPercent(@Nullable String saved) {
        if (saved == null) return DEFAULT_BEND;
        String text = saved.trim();
        if (text.isEmpty() || text.length() > 4) return DEFAULT_BEND;
        try {
            return Math.max(MIN_BEND, Math.min(MAX_BEND, Integer.parseInt(text)));
        } catch (NumberFormatException notANumber) {
            return DEFAULT_BEND;
        }
    }

    /**
     * The Glass opacity [saved] picks, in percent, held to {@link #MIN_OPACITY} to
     * {@link #MAX_OPACITY}, or {@link #DEFAULT_OPACITY} for blank or not a number. Its own parse,
     * like {@link #bendPercent}'s.
     */
    public static int opacityPercent(@Nullable String saved) {
        if (saved == null) return DEFAULT_OPACITY;
        String text = saved.trim();
        if (text.isEmpty() || text.length() > 4) return DEFAULT_OPACITY;
        try {
            return Math.max(MIN_OPACITY, Math.min(MAX_OPACITY, Integer.parseInt(text)));
        } catch (NumberFormatException notANumber) {
            return DEFAULT_OPACITY;
        }
    }

    /** Whether the bars bend light now: the switch on, the settings ready. */
    static boolean on() {
        return Utils.settingsReady() && Settings.LIQUID_GLASS_BARS.get();
    }

    /** Whether this Android can run the bend at all. */
    static boolean supported() {
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU;
    }

    /** Whether this is the rim rather than a bubble. */
    private final boolean rim;
    @Nullable private RenderNode node;
    @Nullable private RuntimeShader shader;
    private boolean broken;
    /** How many times the bend was asked to paint, and how many it painted. Read by tests. */
    int asked;
    int painted;

    /** The pill's and the top bar's rim. */
    public GlassRefraction() {
        this(true);
    }

    /** The rim, or with [rim] false a bubble. */
    public GlassRefraction(boolean rim) {
        this.rim = rim;
    }

    /** The bend's strength in percent: the Glass bend row's, or the standard for none saved. */
    int percent() {
        return bendPercent(Settings.GLASS_BEND.get());
    }

    /** The bend's opacity in percent: the Glass opacity row's, or the standard for none saved. */
    int opacity() {
        return opacityPercent(Settings.GLASS_OPACITY.get());
    }

    /** The rainbow rim's strength in percent: the Rainbow rim row's, or the standard for none saved. */
    int rainbow() {
        return rainbowPercent(Settings.GLASS_RAINBOW.get());
    }

    /**
     * Draws the bend over [box] ([radius] corners) into [canvas], sampling [backdrop], the frost's
     * blurred node drawn at [nodeLeft], [nodeTop] and [width] by [height] in the same coordinates.
     * The box is in the layer's own coordinates, where the backdrop's top left is (0, 0). Says
     * whether the bend drew.
     */
    public boolean paint(Canvas canvas, @Nullable RenderNode backdrop, float nodeLeft, float nodeTop,
            int width, int height, RectF box, float radius) {
        return paint(canvas, backdrop, nodeLeft, nodeTop, width, height, box, radius,
                Math.min(box.width(), box.height()));
    }

    /**
     * {@link #paint(Canvas, RenderNode, float, float, int, int, RectF, float)} with the rim's band
     * a share of half of [across] rather than of the box's shorter side, for a box that runs on
     * past the glass on its other edges.
     */
    public boolean paint(Canvas canvas, @Nullable RenderNode backdrop, float nodeLeft, float nodeTop,
            int width, int height, RectF box, float radius, float across) {
        return paint(canvas, backdrop, nodeLeft, nodeTop, width, height, box, radius, across, 1f);
    }

    /**
     * {@link #paint(Canvas, RenderNode, float, float, int, int, RectF, float, float)} at [alpha],
     * under 1 to lay the bend over the frost rather than replace it.
     */
    public boolean paint(Canvas canvas, @Nullable RenderNode backdrop, float nodeLeft, float nodeTop,
            int width, int height, RectF box, float radius, float across, float alpha) {
        asked++;
        if (broken || !supported() || backdrop == null || width <= 0 || height <= 0
                || !canvas.isHardwareAccelerated()) {
            return false;
        }
        float bend = scale(percent());
        if (rim && bend <= 0f) return false;
        try {
            RuntimeShader lens = shader;
            if (lens == null) {
                lens = new RuntimeShader(rim ? LENS_SHADER : SHADER);
                shader = lens;
            }
            RenderNode layer = node;
            if (layer == null) {
                layer = new RenderNode(rim ? "hushfacebook-glass-rim" : "hushfacebook-glass-lens");
                node = layer;
            }
            if (rim) {
                // Zalo lens: bevel band and max bend scale with the glass's
                // shorter side ([across]); the bend slider scales refraction,
                // dispersion and specular together.
                float rad = Math.max(0f, radius);
                float acrossF = Math.max(1f, across);
                lens.setFloatUniform("center",
                        (box.left + box.right) * 0.5f, (box.top + box.bottom) * 0.5f);
                lens.setFloatUniform("size",
                        (box.right - box.left) * 0.5f, (box.bottom - box.top) * 0.5f);
                lens.setFloatUniform("radius", rad, rad, rad, rad);
                lens.setFloatUniform("thickness", Math.max(2f, Math.min(48f, 0.3f * acrossF)));
                lens.setFloatUniform("refract_px", Math.min(160f, 0.7f * acrossF) * bend);
                lens.setFloatUniform("falloff", 2f);
                lens.setFloatUniform("dispersion",
                        0.30f * Math.min(bend, 1.5f) * rainbow() / 100f);
                lens.setFloatUniform("rimSoft", 0f);
                lens.setFloatUniform("satFactor", 1.35f);
                lens.setFloatUniform("adaptiveTint", 1f);
                lens.setFloatUniform("glassTint", 0f, 0f, 0f, 0f);
                lens.setFloatUniform("dimAmount", 0f);
                lens.setFloatUniform("tintColor", 1f, 1f, 1f, 0f);
                // Glass opacity is the glass body's solidity, not the layer's
                // alpha: at 0 the rim still bends and splits colour over a
                // fully clear interior.
                lens.setFloatUniform("solidity", opacity() / 100f);
                lens.setFloatUniform("specStrength", 0.6f * Math.min(bend, 1.5f));
                lens.setFloatUniform("lightDir", 0.866f, 0.5f);
                lens.setFloatUniform("rimBandMax", 8f);
                lens.setFloatUniform("refractDir", -1f);
                lens.setFloatUniform("press", 0f);
                lens.setFloatUniform("touchPos", 0f, 0f);
                lens.setFloatUniform("touchAmp", 0f);
                lens.setFloatUniform("sampleLo", 0f, 0f);
                lens.setFloatUniform("sampleHi", width, height);
            } else {
                lens.setFloatUniform("box", box.left, box.top, box.right, box.bottom);
                lens.setFloatUniform("radius", Math.max(0f, radius));
                lens.setFloatUniform("centre", centre(bend));
                lens.setFloatUniform("rim", rimBend(bend));
            }
            layer.setPosition(Math.round(nodeLeft), Math.round(nodeTop),
                    Math.round(nodeLeft) + width, Math.round(nodeTop) + height);
            layer.setAlpha(Math.max(0, Math.min(255,
                    Math.round(alpha * (rim ? 1f : opacity() / 100f) * 255))));
            layer.setRenderEffect(RenderEffect.createRuntimeShaderEffect(lens, "content"));
            Canvas recording = layer.beginRecording(width, height);
            try {
                recording.translate(-nodeLeft, -nodeTop);
                recording.drawRenderNode(backdrop);
            } finally {
                layer.endRecording();
            }
            canvas.drawRenderNode(layer);
            painted++;
            if (painted == 1) {
                Logger.printDebug(() -> "Liquid glass: bend painted ("
                        + (rim ? "rim" : "bubble") + ")");
            }
            return true;
        } catch (Throwable failure) {
            broken = true;
            Logger.printDebug(() -> "Liquid glass: the bend failed, the bars keep their frost");
            return false;
        }
    }

    /** Lets go of the bend's render node. */
    public void discard() {
        RenderNode layer = node;
        node = null;
        shader = null;
        if (layer != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) layer.discardDisplayList();
    }
}
