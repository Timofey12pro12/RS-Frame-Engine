#version 150

uniform sampler2D FramePrevious;
uniform sampler2D FrameCurrent;

layout(std140) uniform FrameConfig {
    vec4 SizeAlpha; // xy = output size, z = interpolation alpha, w = reserved
    vec4 Controls;  // reserved for future artifact controls
};

in vec2 texCoord;
out vec4 fragColor;

void main() {
    vec2 uv = clamp(texCoord, vec2(0.0), vec2(1.0));
    vec3 previousColor = texture(FramePrevious, uv).rgb;
    vec3 currentColor = texture(FrameCurrent, uv).rgb;
    float alpha = clamp(SizeAlpha.z, 0.0, 1.0);

    // Low-cost MobileGL path: two texture samples and one blend.
    // This is color interpolation, not optical flow; moving objects can show ghosting.
    fragColor = vec4(mix(previousColor, currentColor, alpha), 1.0);
}
