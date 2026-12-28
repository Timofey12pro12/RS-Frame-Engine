#version 150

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
    vec3 a = texture(FramePrevious, uv).rgb;
    vec3 b = texture(FrameCurrent, uv).rgb;
    float delta = max(max(abs(a.r - b.r), abs(a.g - b.g)), abs(a.b - b.b));
    float threshold = max(0.02, Controls.x);
    float amount = clamp(Controls.y, 0.0, 1.0);
    float alpha = mix(clamp(SizeAlpha.z, 0.0, 1.0), 0.5, amount * 0.18);
    vec3 color = delta > threshold ? b : mix(a, b, alpha);
    fragColor = vec4(color, 1.0);
}
