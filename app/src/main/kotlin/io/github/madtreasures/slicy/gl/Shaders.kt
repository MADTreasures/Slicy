package io.github.madtreasures.slicy.gl

/**
 * GLSL ES 3.00 sources. Attribute locations are fixed in the sources. Lengths that are given in
 * "dp" are multiplied with u_scale (pixels per dp), so that lines are as wide on every screen.
 *
 * Derivatives (dFdx, fwidth) are taken before any "discard": behind one they are undefined.
 * The base of pow() is kept in 0..1 with clamp(): 1.0 minus the dot product of two unit vectors
 * can come out a hair below zero, and pow() of a negative number is undefined (NaN on some GPUs).
 */
internal object Shaders {
    /** The light of the app, for the fragment shaders: cyan on the left of the picture, purple on the right. */
    private const val NEON = """
const vec3 CYAN = vec3(0.122, 0.898, 0.941);
const vec3 BLUE = vec3(0.239, 0.482, 1.0);
const vec3 PURPLE = vec3(0.608, 0.302, 1.0);
vec3 neon(float t) {
    t = clamp(t, 0.0, 1.0);
    return t < 0.5 ? mix(CYAN, BLUE, t * 2.0) : mix(BLUE, PURPLE, t * 2.0 - 1.0);
}
"""

    // --- bodies ---------------------------------------------------------------------------------

    /** Triangles of a body. No normals are stored: they come from the triangle itself. */
    const val BODY_VERTEX = """#version 300 es
uniform mat4 u_mvp;
uniform mat4 u_mv;
uniform mat4 u_model;
layout(location = 0) in vec3 a_pos;
out vec3 v_view;
out vec3 v_world;
void main() {
    vec4 p = vec4(a_pos, 1.0);
    v_view = (u_mv * p).xyz;
    v_world = (u_model * p).xyz;
    gl_Position = u_mvp * p;
}
"""

    /**
     * An object on the plate in the colour of its filament: a light from the upper left and the
     * front, a dim one from the right, and the cyan and purple of the app along its rims.
     */
    const val MESH_FRAGMENT = """#version 300 es
precision highp float;
$NEON
uniform vec4 u_color;
uniform vec3 u_up;      // "up from the plate" as the viewer sees it
uniform float u_glow;   // 1 for the selected object
in vec3 v_view;
in vec3 v_world;
out vec4 o_color;
void main() {
    vec3 c = cross(dFdx(v_view), dFdy(v_view));
    float len = length(c);
    vec3 n = len > 0.0 ? c / len : vec3(0.0, 0.0, 1.0);
    vec3 v = normalize(-v_view);
    if (dot(n, v) < 0.0) n = -n;
    // The key light comes from the front as well: the plate is seen from above, and a light from high
    // above would leave the sides that face the viewer too dark to show the colour of the filament.
    vec3 key_from = normalize(vec3(-0.45, 0.25, 0.86));
    float up = dot(n, u_up);
    float key = max(dot(n, key_from), 0.0);
    float fill = max(dot(n, normalize(vec3(0.75, 0.10, 0.45))), 0.0);
    float rim = pow(clamp(1.0 - dot(n, v), 0.0, 1.0), 3.0);
    vec3 lit = u_color.rgb * (0.33 + 0.14 * up + 0.52 * key + 0.14 * fill);
    lit += mix(CYAN, PURPLE, clamp(n.x * 0.5 + 0.5, 0.0, 1.0)) * rim * 0.28;
    lit += vec3(1.0) * pow(max(dot(n, normalize(key_from + v)), 0.0), 40.0) * 0.10;
    // where an object stands on the plate it is a little darker
    lit *= mix(0.74, 1.0, smoothstep(0.0, 7.0, v_world.z));
    lit += CYAN * u_glow * (0.05 + 0.22 * rim);
    o_color = vec4(lit, u_color.a);
}
"""

