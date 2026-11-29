#version 150

in vec4 Position;

uniform mat4 ProjMat;
uniform vec2 OutSize;

out vec2 texCoord;

void main() {
    // ⚠ 不能用 `gl_Position = ProjMat * Position`：
    // PostPass 喂进来的顶点是 (x, y, **500.0**, 1.0)（见 PostPass.process 的 addVertex），
    // 而 ProjMat 是 Matrix4f().setOrtho(0, w, 0, h, 0.1, 1000) ——
    // z=500 经它变换后 z_ndc ≈ -2.0，整个四边形被**近平面裁掉**，一个像素都画不出来。
    // 原版 screenquad.vsh 因此丢掉 z、写死 0.2（落在 NDC 内）。这里逐字对齐原版。
    vec4 outPos = ProjMat * vec4(Position.xy, 0.0, 1.0);
    gl_Position = vec4(outPos.xy, 0.2, 1.0);
    texCoord = Position.xy / OutSize;
}
