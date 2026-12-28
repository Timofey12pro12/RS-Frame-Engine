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
    private static final Identifier HELIO_FRAGMENT = id("core/rsfe_helio_interp");
    private static final Identifier ADRENO_FRAGMENT = id("core/rsfe_adreno_interp");

    public static final RenderPipeline HELIO_MALI_INTERPOLATION = build(
            "pipeline/helio_mali_interpolation", HELIO_FRAGMENT);
    public static final RenderPipeline ADRENO_INTERPOLATION = build(
            "pipeline/adreno_interpolation", ADRENO_FRAGMENT);

    private FrameGenerationPipelines() {}

    public static RenderPipeline forCurrentProfile() {
        return switch (EngineConfig.getRenderProfile()) {
            case HELIO_MALI -> HELIO_MALI_INTERPOLATION;
            case ADRENO -> ADRENO_INTERPOLATION;
            case AUTO -> "HELIO_MALI".equals(RendererProbe.getGpuFamily())
                    ? HELIO_MALI_INTERPOLATION : ADRENO_INTERPOLATION;
        };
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