    /**
     * A body of a print job, cut at the height up to which it is printed. Below: solid, in the
     * colour of its filament, with layer lines; the layer in work glows. Above: transparent, with
     * wires of light around it. Drawn once for each.
     */
    const val JOB_FRAGMENT = """#version 300 es
precision highp float;
$NEON
uniform int u_part;         // 0: what is printed, 1: what is still to come
uniform float u_progress;   // the height (mm) up to which the job is printed
uniform float u_from;       // the height (mm) at which the layer in work begins
uniform float u_line;       // how strongly the layer in work glows (0..1)
uniform float u_layer;      // distance of the layer lines (mm)
uniform vec2 u_mesh;        // the wires of what is to come: how far apart they are (mm), and how bright those between every second one are (0..1)
uniform vec4 u_tint;        // colour of the body; alpha 0: the colours of the app
uniform vec3 u_up;          // "up from the plate" as the viewer sees it
uniform vec4 u_across;      // with a place on the plate (x, y, z, 1): -1 at the left end of the job as the viewer sees it, 1 at its right end
uniform vec2 u_viewport;    // size of the picture (pixels)
uniform float u_scale;      // pixels per dp
in vec3 v_view;
in vec3 v_world;
out vec4 o_color;

// What is printed, where its surface faces n (as the viewer sees it) at a place on the plate. shine: how much of
// the gloss of the light it has (0..1).
vec3 printed(vec3 n, vec3 v, vec3 place, float shine) {
    float up = dot(n, u_up);
    float key = max(dot(n, normalize(vec3(-0.50, 0.58, 0.64))), 0.0);
    float fill = max(dot(n, normalize(vec3(0.85, 0.10, 0.50))), 0.0);
    vec3 base = u_tint.rgb;
    vec3 lit = mix(u_tint.rgb, vec3(1.0), 0.55);
    vec3 from_right = u_tint.rgb * 0.5;
    if (u_tint.a < 0.5) {
        // The colours of the app run across the job: cyan on its left and where a side faces left or up, blue
        // in the middle, purple on its right. What the light meets turns to ice.
        float side = clamp(dot(u_across.xyz, place) + u_across.w, -1.0, 1.0);
        float right = clamp(0.5 * n.x + 0.7 * side, -1.0, 1.0);
        float cool = clamp(0.45 - 0.90 * right + 0.30 * up, 0.0, 1.0);
        float warm = clamp(1.50 * right - 0.55, 0.0, 1.0);
        base = mix(mix(vec3(0.04, 0.38, 0.96), vec3(0.07, 0.80, 1.0), cool), vec3(0.52, 0.27, 1.0), warm);
        lit = vec3(0.72, 0.96, 1.0);
        from_right = vec3(0.30, 0.20, 0.95);
    }
    vec3 color = base * (0.36 + 0.72 * key + 0.10 * max(up, 0.0));
    color = mix(color, lit, 0.85 * shine * pow(key, 3.5));
    // a second, weaker light from the right, so that the side away from the first is not a shadow
    color += from_right * 0.34 * fill * fill;
    color += PURPLE * pow(clamp(1.0 - dot(n, v), 0.0, 1.0), 3.0) * 0.25 * max(n.x, 0.0);
    return color;
}

// The wires around what is to come: 1 where x, y or the height pass a multiple of the spacing (mm), 0 between
// them. per_pixel: how far a pixel reaches along the three directions (mm). open: 0 for a direction that the
// surface is square to (all of it would lie on one wire, or on none).
float wires(vec3 per_pixel, vec3 open, float spacing) {
    vec3 cells = max(per_pixel / spacing, vec3(0.00001));
    vec3 pixels = abs(fract(v_world / spacing - 0.5) - 0.5) / cells;
    float half_width = max(0.45 * u_scale, 0.75);
    vec3 wire = 1.0 - smoothstep(vec3(half_width - 0.6), vec3(half_width + 0.6), pixels);
    // where wires would lie pixel to pixel they are left out
    wire *= open * (1.0 - smoothstep(vec3(0.12), vec3(0.4), cells));
    return max(wire.x, max(wire.y, wire.z));
}

void main() {
    vec3 c = cross(dFdx(v_view), dFdy(v_view));
    vec3 along_x = dFdx(v_world);
    vec3 along_y = dFdy(v_world);
    float rise = max(abs(along_x.z) + abs(along_y.z), 0.00001);

    float above = v_world.z - u_progress;
    if (u_part == 0) {
        if (above > 0.0) discard;
    } else {
        if (above <= 0.0) discard;
    }
    float len = length(c);
    vec3 n = len > 0.0 ? c / len : vec3(0.0, 0.0, 1.0);
    vec3 v = normalize(-v_view);
    if (dot(n, v) < 0.0) n = -n;
    float t = gl_FragCoord.x / u_viewport.x;
    // distance from the height of the print in dp, measured up the picture
    float dp = above / rise / u_scale;

    if (u_part == 1) {
        // Nothing but wires, and a breath of light where one looks along the surface: what stands behind is seen
        // through it. The wires on the far side are dimmer than those on the near side.
        vec3 square = cross(along_x, along_y);
        float size = length(square);
        vec3 open = 1.0 - smoothstep(vec3(0.85), vec3(0.98), size > 0.0 ? abs(square) / size : vec3(0.0, 0.0, 1.0));
        vec3 per_pixel = sqrt(along_x * along_x + along_y * along_y);
        float wire = max(wires(per_pixel, open, 2.0 * u_mesh.x), u_mesh.y * wires(per_pixel, open, u_mesh.x));
        float rim = pow(clamp(1.0 - abs(dot(n, v)), 0.0, 1.0), 2.0);
        float a = 0.02 + 0.16 * rim + (gl_FrontFacing ? 0.75 : 0.24) * wire + u_line * 0.24 * exp(-dp / 3.0);
        o_color = vec4(mix(mix(CYAN, BLUE, 0.2 + 0.5 * t), vec3(1.0), 0.25 * wire) * a, a);
        return;
    }

    vec3 color;
    // how much of the light of the layer in work this place has
    float glow;
    if (!gl_FrontFacing) {
        // The inside, seen through the cut, stands for the top of what is printed: the layer in work, in the colour of
        // its filament. It has little of the gloss that the top of the finished body will have, so that the colour
        // stays what it is and the wires above it are seen on it. Its rim glows.
        color = u_tint.a < 0.5 ? mix(BLUE, CYAN, 0.55) * 0.30 : printed(u_up, v, v_world, 0.3);
        glow = 0.06 + 0.6 * exp(dp / 2.5) + 0.9 * smoothstep(-2.2, -0.4, dp);
    } else {
        float up = dot(n, u_up);
        color = printed(n, v, v_world, 1.0);
        // the layers: a fine dark line where one ends and the next begins, none on flat tops
        float layers_per_pixel = rise / u_layer;
        float to_line = (0.5 - abs(fract(v_world.z / u_layer) - 0.5)) / max(layers_per_pixel, 0.0001);
        float line = 1.0 - smoothstep(0.35, 1.15, to_line);
        line *= 1.0 - smoothstep(0.34, 0.6, layers_per_pixel);
        float wall = 1.0 - smoothstep(0.80, 0.98, abs(up));
        line *= wall;
        color *= 1.0 - 0.24 * line;
        // The layer in work is a band of light around the body: as tall as the layer, but never thinner than a
        // line. A flat place that belongs to the layer glows as its top does. Below the band the light fades.
        float band = max((u_progress - u_from) / rise / u_scale, 2.2);
        float within = smoothstep(-band, 1.8 - band, dp);
        glow = 0.40 * exp(dp / 4.0) + mix(0.06, 0.5, wall) * within + 0.4 * smoothstep(-2.2, -0.4, dp);
    }
    // that light takes the place of the colour, so that it is seen on white filament as well as on black
    o_color = vec4(mix(color, mix(CYAN, vec3(1.0), 0.6), clamp(u_line * glow, 0.0, 1.0)), 1.0);
}
"""

