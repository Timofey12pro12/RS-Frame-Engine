#version 150

uniform sampler2D FramePrevious;
uniform sampler2D FrameCurrent;
layout(std140) uniform FrameConfig {
    vec4 SizeAlpha; // xy = output size, z = interpolation alpha, w = cut threshold
    vec4 Controls;  // x = artifact guard
};

in vec2 texCoord;
out vec4 fragColor;

float luminance(vec3 c) {
    return dot(c, vec3(0.2126, 0.7152, 0.0722));
}

void main() {
    vec2 uv = clamp(texCoord, vec2(0.0), vec2(1.0));
    vec3 previousColor = texture(FramePrevious, uv).rgb;
    vec3 currentColor = texture(FrameCurrent, uv).rgb;

    float alpha = clamp(SizeAlpha.z, 0.0, 1.0);
    float lumaDelta = abs(luminance(previousColor) - luminance(currentColor));
    float chromaDelta = length(previousColor - currentColor) * 0.577350269;

    // A hard scene cut or a large local disagreement should not be double-exposed.
    // Keep the nearer real endpoint in those regions.
    float disagreement = max(lumaDelta, chromaDelta);
    if (disagreement >= max(SizeAlpha.w, 0.001)) {
        vec3 endpoint = alpha < 0.5 ? previousColor : currentColor;
        fragColor = vec4(endpoint, 1.0);
        return;
    }

    vec2 texel = 1.0 / max(SizeAlpha.xy, vec2(1.0));
    vec3 lo = currentColor;
    vec3 hi = currentColor;
    for (int y = -1; y <= 1; y++) {
        for (int x = -1; x <= 1; x++) {
            vec2 sampleUv = clamp(uv + vec2(float(x), float(y)) * texel,
                                  vec2(0.0), vec2(1.0));
            vec3 sampleColor = texture(FrameCurrent, sampleUv).rgb;
            lo = min(lo, sampleColor);
            hi = max(hi, sampleColor);
        }
    }

    vec3 blended = mix(previousColor, currentColor, alpha);
    float guard = clamp(Controls.x, 0.0, 1.0);
    blended = clamp(blended, mix(lo, (lo + hi) * 0.5, guard * 0.35),
                    mix(hi, (lo + hi) * 0.5, guard * 0.35));
    fragColor = vec4(blended, 1.0);
}
