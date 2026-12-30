#version 320 es
precision highp float;

uniform sampler2D RifeFrame;

layout(std140) uniform RifeFrameConfig {
    vec4 CropRect;
};

in vec2 texCoord;
out vec4 fragColor;

void main() {
    // RIFE output bytes are top-left-origin. The first uploaded row maps
    // to texture V=0, so the top of the screen samples CropRect.y and the
    // bottom samples CropRect.w.
    vec2 uv = vec2(
        mix(CropRect.x, CropRect.z, texCoord.x),
        mix(CropRect.w, CropRect.y, texCoord.y)
    );
    fragColor = texture(RifeFrame, clamp(uv, vec2(0.0), vec2(1.0)));
}