    // --- lines ----------------------------------------------------------------------------------

    /**
     * Lines with a glow. Every line is a stripe of two triangles that faces the viewer; the
     * fragment shader makes a bright core and a halo out of it. A line comes with the third
     * corners of the triangles on its two sides (see MeshEdges), from which the side of the body
     * that it lies on is known.
     */
    const val LINE_VERTEX = """#version 300 es
uniform mat4 u_vp;          // from the coordinates of the plate to the picture
uniform mat4 u_model;       // from the coordinates of the lines to those of the plate
uniform vec3 u_eye;         // the viewer, in the coordinates of the lines: there the sides of a body are told apart
uniform vec3 u_viewer;      // the viewer, in the coordinates of the plate
uniform vec2 u_viewport;    // size of the picture (pixels)
uniform float u_reach;      // half the width of the stripe (pixels)
uniform float u_bias;       // how far lines are moved towards the viewer (mm on the plate, however large the body is), so that the face they lie on does not hide them
uniform int u_mode;         // 0: every line; 1: lines on the far side are dimmed; 2: only the outline of the body
uniform float u_hidden;     // brightness of the lines on the far side
layout(location = 0) in vec2 a_corner;  // x: at which end (0 or 1); y: on which side (0 or 1)
layout(location = 1) in vec3 a_from;
layout(location = 2) in vec3 a_to;
layout(location = 3) in vec3 a_left;
layout(location = 4) in vec3 a_right;
out vec2 v_place;       // pixels along the line from its first end, and across it
out float v_length;     // pixels
out float v_bright;
out vec2 v_height;      // height above the plate divided by w, and 1 / w
out float v_t;          // position in the picture: 0 left, 1 right
void main() {
    float bright = 1.0;
    bool draw = true;
    if (u_mode != 0) {
        vec3 to_eye = u_eye - a_from;
        vec3 along = a_to - a_from;
        bool first = dot(cross(along, a_left - a_from), to_eye) > 0.0;
        bool open = a_right == a_from;
        bool second = open ? first : dot(cross(a_right - a_from, along), to_eye) > 0.0;
        if (u_mode == 1) bright = (first || second) ? 1.0 : u_hidden;
        else draw = open || first != second;
    }
    // moved towards the viewer on the plate: in the coordinates of a body that is scaled the way would be longer
    vec3 from = (u_model * vec4(a_from, 1.0)).xyz;
    vec3 to = (u_model * vec4(a_to, 1.0)).xyz;
    vec4 a = u_vp * vec4(from + normalize(u_viewer - from) * u_bias, 1.0);
    vec4 b = u_vp * vec4(to + normalize(u_viewer - to) * u_bias, 1.0);
    float height_a = from.z;
    float height_b = to.z;
    // a line that begins behind the viewer is cut where it comes into view
    const float NEAR = 0.2;
    if (a.w < NEAR && b.w < NEAR) {
        draw = false;
    } else if (a.w < NEAR) {
        float s = (NEAR - a.w) / (b.w - a.w);
        a = mix(a, b, s);
        height_a = mix(height_a, height_b, s);
    } else if (b.w < NEAR) {
        float s = (NEAR - b.w) / (a.w - b.w);
        b = mix(b, a, s);
        height_b = mix(height_b, height_a, s);
    }
    if (!draw) {
        gl_Position = vec4(2.0, 2.0, 2.0, 1.0);
        v_place = vec2(0.0);
        v_length = 0.0;
        v_bright = 0.0;
        v_height = vec2(0.0, 1.0);
        v_t = 0.0;
        return;
    }
    vec2 half_view = 0.5 * u_viewport;
    vec2 pa = a.xy / a.w * half_view;
    vec2 pb = b.xy / b.w * half_view;
    float len = length(pb - pa);
    vec2 dir = len > 0.0001 ? (pb - pa) / len : vec2(1.0, 0.0);
    bool at_start = a_corner.x < 0.5;
    float side = a_corner.y * 2.0 - 1.0;
    vec2 pixel = (at_start ? pa - dir * u_reach : pb + dir * u_reach) + vec2(-dir.y, dir.x) * side * u_reach;
    // The stripe reaches beyond both ends of the line. What changes along the line goes on changing
    // there: otherwise the stripe would lie deeper than its line at one end and nearer at the other.
    float beyond = len > 0.5 ? u_reach / len : 0.0;
    float part = at_start ? -beyond : 1.0 + beyond;
    // divided by w here: what is handed on then changes evenly over the picture
    gl_Position = vec4(pixel / half_view, clamp(mix(a.z / a.w, b.z / b.w, part), -1.0, 1.0), 1.0);
    v_place = vec2(at_start ? -u_reach : len + u_reach, side * u_reach);
    v_length = len;
    v_bright = bright;
    v_height = mix(vec2(height_a, 1.0) / a.w, vec2(height_b, 1.0) / b.w, part);
    v_t = pixel.x / u_viewport.x + 0.5;
}
"""

