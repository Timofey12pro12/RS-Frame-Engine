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
    vec2 texel = 1.0 / max(SizeAlpha.xy, vec2(1.0));
    vec3 a = texture(FramePrevious, uv).rgb;
    vec3 b = texture(FrameCurrent, uv).rgb;

    // Detect local edges in the newest frame. Temporal blending is reduced
    // around moving/high-contrast boundaries to limit double contours.
    vec3 leftColor  = texture(FrameCurrent, clamp(uv - vec2(texel.x, 0.0), vec2(0.0), vec2(1.0))).rgb;
    vec3 rightColor = texture(FrameCurrent, clamp(uv + vec2(texel.x, 0.0), vec2(0.0), vec2(1.0))).rgb;
    vec3 upColor    = texture(FrameCurrent, clamp(uv - vec2(0.0, texel.y), vec2(0.0), vec2(1.0))).rgb;
    vec3 downColor  = texture(FrameCurrent, clamp(uv + vec2(0.0, texel.y), vec2(0.0), vec2(1.0))).rgb;
    float edge = max(max(abs(luma(leftColor) - luma(b)), abs(luma(rightColor) - luma(b))),
                     max(abs(luma(upColor) - luma(b)), abs(luma(downColor) - luma(b))));
    float edgeProtection = smoothstep(0.035, 0.18, edge);

    float disagreement = max(abs(luma(a)-luma(b)), max(abs((a.r-a.g)-(b.r-b.g)),abs((a.b-a.g)-(b.b-b.g))) * 0.5);
    float threshold = max(0.02, Controls.x);
    float amount = clamp(Controls.y, 0.0, 1.0);
    float alpha = mix(clamp(SizeAlpha.z, 0.0, 1.0), 0.5, amount * 0.18);
    alpha = mix(alpha, 1.0, edgeProtection * 0.72);
    vec3 temporal = disagreement > threshold ? b : mix(a, b, alpha);

    // Low-cost edge-aware 5-tap spatial smoothing. The selected 1.5x–4x
    // value controls sample radius; edge weights protect block boundaries.
    float radiusPx = clamp(Controls.w, 1.5, 4.0);
    vec2 offset = texel * radiusPx;
    float wL = exp(-abs(luma(leftColor) - luma(b)) * 12.0);
    float wR = exp(-abs(luma(rightColor) - luma(b)) * 12.0);
    float wU = exp(-abs(luma(upColor) - luma(b)) * 12.0);
    float wD = exp(-abs(luma(downColor) - luma(b)) * 12.0);
    vec3 nL = texture(FrameCurrent, clamp(uv - vec2(offset.x, 0.0), vec2(0.0), vec2(1.0))).rgb;
    vec3 nR = texture(FrameCurrent, clamp(uv + vec2(offset.x, 0.0), vec2(0.0), vec2(1.0))).rgb;
    vec3 nU = texture(FrameCurrent, clamp(uv - vec2(0.0, offset.y), vec2(0.0), vec2(1.0))).rgb;
    vec3 nD = texture(FrameCurrent, clamp(uv + vec2(0.0, offset.y), vec2(0.0), vec2(1.0))).rgb;
    vec3 filtered = (b + nL*wL + nR*wR + nU*wU + nD*wD) / (1.0 + wL + wR + wU + wD);
    float filterMix = amount * 0.12;
    vec3 color = mix(temporal, filtered, filterMix);
    fragColor = vec4(color, 1.0);
}