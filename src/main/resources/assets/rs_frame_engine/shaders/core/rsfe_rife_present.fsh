#version 150

uniform sampler2D RifeFrame;

layout(std140) uniform RifeFrameConfig {
    vec4 CropRect;
    vec4 Controls;
};

in vec2 texCoord;
out vec4 fragColor;

void main() {
    // RIFE output bytes are top-left-origin. The GPU texture upload stores
    // the first source row at the lower texture edge, so invert V while
    // mapping the aspect-fit content rectangle back to the full viewport.
    vec2 uv = vec2(
        mix(CropRect.x, CropRect.z, texCoord.x),
        mix(1.0 - CropRect.w, 1.0 - CropRect.y, texCoord.y)
    );
    fragColor = texture(RifeFrame, clamp(uv, vec2(0.0), vec2(1.0)));
}