    const val LINE_FRAGMENT = """#version 300 es
precision highp float;
uniform vec3 u_left;        // colour at the left border of the picture,
uniform vec3 u_middle;      // in its middle
uniform vec3 u_right;       // and at its right border
uniform float u_strength;
uniform float u_core;       // half the width of the bright core (pixels)
uniform float u_glow;       // strength of the halo around it (0: none)
uniform float u_reach;      // where the halo ends (pixels)
uniform vec2 u_cut;         // a height (mm), and what is drawn: 1 the part above it, -1 the part below, 0 all
in vec2 v_place;
in float v_length;
in float v_bright;
in vec2 v_height;
in float v_t;
out vec4 o_color;
void main() {
    if (u_cut.y != 0.0 && (v_height.x / max(v_height.y, 0.000001) - u_cut.x) * u_cut.y < 0.0) discard;
    float beyond = max(max(-v_place.x, v_place.x - v_length), 0.0);
    float d = length(vec2(beyond, v_place.y));
    float core = 1.0 - smoothstep(u_core - 0.6, u_core + 0.6, d);
    float far = d / u_reach;
    float halo = u_glow * exp(-far * far * 6.0) * (1.0 - smoothstep(0.7, 1.0, far));
    float a = min(core + halo, 1.0) * v_bright * u_strength;
    float t = clamp(v_t, 0.0, 1.0);
    vec3 color = t < 0.5 ? mix(u_left, u_middle, t * 2.0) : mix(u_middle, u_right, t * 2.0 - 1.0);
    // the core of a strong line goes towards white, as glowing things do
    color = mix(color, vec3(1.0), 0.35 * core * u_glow);
    o_color = vec4(color * a, a);
}
"""

