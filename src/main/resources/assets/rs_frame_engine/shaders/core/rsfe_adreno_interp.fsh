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

    // Slightly richer disagreement estimate for Adreno-class profiles:
    // luminance catches brightness changes; chroma catches color shifts.
    float lumaA = dot(a, vec3(0.2126, 0.7152, 0.0722));
    float lumaB = dot(b, vec3(0.2126, 0.7152, 0.0722));
    float lumaDelta = abs(lumaA - lumaB);
    float chromaDelta = max(abs((a.r - a.g) - (b.r - b.g)),
                            abs((a.b - a.g) - (b.b - b.g)));
    float disagreement = max(lumaDelta, chromaDelta * 0.5);

    float threshold = max(0.02, Controls.x);
    float amount = clamp(Controls.y, 0.0, 1.0);
    float alpha = mix(clamp(SizeAlpha.z, 0.0, 1.0), 0.5, amount * 0.18);
    vec3 color = disagreement > threshold ? b : mix(a, b, alpha);
    fragColor = vec4(color, 1.0);
}
