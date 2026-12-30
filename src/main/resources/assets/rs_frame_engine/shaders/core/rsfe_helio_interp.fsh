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

float matchError(vec3 a, vec3 b) {
    vec3 delta = abs(a - b);
    float channelError = max(delta.r, max(delta.g, delta.b));
    return max(channelError, abs(luma(a) - luma(b)) * 0.75);
}

void main() {
    vec2 uv = clamp(texCoord, vec2(0.0), vec2(1.0));
    vec3 previous = texture(FramePrevious, uv).rgb;
    vec3 current = texture(FrameCurrent, uv).rgb;

    float amount = clamp(Controls.y, 0.0, 1.0);
    float alpha = clamp(SizeAlpha.z, 0.0, 1.0);
    float rejectStart = max(0.015, Controls.x * 0.375);
    float rejectFull = max(rejectStart + 0.025, Controls.x * 1.333);

    // Five-point local correspondence search (center + four cardinal neighbors).
    // It estimates only small image-space motion; it is not dense optical flow.
    float bestError = matchError(previous, current);
    vec2 bestOffset = vec2(0.0);
    if (bestError > rejectStart) {
        vec2 texel = 1.0 / max(SizeAlpha.xy, vec2(1.0));
        float searchRadius = clamp(Controls.w * 0.5, 0.75, 2.0);
        vec2 stepX = vec2(texel.x * searchRadius, 0.0);
        vec2 stepY = vec2(0.0, texel.y * searchRadius);

        vec3 candidate = texture(FramePrevious, clamp(uv - stepX, vec2(0.0), vec2(1.0))).rgb;
        float candidateError = matchError(candidate, current);
        if (candidateError < bestError) {
            bestError = candidateError;
            bestOffset = -stepX;
        }

        candidate = texture(FramePrevious, clamp(uv + stepX, vec2(0.0), vec2(1.0))).rgb;
        candidateError = matchError(candidate, current);
        if (candidateError < bestError) {
            bestError = candidateError;
            bestOffset = stepX;
        }

        candidate = texture(FramePrevious, clamp(uv - stepY, vec2(0.0), vec2(1.0))).rgb;
        candidateError = matchError(candidate, current);
        if (candidateError < bestError) {
            bestError = candidateError;
            bestOffset = -stepY;
        }

        candidate = texture(FramePrevious, clamp(uv + stepY, vec2(0.0), vec2(1.0))).rgb;
        candidateError = matchError(candidate, current);
        if (candidateError < bestError) {
            bestError = candidateError;
            bestOffset = stepY;
        }
    }

    float motionConfidence = 1.0 - smoothstep(rejectStart, rejectFull, bestError);
    vec2 motionOffset = bestOffset * motionConfidence;
    // Symmetric temporal warping: move each source toward the requested time.
    // Confidence fades the vector to zero when the local match is unreliable.
    vec2 previousUv = clamp(uv + motionOffset * alpha, vec2(0.0), vec2(1.0));
    vec2 currentUv = clamp(uv - motionOffset * (1.0 - alpha), vec2(0.0), vec2(1.0));
    vec3 warpedPrevious = texture(FramePrevious, previousUv).rgb;
    vec3 warpedCurrent = texture(FrameCurrent, currentUv).rgb;
    float safeAlpha = mix(1.0, alpha, motionConfidence);
    vec3 temporal = mix(warpedPrevious, warpedCurrent, safeAlpha);

    // Optional edge-aware smoothing is biased toward static/reliable pixels.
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
        float staticConfidence = 1.0 - smoothstep(0.25, 1.5, length(bestOffset / max(texel, vec2(1.0e-6))));
        float filterMix = amount * 0.18 * motionConfidence * staticConfidence;
        temporal = mix(temporal, filtered, filterMix);
    }

    fragColor = vec4(temporal, 1.0);
}