    // --- the plate ------------------------------------------------------------------------------

    /** The plate: a slab of dark glass with a grid of 10 mm on it. */
    const val PLATE_VERTEX = """#version 300 es
uniform mat4 u_mvp;
layout(location = 0) in vec3 a_pos;
out vec3 v_world;
void main() {
    v_world = a_pos;
    gl_Position = u_mvp * vec4(a_pos, 1.0);
}
"""

    const val PLATE_FRAGMENT = """#version 300 es
precision highp float;
$NEON
uniform vec4 u_bounds;      // the plate: least x and y, greatest x and y (mm)
uniform vec3 u_eye;
uniform vec2 u_viewport;
uniform float u_thickness;
in vec3 v_world;
out vec4 o_color;
// 1 on the lines at every multiple of the spacing, 0 between them; nothing where the lines would merge
float grid(float coordinate, float spacing) {
    float c = coordinate / spacing;
    float w = max(fwidth(c), 0.00001);
    float line = 1.0 - smoothstep(0.0, 1.4 * w, abs(fract(c - 0.5) - 0.5));
    return line * (1.0 - smoothstep(0.12, 0.4, w));
}
void main() {
    float fine = max(grid(v_world.x, 10.0), grid(v_world.y, 10.0));
    float strong = max(grid(v_world.x, 50.0), grid(v_world.y, 50.0));
    vec3 edge = neon(gl_FragCoord.x / u_viewport.x);
    if (v_world.z < -0.001) {
        // the side of the slab catches the light of the edge above it
        float h = clamp(1.0 + v_world.z / u_thickness, 0.0, 1.0);
        o_color = vec4(mix(vec3(0.010, 0.014, 0.030), edge * 0.30, h * h * h), 1.0);
        return;
    }
    vec2 p = v_world.xy;
    float to_edge = min(min(p.x - u_bounds.x, u_bounds.z - p.x), min(p.y - u_bounds.y, u_bounds.w - p.y));
    float size = min(u_bounds.z - u_bounds.x, u_bounds.w - u_bounds.y);
    // glass: the flatter one looks along it, the more of the light around it does it mirror
    float sheen = pow(clamp(1.0 - normalize(u_eye - v_world).z, 0.0, 1.0), 3.0);
    vec3 color = vec3(0.020, 0.030, 0.062) + vec3(0.020, 0.040, 0.095) * sheen;
    color += mix(BLUE, edge, 0.5) * (0.10 * fine + 0.20 * strong);
    color += edge * 0.20 * exp(-max(to_edge, 0.0) / (0.03 * size));
    o_color = vec4(color, 1.0);
}
"""

