#include "thumbnail.hpp"

#include <algorithm>
#include <cmath>
#include <limits>

namespace slicy {

using Slic3r::Vec3d;
using Slic3r::Vec3f;

namespace {

struct Camera
{
    // orthographic camera: screen = (dot(p - center, right), dot(p - center, up)) * scale + offset
    Vec3d  center{Vec3d::Zero()};
    Vec3d  right{Vec3d::UnitX()};
    Vec3d  up{Vec3d::UnitY()};
    Vec3d  forward{-Vec3d::UnitZ()}; // viewing direction
    double scale = 1.;
    double offset_x = 0., offset_y = 0.;

    Vec3d project(const Vec3d &p) const
    {
        const Vec3d d = p - center;
        return Vec3d(d.dot(right) * scale + offset_x, d.dot(up) * scale + offset_y, d.dot(forward));
    }
};

struct Target
{
    int                   w = 0, h = 0;
    std::vector<float>    depth;
    std::vector<uint8_t>  rgba;

    Target(int w_, int h_) : w(w_), h(h_), depth(size_t(w_) * h_, std::numeric_limits<float>::max()), rgba(size_t(w_) * h_ * 4, 0) {}
};

inline double edge(double ax, double ay, double bx, double by, double cx, double cy) { return (bx - ax) * (cy - ay) - (by - ay) * (cx - ax); }

void draw_triangle(Target &t, const Vec3d &a, const Vec3d &b, const Vec3d &c, const std::array<uint8_t, 4> &color)
{
    const double area = edge(a.x(), a.y(), b.x(), b.y(), c.x(), c.y());
    if (std::abs(area) < 1e-12)
        return;
    const double min_xd = std::min({a.x(), b.x(), c.x()}), max_xd = std::max({a.x(), b.x(), c.x()});
    const double min_yd = std::min({a.y(), b.y(), c.y()}), max_yd = std::max({a.y(), b.y(), c.y()});
    if (max_xd < 0. || max_yd < 0. || min_xd >= t.w || min_yd >= t.h)
        return;
    const int min_x = std::max(0, int(std::floor(min_xd)));
    const int max_x = std::min(t.w - 1, int(std::ceil(max_xd)));
    const int min_y = std::max(0, int(std::floor(min_yd)));
    const int max_y = std::min(t.h - 1, int(std::ceil(max_yd)));
    const double inv_area = 1. / area;
    for (int y = min_y; y <= max_y; ++y) {
        const double py = y + 0.5;
        for (int x = min_x; x <= max_x; ++x) {
            const double px = x + 0.5;
            double w0 = edge(b.x(), b.y(), c.x(), c.y(), px, py) * inv_area;
            double w1 = edge(c.x(), c.y(), a.x(), a.y(), px, py) * inv_area;
            double w2 = 1. - w0 - w1;
            if (w0 < 0. || w1 < 0. || w2 < 0.)
                continue;
            const float  z   = float(w0 * a.z() + w1 * b.z() + w2 * c.z());
            const size_t idx = size_t(y) * t.w + x;
            if (z < t.depth[idx]) {
                t.depth[idx] = z;
                uint8_t *px_out = &t.rgba[idx * 4];
                px_out[0] = color[0];
                px_out[1] = color[1];
                px_out[2] = color[2];
                px_out[3] = color[3];
            }
        }
    }
}

Camera make_camera(const std::vector<RasterMesh> &meshes, const Slic3r::BoundingBoxf3 &plate_box, RasterView view, int w, int h)
{
    Camera cam;
    if (view == RasterView::Top) {
        // The whole plate, +Y pointing up (same framing as Bambu Studio's top / picking views).
        const double plate_w = std::max(1., plate_box.max.x() - plate_box.min.x());
        const double plate_d = std::max(1., plate_box.max.y() - plate_box.min.y());
        cam.center   = Vec3d(0.5 * (plate_box.min.x() + plate_box.max.x()), 0.5 * (plate_box.min.y() + plate_box.max.y()), 0.);
        cam.right    = Vec3d::UnitX();
        cam.up       = Vec3d::UnitY();
        cam.forward  = -Vec3d::UnitZ();
        cam.scale    = std::min(double(w) / plate_w, double(h) / plate_d);
        cam.offset_x = 0.5 * w;
        cam.offset_y = 0.5 * h;
        return cam;
    }

    // Three-quarter view from the front left, zoomed to the objects.
    const Vec3d eye_dir = Vec3d(-0.45, -0.75, 0.55).normalized(); // from target towards the eye
    cam.forward = -eye_dir;
    cam.right   = cam.forward.cross(Vec3d::UnitZ()).normalized();
    cam.up      = cam.right.cross(cam.forward).normalized();

    Slic3r::BoundingBoxf3 box;
    for (const RasterMesh &m : meshes) {
        if (m.its == nullptr)
            continue;
        for (const stl_vertex &v : m.its->vertices)
            box.merge(m.world * v.cast<double>());
    }
    if (!box.defined) {
        box = plate_box;
    }
    cam.center = box.center();
    // extent of the box corners on the screen axes
    double max_r = 1e-3, max_u = 1e-3;
    for (int i = 0; i < 8; ++i) {
        const Vec3d corner((i & 1) ? box.max.x() : box.min.x(), (i & 2) ? box.max.y() : box.min.y(), (i & 4) ? box.max.z() : box.min.z());
        const Vec3d d = corner - cam.center;
        max_r = std::max(max_r, std::abs(d.dot(cam.right)));
        max_u = std::max(max_u, std::abs(d.dot(cam.up)));
    }
    cam.scale    = 0.9 * std::min(0.5 * w / max_r, 0.5 * h / max_u);
    cam.offset_x = 0.5 * w;
    cam.offset_y = 0.5 * h;
    return cam;
}

} // namespace

void render_thumbnail(Slic3r::ThumbnailData &out, unsigned width, unsigned height, const std::vector<RasterMesh> &meshes,
                      const Slic3r::BoundingBoxf3 &plate_box, RasterView view, RasterMode mode)
{
    // Only the shaded picture is anti-aliased: the other two encode data in their pixels.
    const int ss = (mode == RasterMode::Lit) ? 2 : 1;
    const int w  = int(width) * ss;
    const int h  = int(height) * ss;

    Target       target(w, h);
    const Camera cam = make_camera(meshes, plate_box, view, w, h);

    const Vec3d light_main = (-cam.forward + 0.35 * cam.up - 0.25 * cam.right).normalized();
    const Vec3d light_top  = Vec3d::UnitZ();

    for (const RasterMesh &m : meshes) {
        if (m.its == nullptr)
            continue;
        const indexed_triangle_set &its = *m.its;
        // Transform all vertices once.
        std::vector<Vec3d> world(its.vertices.size());
        std::vector<Vec3d> screen(its.vertices.size());
        for (size_t i = 0; i < its.vertices.size(); ++i) {
            world[i]  = m.world * its.vertices[i].cast<double>();
            screen[i] = cam.project(world[i]);
        }
        const bool left_handed = m.world.linear().determinant() < 0.;

        std::array<uint8_t, 4> flat_color{{m.color[0], m.color[1], m.color[2], 255}};
        if (mode == RasterMode::NoLight)
            flat_color[3] = uint8_t(std::clamp(255 - (m.filament - 1), 0, 255));
        else if (mode == RasterMode::Pick)
            flat_color = {{uint8_t(m.pick_id & 0xFF), uint8_t((m.pick_id >> 8) & 0xFF), uint8_t((m.pick_id >> 16) & 0xFF), 255}};

        for (const stl_triangle_vertex_indices &f : its.indices) {
            const Vec3d &a = screen[f[0]], &b = screen[f[1]], &c = screen[f[2]];
            std::array<uint8_t, 4> color = flat_color;
            if (mode == RasterMode::Lit) {
                Vec3d n = (world[f[1]] - world[f[0]]).cross(world[f[2]] - world[f[0]]);
                const double len = n.norm();
                if (len < 1e-12)
                    continue;
                n /= len;
                if (left_handed)
                    n = -n;
                // Two sided lighting, so that open or flipped meshes still look sensible.
                if (n.dot(cam.forward) > 0.)
                    n = -n;
                const double diffuse = 0.62 * std::max(0., n.dot(light_main)) + 0.18 * std::max(0., n.dot(light_top));
                const double shade   = std::min(1., 0.32 + diffuse);
                for (int i = 0; i < 3; ++i)
                    color[i] = uint8_t(std::clamp(m.color[i] * shade, 0., 255.));
            }
            draw_triangle(target, a, b, c, color);
        }
    }

    out.set(width, height);
    if (ss == 1) {
        out.pixels = std::move(target.rgba);
        return;
    }
    // Box filter (premultiplied, so that the transparent background does not bleed in).
    for (unsigned y = 0; y < height; ++y)
        for (unsigned x = 0; x < width; ++x) {
            unsigned r = 0, g = 0, b = 0, a = 0;
            for (int sy = 0; sy < ss; ++sy)
                for (int sx = 0; sx < ss; ++sx) {
                    const uint8_t *p = &target.rgba[(size_t(y * ss + sy) * w + (x * ss + sx)) * 4];
                    r += unsigned(p[0]) * p[3];
                    g += unsigned(p[1]) * p[3];
                    b += unsigned(p[2]) * p[3];
                    a += p[3];
                }
            unsigned char *o = &out.pixels[(size_t(y) * width + x) * 4];
            if (a == 0) {
                o[0] = o[1] = o[2] = o[3] = 0;
            } else {
                o[0] = (unsigned char) (r / a);
                o[1] = (unsigned char) (g / a);
                o[2] = (unsigned char) (b / a);
                o[3] = (unsigned char) (a / (ss * ss));
            }
        }
}

} // namespace slicy
