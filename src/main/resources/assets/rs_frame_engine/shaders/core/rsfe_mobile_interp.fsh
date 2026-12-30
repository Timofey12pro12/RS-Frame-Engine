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

void main() {
    vec2 uv = clamp(texCoord, vec2(0.0), vec2(1.0));
    vec3 previousColor = texture(FramePrevious, uv).rgb;
    vec3 currentColor = texture(FrameCurrent, uv).rgb;
    float alpha = clamp(SizeAlpha.z, 0.0, 1.0);

    // Lightweight baseline: two texture reads and one temporal blend.
    // No motion search, neighborhood scan, or confidence rejection.
    fragColor = vec4(mix(previousColor, currentColor, alpha), 1.0);
}