    /**
     * A soft spot on the plate under an object: its shadow, or (u_ring) a ring of light around
     * the place where it stands. The rectangle of the place comes as a uniform.
     */
    const val SPOT_VERTEX = """#version 300 es
uniform mat4 u_mvp;
uniform vec4 u_rect;        // least x and y, greatest x and y (mm)
uniform float u_margin;     // how far the spot reaches beyond the rectangle (mm)
layout(location = 0) in vec2 a_corner;
out vec2 v_at;
void main() {
    v_at = mix(u_rect.xy - u_margin, u_rect.zw + u_margin, a_corner);
    gl_Position = u_mvp * vec4(v_at, 0.03, 1.0);
}
"""

    const val SPOT_FRAGMENT = """#version 300 es
precision highp float;
uniform vec4 u_rect;
uniform float u_margin;
uniform vec4 u_color;
uniform float u_ring;
in vec2 v_at;
out vec4 o_color;
void main() {
    vec2 half_size = 0.5 * (u_rect.zw - u_rect.xy);
    float round_off = min(min(half_size.x, half_size.y), u_margin) * 0.6;
    vec2 q = abs(v_at - 0.5 * (u_rect.xy + u_rect.zw)) - half_size + round_off;
    // distance from the border of the rounded rectangle: negative inside
    float d = length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - round_off;
    float a;
    if (u_ring > 0.5) {
        float w = u_margin * 0.22;
        float along = (d - 0.25 * u_margin) / w;
        a = exp(-along * along) + 0.25 * (1.0 - smoothstep(-u_margin, 0.6 * u_margin, d));
    } else {
        a = 1.0 - smoothstep(-0.35 * u_margin, u_margin, d);
        a *= a;
    }
    a *= u_color.a;
    o_color = vec4(u_color.rgb * a, a);
}
"""

    /** One colour, no light; with u_stripes > 0 in stripes of that width (mm): areas the printer keeps for itself. */
    const val FLAT_VERTEX = """#version 300 es
uniform mat4 u_mvp;
layout(location = 0) in vec3 a_pos;
out vec3 v_at;
void main() {
    v_at = a_pos;
    gl_Position = u_mvp * vec4(a_pos, 1.0);
}
"""

