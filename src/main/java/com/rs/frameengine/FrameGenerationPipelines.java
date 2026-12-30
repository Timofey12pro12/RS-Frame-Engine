package com.rs.frameengine;

import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.platform.DepthTestFunction;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.mojang.blaze3d.shaders.UniformType;
import net.minecraft.resources.Identifier;

/**
 * Mobile-oriented GPU interpolation variants.
 * These are shader variants over Minecraft's active GL backend, not native
 * vendor APIs or neural accelerators.
 */
public final class FrameGenerationPipelines {
    private static final Identifier SCREEN_QUAD = id("core/rsfe_screenquad");
    private static final Identifier MOBILE_FRAGMENT = id("core/rsfe_mobile_interp");
    private static final Identifier HELIO_FRAGMENT = id("core/rsfe_helio_interp");
    private static final Identifier ADRENO_FRAGMENT = id("core/rsfe_adreno_interp");
    private static final Identifier RIFE_FRAGMENT = id("core/rsfe_rife_present");

    public static final RenderPipeline MOBILE_INTERPOLATION = build(
            "pipeline/mobile_frame_interpolation", MOBILE_FRAGMENT);
    public static final RenderPipeline HELIO_MALI_INTERPOLATION = build(
            "pipeline/helio_mali_interpolation", HELIO_FRAGMENT);
    public static final RenderPipeline ADRENO_INTERPOLATION = build(
            "pipeline/adreno_interpolation", ADRENO_FRAGMENT);
    public static final RenderPipeline RIFE_PRESENTATION = buildRife();

    private FrameGenerationPipelines() {}

    /**
     * Selects a compiled variant. AUTO falls back to the other compiled shader
     * when renderer identification is unavailable or one driver rejects a variant.
     * Explicit profiles remain strict so a manual choice is never silently ignored.
     */
    public static RenderPipeline forCurrentProfile(boolean helioReady, boolean adrenoReady) {
        return switch (EngineConfig.getRenderProfile()) {
            case HELIO_MALI -> helioReady ? HELIO_MALI_INTERPOLATION : null;
            case ADRENO -> adrenoReady ? ADRENO_INTERPOLATION : null;
            case AUTO -> {
                if ("HELIO_MALI".equals(RendererProbe.getGpuFamily())) {
                    yield helioReady ? HELIO_MALI_INTERPOLATION
                            : adrenoReady ? ADRENO_INTERPOLATION : null;
                }
                if ("SNAPDRAGON_ADRENO".equals(RendererProbe.getGpuFamily())) {
                    yield adrenoReady ? ADRENO_INTERPOLATION
                            : helioReady ? HELIO_MALI_INTERPOLATION : null;
                }
                yield helioReady ? HELIO_MALI_INTERPOLATION
                        : adrenoReady ? ADRENO_INTERPOLATION : null;
            }
        };
    }

    private static RenderPipeline buildRife() {
        return RenderPipeline.builder()
                .withLocation(id("pipeline/rife_presentation"))
                .withVertexShader(SCREEN_QUAD)
                .withFragmentShader(RIFE_FRAGMENT)
                .withSampler("RifeFrame")
                .withUniform("RifeFrameConfig", UniformType.UNIFORM_BUFFER)
                .withColorWrite(true, true)
                .withDepthTestFunction(DepthTestFunction.NO_DEPTH_TEST)
                .withDepthWrite(false)
                .withVertexFormat(DefaultVertexFormat.EMPTY, VertexFormat.Mode.TRIANGLES)
                .withCull(false)
                .build();
    }

    private static RenderPipeline build(String name, Identifier fragment) {
        return RenderPipeline.builder()
                .withLocation(id(name))
                .withVertexShader(SCREEN_QUAD)
                .withFragmentShader(fragment)
                .withSampler("FramePrevious")
                .withSampler("FrameCurrent")
                .withUniform("FrameConfig", UniformType.UNIFORM_BUFFER)
                .withColorWrite(true, true)
                .withDepthTestFunction(DepthTestFunction.NO_DEPTH_TEST)
                .withDepthWrite(false)
                .withVertexFormat(DefaultVertexFormat.EMPTY, VertexFormat.Mode.TRIANGLES)
                .withCull(false)
                .build();
    }

    private static Identifier id(String path) {
        return Identifier.fromNamespaceAndPath(RSFrameEngineClient.MOD_ID, path);
    }
}
