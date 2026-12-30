#version 150

uniform sampler2D FramePrevious;
uniform sampler2D FrameCurrent;

layout(std140) uniform FrameConfig {
    vec4 SizeAlpha;
    vec4 Controls;
};

in vec2 texCoord;
out vec4 fragColor;

float luma(vec3 c) {
    return dot(c, vec3(0.2126, 0.7152, 0.0722));
}

void main() {
    vec2 uv = clamp(texCoord, vec2(0.0), vec2(1.0));
    vec3 previous = texture(FramePrevious, uv).rgb;
    vec3 current = texture(FrameCurrent, uv).rgb;

    float amount = clamp(Controls.y, 0.0, 1.0);
    float alpha = clamp(SizeAlpha.z, 0.0, 1.0);
    // Color-only fallback: reject temporal blending where the pixel changed
    // substantially. This reduces double-image ghosting on moving entities,
    // shadows and disocclusion edges when motion vectors are unavailable.
    vec3 pixelDelta = abs(previous - current);
    float maxDelta = max(pixelDelta.r, max(pixelDelta.g, pixelDelta.b));
    float rejectStart = max(0.015, Controls.x * 0.375);
    float rejectFull = max(rejectStart + 0.025, Controls.x * 1.333);
    float motionConfidence = 1.0 - smoothstep(rejectStart, rejectFull, maxDelta);
    float safeAlpha = mix(1.0, alpha, motionConfidence);
    vec3 temporal = mix(previous, current, safeAlpha);

    // Optional edge-aware spatial smoothing. At 0% this branch performs no
    // neighbor fetches, keeping the generation pass to two texture reads.
    if (amount > 0.001) {
        vec2 texel = 1.0 / max(SizeAlpha.xy, vec2(1.0));
        float radiusPx = clamp(Controls.w, 1.5, 4.0);
        vec2 offset = texel * radiusPx;
        vec3 leftColor  = texture(FrameCurrent, clamp(uv - vec2(offset.x, 0.0), vec2(0.0), vec2(1.0))).rgb;
        vec3 rightColor = texture(FrameCurrent, clamp(uv + vec2(offset.x, 0.0), vec2(0.0), vec2(1.0))).rgb;
        vec3 upColor    = texture(FrameCurrent, clamp(uv - vec2(0.0, offset.y), vec2(0.0), vec2(1.0))).rgb;
        vec3 downColor  = texture(FrameCurrent, clamp(uv + vec2(0.0, offset.y), vec2(0.0), vec2(1.0))).rgb;

        float centerLuma = luma(current);
        float wL = exp(-abs(luma(leftColor) - centerLuma) * 12.0);
        float wR = exp(-abs(luma(rightColor) - centerLuma) * 12.0);
        float wU = exp(-abs(luma(upColor) - centerLuma) * 12.0);
        float wD = exp(-abs(luma(downColor) - centerLuma) * 12.0);
        vec3 filtered = (current + leftColor*wL + rightColor*wR + upColor*wU + downColor*wD)
                      / (1.0 + wL + wR + wU + wD);
        float filterMix = amount * 0.22 * motionConfidence;
        temporal = mix(temporal, filtered, filterMix);
    }

    fragColor = vec4(temporal, 1.0);
}