    const val FLAT_FRAGMENT = """#version 300 es
precision highp float;
uniform vec4 u_color;
uniform float u_stripes;
in vec3 v_at;
out vec4 o_color;
void main() {
    float a = u_color.a;
    if (u_stripes > 0.0) {
        float s = (v_at.x + v_at.y) / u_stripes;
        float w = max(fwidth(s), 0.00001);
        float stripe = smoothstep(0.25 - w, 0.25 + w, abs(fract(s) - 0.5));
        a *= mix(0.35, 1.0, stripe);
    }
    o_color = vec4(u_color.rgb * a, a);
}
"""

    // --- light without a body -------------------------------------------------------------------

    /** A rectangle given in the coordinates of the picture (-1..1): the glow behind the scene, the soft borders. */
    const val LIGHT_VERTEX = """#version 300 es
uniform vec4 u_rect;        // middle (x, y) and half size (x, y)
layout(location = 0) in vec2 a_corner;
out vec2 v_at;              // -1..1 across the rectangle
out vec2 v_ndc;
void main() {
    v_at = a_corner * 2.0 - 1.0;
    v_ndc = u_rect.xy + v_at * u_rect.zw;
    gl_Position = vec4(v_ndc, 0.0, 1.0);
}
"""

    /**
     * The soft glow behind the scene: an ellipse of light that has faded away completely where
     * the rectangle ends.
     */
    const val GLOW_FRAGMENT = """#version 300 es
precision highp float;
uniform vec3 u_inner;
uniform vec3 u_outer;
in vec2 v_at;
in vec2 v_ndc;
out vec4 o_color;
void main() {
    float r = dot(v_at, v_at);
    float wide = 1.0 - smoothstep(0.0, 1.0, r);
    vec3 color = u_inner * exp(-r * 7.0) * wide + u_outer * wide * wide;
    // a little noise against the steps that so dark a gradient would show
    float noise = fract(sin(dot(gl_FragCoord.xy, vec2(12.9898, 78.233))) * 43758.5453);
    color += (noise - 0.5) / 255.0 * min(1.0, 60.0 * max(color.r, max(color.g, color.b)));
    o_color = vec4(max(color, vec3(0.0)), 1.0);
}
"""

    /** Lets the picture end softly: towards its borders it turns into the colour of the screen around the view. */
    const val EDGE_FRAGMENT = """#version 300 es
precision highp float;
uniform vec3 u_color;
uniform vec2 u_soft;        // how much of the half picture the transition takes (x, y)
in vec2 v_at;
in vec2 v_ndc;
out vec4 o_color;
void main() {
    vec2 e = abs(v_ndc);
    float keep = (1.0 - smoothstep(1.0 - u_soft.x, 1.0, e.x)) * (1.0 - smoothstep(1.0 - u_soft.y, 1.0, e.y));
    float a = 1.0 - keep;
    o_color = vec4(u_color * a, a);
}
"""

    // --- tool paths -----------------------------------------------------------------------------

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
    float shade = 0.66 + 0.34 * clamp(a_pos.z * u_z_scale, 0.0, 1.0);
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

    /**
     * The tool paths of a print job: what is printed in the gradient of the app, the layer that
     * is being printed bright, what is still to come as a faint light. Drawn once for each part.
     */
    const val JOB_PATH_VERTEX = """#version 300 es
uniform mat4 u_mvp;
uniform int u_hidden;       // bit n set: lines of kind n are not shown
layout(location = 0) in vec3 a_pos;
layout(location = 1) in float a_role;
out vec3 v_world;
out float v_shown;
out float v_wall;
void main() {
    int role = clamp(int(a_role + 0.5), 0, 31);
    v_shown = ((u_hidden >> role) & 1) == 0 ? 1.0 : 0.0;
    // the walls (kinds 1 to 3 of the slicer) follow the outline: one layer runs as the one below
    v_wall = role >= 1 && role <= 3 ? 1.0 : 0.0;
    v_world = a_pos;
    gl_Position = u_mvp * vec4(a_pos, 1.0);
}
"""

