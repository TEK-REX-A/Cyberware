#version 150

in vec4 Position;

uniform mat4 ProjMat;
uniform vec2 OutSize;

out vec2 texCoord;

void main() {
    texCoord = Position.xy / OutSize;
    gl_Position = ProjMat * Position;
}
