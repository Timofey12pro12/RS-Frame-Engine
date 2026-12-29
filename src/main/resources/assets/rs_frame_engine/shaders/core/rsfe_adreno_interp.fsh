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
    float radiusPx = clamp(Controls.w, 1.5, 4.0);
    vec2 offset = texel * radiusPx;
    // Reuse the same four taps for edge detection and smoothing to keep
    // the mobile pass at ten texture reads total (six temporal/motion + four current-frame neighbors).
    vec3 leftColor  = texture(FrameCurrent, clamp(uv - vec2(offset.x, 0.0), vec2(0.0), vec2(1.0))).rgb;
    vec3 rightColor = texture(FrameCurrent, clamp(uv + vec2(offset.x, 0.0), vec2(0.0), vec2(1.0))).rgb;
    vec3 upColor    = texture(FrameCurrent, clamp(uv - vec2(0.0, offset.y), vec2(0.0), vec2(1.0))).rgb;
    vec3 downColor  = texture(FrameCurrent, clamp(uv + vec2(0.0, offset.y), vec2(0.0), vec2(1.0))).rgb;
    float edge = max(max(abs(luma(leftColor) - luma(b)), abs(luma(rightColor) - luma(b))),
                     max(abs(luma(upColor) - luma(b)), abs(luma(downColor) - luma(b))));
    float edgeProtection = smoothstep(0.035, 0.18, edge);

    // Five-point local correspondence search: compare the previous-frame
    // center and four one-pixel candidates with the current pixel. This is a
    // cheap local motion hint, not full optical flow; reject weak matches.
    vec2 motionStep = texel;
    vec3 prevLeft  = texture(FramePrevious, clamp(uv - vec2(motionStep.x, 0.0), vec2(0.0), vec2(1.0))).rgb;
    vec3 prevRight = texture(FramePrevious, clamp(uv + vec2(motionStep.x, 0.0), vec2(0.0), vec2(1.0))).rgb;
    vec3 prevUp    = texture(FramePrevious, clamp(uv - vec2(0.0, motionStep.y), vec2(0.0), vec2(1.0))).rgb;
    vec3 prevDown  = texture(FramePrevious, clamp(uv + vec2(0.0, motionStep.y), vec2(0.0), vec2(1.0))).rgb;
    float centerCost = length(a - b);
    float bestCost = centerCost;
    vec3 matchedPrevious = a;
    float candidateCost = length(prevLeft - b);
    if (candidateCost < bestCost) { bestCost = candidateCost; matchedPrevious = prevLeft; }
    candidateCost = length(prevRight - b);
    if (candidateCost < bestCost) { bestCost = candidateCost; matchedPrevious = prevRight; }
    candidateCost = length(prevUp - b);
    if (candidateCost < bestCost) { bestCost = candidateCost; matchedPrevious = prevUp; }
    candidateCost = length(prevDown - b);
    if (candidateCost < bestCost) { bestCost = candidateCost; matchedPrevious = prevDown; }
    float matchConfidence = clamp((centerCost - bestCost) * 3.0, 0.0, 0.65);
    matchConfidence *= (1.0 - edgeProtection * 0.8);
    vec3 motionCompensatedPrevious = mix(a, matchedPrevious, matchConfidence);

    float disagreement = max(abs(luma(a)-luma(b)), max(abs((a.r-a.g)-(b.r-b.g)),abs((a.b-a.g)-(b.b-b.g))) * 0.5);
    float threshold = max(0.02, Controls.x);
    float amount = clamp(Controls.y, 0.0, 1.0);
    float alpha = mix(clamp(SizeAlpha.z, 0.0, 1.0), 0.5, amount * 0.18);
    alpha = mix(alpha, 1.0, edgeProtection * 0.72);
    vec3 temporal = disagreement > threshold ? b : mix(motionCompensatedPrevious, b, alpha);

    // Low-cost edge-aware 5-tap spatial smoothing. The selected 1.5x–4x
    // value controls sample radius; edge weights protect block boundaries.
    float wL = exp(-abs(luma(leftColor) - luma(b)) * 12.0);
    float wR = exp(-abs(luma(rightColor) - luma(b)) * 12.0);
    float wU = exp(-abs(luma(upColor) - luma(b)) * 12.0);
    float wD = exp(-abs(luma(downColor) - luma(b)) * 12.0);
    vec3 filtered = (b + leftColor*wL + rightColor*wR + upColor*wU + downColor*wD)
                  / (1.0 + wL + wR + wU + wD);
    float filterMix = amount * 0.12;
    vec3 color = mix(temporal, filtered, filterMix);
    fragColor = vec4(color, 1.0);
}