    const val JOB_PATH_FRAGMENT = """#version 300 es
precision highp float;
$NEON
uniform int u_part;         // 0: what is printed, 1: what is still to come
uniform float u_progress;
uniform float u_line;
uniform float u_layer;
uniform float u_layer_px;   // how far apart the layers are in the picture (px)
uniform float u_top;        // height of the whole job (mm)
uniform vec3 u_light;       // the direction to the light, in the coordinates of the plate
uniform vec4 u_across;      // with a place on the plate (x, y, z, 1): -1 at the left end of the job as the viewer sees it, 1 at its right end
in vec3 v_world;
in float v_shown;
in float v_wall;
out vec4 o_color;
void main() {
    vec3 dx = dFdx(v_world);
    vec3 dy = dFdy(v_world);
    if (v_shown < 0.5) discard;
    float height = v_world.z;
    bool printed = height <= u_progress + 0.001;
    if (u_part == 0) {
        if (!printed) discard;
        // A line has no side that could face the light. It is lit like a thread: the more it lies across the
        // light, the brighter. Along a line the place changes only in the direction of the line.
        vec3 along = dot(dx, dx) > dot(dy, dy) ? dx : dy;
        float len = length(along);
        float with_light = len > 0.0 ? dot(along / len, u_light) : 0.0;
        float across = 1.0 - with_light * with_light;
        float side = clamp(dot(u_across.xyz, v_world) + u_across.w, -1.0, 1.0);
        vec3 color = neon(0.5 + 0.45 * side) * (0.50 + 0.50 * clamp(height / max(u_top, 0.001), 0.0, 1.0));
        float lit = 0.60 + 0.62 * across * across;
        // Other lines cross those of the layer below. Once the layers are only a pixel or two apart, the light of one
        // and the dark of the next would beat against the pixels in waves: then they get the light a line gets on
        // average over every direction on the plate.
        float flat_light = dot(u_light.xy, u_light.xy);
        float even = 0.60 + 0.62 * (1.0 - flat_light + 0.375 * flat_light * flat_light);
        lit = mix(lit, even, (1.0 - v_wall) * (1.0 - smoothstep(1.5, 3.0, u_layer_px)));
        color *= lit;
        float newest = u_line * exp(-(u_progress - height) / max(1.5 * u_layer, 0.001));
        o_color = vec4(mix(color, vec3(0.85, 1.0, 1.0), 0.85 * newest), 1.0);
    } else {
        if (printed) discard;
        // a mist: where many lines lie behind each other it grows denser, but never bright
        o_color = vec4(mix(CYAN, BLUE, 0.25) * 0.42 * 0.06, 0.06);
    }
}
"""

    /** Every program: name, vertex shader, fragment shader. The tests hand them to the reference compiler. */
    val PROGRAMS: List<Triple<String, String, String>> = listOf(
        Triple("mesh", BODY_VERTEX, MESH_FRAGMENT),
        Triple("job", BODY_VERTEX, JOB_FRAGMENT),
        Triple("line", LINE_VERTEX, LINE_FRAGMENT),
        Triple("plate", PLATE_VERTEX, PLATE_FRAGMENT),
        Triple("spot", SPOT_VERTEX, SPOT_FRAGMENT),
        Triple("flat", FLAT_VERTEX, FLAT_FRAGMENT),
        Triple("glow", LIGHT_VERTEX, GLOW_FRAGMENT),
        Triple("paintCursor", LIGHT_VERTEX, PaintRenderer.CURSOR_FRAGMENT),
        Triple("edge", LIGHT_VERTEX, EDGE_FRAGMENT),
        Triple("path", PATH_VERTEX, PATH_FRAGMENT),
        Triple("jobPath", JOB_PATH_VERTEX, JOB_PATH_FRAGMENT),
    )
}
