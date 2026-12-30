#version 320 es
precision highp float;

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

    // Motion-adaptive coarse-to-fine search. The Java controller estimates a
    // conservative screen-space radius from player displacement and camera turn.
    // Four coarse probes find larger shifts; four local probes refine the match.
    // This spends roughly the same worst-case search budget as the old forward +
    // reverse checks, but uses it to follow fast movement instead of rechecking
    // the same tiny neighborhood in the opposite direction.
    float bestError = matchError(previous, current);
    float secondBestError = 1.0e6;
    vec2 bestOffset = vec2(0.0);
    vec2 texel = 1.0 / max(SizeAlpha.xy, vec2(1.0));
    if (bestError > rejectStart) {
        float coarseRadius = clamp(Controls.z, 4.0, 32.0);
        vec2 coarseX = vec2(texel.x * coarseRadius, 0.0);
        vec2 coarseY = vec2(0.0, texel.y * coarseRadius);

        vec3 candidate = texture(FramePrevious, clamp(uv - coarseX, vec2(0.0), vec2(1.0))).rgb;
        float candidateError = matchError(candidate, current);
        if (candidateError < bestError) {
            secondBestError = bestError;
            bestError = candidateError;
            bestOffset = -coarseX;
        } else secondBestError = min(secondBestError, candidateError);

        candidate = texture(FramePrevious, clamp(uv + coarseX, vec2(0.0), vec2(1.0))).rgb;
        candidateError = matchError(candidate, current);
        if (candidateError < bestError) {
            secondBestError = bestError;
            bestError = candidateError;
            bestOffset = coarseX;
        } else secondBestError = min(secondBestError, candidateError);

        candidate = texture(FramePrevious, clamp(uv - coarseY, vec2(0.0), vec2(1.0))).rgb;
        candidateError = matchError(candidate, current);
        if (candidateError < bestError) {
            secondBestError = bestError;
            bestError = candidateError;
            bestOffset = -coarseY;
        } else secondBestError = min(secondBestError, candidateError);

        candidate = texture(FramePrevious, clamp(uv + coarseY, vec2(0.0), vec2(1.0))).rgb;
        candidateError = matchError(candidate, current);
        if (candidateError < bestError) {
            secondBestError = bestError;
            bestError = candidateError;
            bestOffset = coarseY;
        } else secondBestError = min(secondBestError, candidateError);

        float fineRadius = clamp(Controls.w * 0.5, 0.75, 2.0);
        vec2 fineX = vec2(texel.x * fineRadius, 0.0);
        vec2 fineY = vec2(0.0, texel.y * fineRadius);
        vec2 coarseOffset = bestOffset;

        candidate = texture(FramePrevious, clamp(uv + coarseOffset - fineX, vec2(0.0), vec2(1.0))).rgb;
        candidateError = matchError(candidate, current);
        if (candidateError < bestError) {
            secondBestError = bestError;
            bestError = candidateError;
            bestOffset = coarseOffset - fineX;
        } else secondBestError = min(secondBestError, candidateError);

        candidate = texture(FramePrevious, clamp(uv + coarseOffset + fineX, vec2(0.0), vec2(1.0))).rgb;
        candidateError = matchError(candidate, current);
        if (candidateError < bestError) {
            secondBestError = bestError;
            bestError = candidateError;
            bestOffset = coarseOffset + fineX;
        } else secondBestError = min(secondBestError, candidateError);

        candidate = texture(FramePrevious, clamp(uv + coarseOffset - fineY, vec2(0.0), vec2(1.0))).rgb;
        candidateError = matchError(candidate, current);
        if (candidateError < bestError) {
            secondBestError = bestError;
            bestError = candidateError;
            bestOffset = coarseOffset - fineY;
        } else secondBestError = min(secondBestError, candidateError);

        candidate = texture(FramePrevious, clamp(uv + coarseOffset + fineY, vec2(0.0), vec2(1.0))).rgb;
        candidateError = matchError(candidate, current);
        if (candidateError < bestError) {
            secondBestError = bestError;
            bestError = candidateError;
            bestOffset = coarseOffset + fineY;
        } else secondBestError = min(secondBestError, candidateError);
    }

    float matchConfidence = 1.0 - smoothstep(rejectStart, rejectFull, bestError);
    float hasDisplacement = step(0.000001, dot(bestOffset, bestOffset));
    float uniqueness = mix(1.0, smoothstep(0.004, 0.035, secondBestError - bestError), hasDisplacement);
    float motionConfidence = clamp(matchConfidence * uniqueness, 0.0, 1.0);

    vec2 motionOffset = bestOffset * motionConfidence;
    // Symmetric temporal warping. When correspondence is unreliable, use the
    // temporally nearer real frame instead of blending two unrelated objects.
    vec2 previousUv = clamp(uv + motionOffset * alpha, vec2(0.0), vec2(1.0));
    vec2 currentUv = clamp(uv - motionOffset * (1.0 - alpha), vec2(0.0), vec2(1.0));
    // With no accepted displacement, the warped UVs equal uv exactly.
    // Reuse the center samples instead of issuing two duplicate texture reads.
    vec3 warpedPrevious = previous;
    vec3 warpedCurrent = current;
    if (dot(bestOffset, bestOffset) > 0.0 && motionConfidence > 0.0) {
        warpedPrevious = texture(FramePrevious, previousUv).rgb;
        warpedCurrent = texture(FrameCurrent, currentUv).rgb;
    }
    vec3 warpedBlend = mix(warpedPrevious, warpedCurrent, alpha);
    // If correspondence is uncertain (large motion, fast camera turns, or
    // disocclusion), keep producing a genuine in-between image with temporal
    // blending instead of holding the nearer source frame. This trades some
    // ghosting for continuous motion and avoids a slideshow-like duplicate slot.
    vec3 temporalBlend = mix(previous, current, alpha);
    vec3 temporal = mix(temporalBlend, warpedBlend, motionConfidence);

    // Run the optional spatial filter only when its result can affect this pixel.
    // Linear edge weights avoid four expensive exp() evaluations on mobile GPUs.
    if (amount > 0.001 && motionConfidence > 0.15) {
        vec2 texel = 1.0 / max(SizeAlpha.xy, vec2(1.0));
        // Use the dominant axis of the selected multi-pixel motion estimate.
        vec2 shiftPixels = abs(bestOffset / max(texel, vec2(1.0e-6)));
        float pixelShift = max(shiftPixels.x, shiftPixels.y);
        float staticConfidence = 1.0 - smoothstep(0.25, 1.5, pixelShift);
        float filterMix = amount * 0.18 * motionConfidence * staticConfidence;
        if (filterMix > 0.001) {
            float radiusPx = clamp(Controls.w, 1.5, 4.0);
            vec2 offset = texel * radiusPx;
            vec3 leftColor  = texture(FrameCurrent, clamp(uv - vec2(offset.x, 0.0), vec2(0.0), vec2(1.0))).rgb;
            vec3 rightColor = texture(FrameCurrent, clamp(uv + vec2(offset.x, 0.0), vec2(0.0), vec2(1.0))).rgb;
            vec3 upColor    = texture(FrameCurrent, clamp(uv - vec2(0.0, offset.y), vec2(0.0), vec2(1.0))).rgb;
            vec3 downColor  = texture(FrameCurrent, clamp(uv + vec2(0.0, offset.y), vec2(0.0), vec2(1.0))).rgb;

            float centerLuma = luma(current);
            float wL = max(0.0, 1.0 - abs(luma(leftColor) - centerLuma) * 8.0);
            float wR = max(0.0, 1.0 - abs(luma(rightColor) - centerLuma) * 8.0);
            float wU = max(0.0, 1.0 - abs(luma(upColor) - centerLuma) * 8.0);
            float wD = max(0.0, 1.0 - abs(luma(downColor) - centerLuma) * 8.0);
            vec3 filtered = (current + leftColor*wL + rightColor*wR + upColor*wU + downColor*wD)
                          / (1.0 + wL + wR + wU + wD);
            temporal = mix(temporal, filtered, filterMix);
        }
    }

    fragColor = vec4(temporal, 1.0);
}
