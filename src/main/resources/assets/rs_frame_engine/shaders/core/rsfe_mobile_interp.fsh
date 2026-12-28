#version 150

uniform sampler2D FramePrevious;
uniform sampler2D FrameCurrent;

layout(std140) uniform FrameConfig {
    vec4 SizeAlpha; // xy = output size, z = interpolation alpha, w = reserved
    vec4 Controls;  // x = scene-change threshold, y = smoothing strength, z = profile bias
};

in vec2 texCoord;
out vec4 fragColor;

void main() {
    vec2 uv = clamp(texCoord, vec2(0.0), vec2(1.0));
    vec3 previousColor = texture(FramePrevious, uv).rgb;
    vec3 currentColor = texture(FrameCurrent, uv).rgb;
    float alpha = clamp(SizeAlpha.z, 0.0, 1.0);

    // Low-cost temporal disagreement rejection. This is not optical flow or AI:
    // pixels with large color changes prefer the current frame to reduce trails.
    float difference = max(max(abs(previousColor.r - currentColor.r),
                               abs(previousColor.g - currentColor.g)),
                               abs(previousColor.b - currentColor.b));
    float threshold = max(0.02, Controls.x);
    float smoothing = clamp(Controls.y, 0.0, 1.0);
    float adaptiveAlpha = mix(alpha, 0.5, smoothing * 0.18);
    vec3 blended = mix(previousColor, currentColor, adaptiveAlpha);
    vec3 result = difference > threshold ? currentColor : blended;

    fragColor = vec4(result, 1.0);
}
