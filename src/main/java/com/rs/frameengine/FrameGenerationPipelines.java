package com.rs.frameengine;

import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.platform.DepthTestFunction;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.mojang.blaze3d.shaders.UniformType;
import net.minecraft.resources.Identifier;

/**
 * GPU pipelines used by the in-engine frame-generation path.
 *
 * The mobile pipeline intentionally uses only two RGBA color inputs. It does
 * not require depth textures, CPU readback, JNI, or renderer-specific EGL APIs.
 * Resource allocation, pipeline precompilation and invocation are owned by
 * the render-thread controller, not this declaration.
 */
public final class FrameGenerationPipelines {
    private static final Identifier SCREEN_QUAD = id("core/rsfe_screenquad");
    private static final Identifier MOBILE_INTERPOLATION_FRAGMENT = id("core/rsfe_mobile_interp");

    public static final RenderPipeline MOBILE_INTERPOLATION = RenderPipeline.builder()
            .withLocation(id("pipeline/mobile_frame_interpolation"))
            .withVertexShader(SCREEN_QUAD)
            .withFragmentShader(MOBILE_INTERPOLATION_FRAGMENT)
            .withSampler("FramePrevious")
            .withSampler("FrameCurrent")
            .withUniform("FrameConfig", UniformType.UNIFORM_BUFFER)
            .withColorWrite(true, true)
            .withDepthTestFunction(DepthTestFunction.NO_DEPTH_TEST)
            .withDepthWrite(false)
            .withVertexFormat(DefaultVertexFormat.EMPTY, VertexFormat.Mode.TRIANGLES)
            .withCull(false)
            .build();

    private FrameGenerationPipelines() {
    }

    private static Identifier id(String path) {
        return Identifier.fromNamespaceAndPath(RSFrameEngineClient.MOD_ID, path);
    }
}
