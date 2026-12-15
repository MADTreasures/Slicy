package io.github.madtreasures.slicy.gl

/** GLSL ES 3.00 sources. The attribute locations are fixed: 0 position, 1 kind of line, 2 filament. */
internal object Shaders {
    /** Solid triangles with a light at the viewer. No normals are stored: they come from the triangle itself. */
    const val MESH_VERTEX = """#version 300 es
uniform mat4 u_mvp;
uniform mat4 u_mv;
layout(location = 0) in vec3 a_pos;
out vec3 v_view;
void main() {
    vec4 p = vec4(a_pos, 1.0);
    v_view = (u_mv * p).xyz;
    gl_Position = u_mvp * p;
}
"""

    const val MESH_FRAGMENT = """#version 300 es
precision highp float;
uniform vec4 u_color;
in vec3 v_view;
out vec4 o_color;
void main() {
    vec3 c = cross(dFdx(v_view), dFdy(v_view));
    float len = length(c);
    vec3 n = len > 0.0 ? c / len : vec3(0.0, 0.0, 1.0);
    if (n.z < 0.0) n = -n;
    float diffuse = max(dot(n, normalize(vec3(0.35, 0.45, 0.82))), 0.0);
    vec3 shaded = u_color.rgb * (0.38 + 0.52 * diffuse + 0.10 * n.z);
    o_color = vec4(shaded, u_color.a);
}
"""

    /** One colour, no light: the plate, its grid and outlines. */
    const val FLAT_VERTEX = """#version 300 es
uniform mat4 u_mvp;
layout(location = 0) in vec3 a_pos;
void main() {
    gl_Position = u_mvp * vec4(a_pos, 1.0);
}
"""

    const val FLAT_FRAGMENT = """#version 300 es
precision mediump float;
uniform vec4 u_color;
out vec4 o_color;
void main() {
    o_color = u_color;
}
"""

    /**
     * Tool paths as lines. u_colors holds the colours of the kinds of line in entries 0..31 and
     * those of the filaments in 32..63; a colour with alpha 0 hides its lines.
     */
    const val PATH_VERTEX = """#version 300 es
uniform mat4 u_mvp;
uniform vec4 u_colors[64];
uniform float u_by_filament;
uniform float u_z_scale;
layout(location = 0) in vec3 a_pos;
layout(location = 1) in float a_role;
layout(location = 2) in float a_filament;
out vec4 v_color;
void main() {
    int role = clamp(int(a_role + 0.5), 0, 31);
    int filament = clamp(int(a_filament + 0.5), 0, 31);
    vec4 by_role = u_colors[role];
    vec3 rgb = u_by_filament > 0.5 ? u_colors[32 + filament].rgb : by_role.rgb;
    float shade = 0.72 + 0.28 * clamp(a_pos.z * u_z_scale, 0.0, 1.0);
    v_color = vec4(rgb * shade, by_role.a);
    gl_Position = u_mvp * vec4(a_pos, 1.0);
}
"""

    const val PATH_FRAGMENT = """#version 300 es
precision mediump float;
in vec4 v_color;
out vec4 o_color;
void main() {
    if (v_color.a < 0.5) discard;
    o_color = vec4(v_color.rgb, 1.0);
}
"""
}
