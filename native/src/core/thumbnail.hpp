// Software rasteriser for the preview images that are stored in the .gcode.3mf file.
//
// Bambu Studio renders these pictures with OpenGL. The engine runs without any GL context
// on the phone's slicing thread, so the few images that the printer and the companion
// screens expect (plate preview, flat "no light" view, top view and the object picking map)
// are drawn here on the CPU instead.
#pragma once

#include <array>
#include <cstdint>
#include <vector>

#include "libslic3r/BoundingBox.hpp"
#include "libslic3r/GCode/ThumbnailData.hpp"
#include "libslic3r/Point.hpp"
#include "libslic3r/TriangleMesh.hpp"

namespace slicy {

struct RasterMesh
{
    const indexed_triangle_set *its = nullptr;
    Slic3r::Transform3d                 world = Slic3r::Transform3d::Identity();
    std::array<uint8_t, 3>              color{{200, 200, 200}};
    // 1-based filament, stored in the alpha channel of the "no light" image
    int                                 filament = 1;
    // id written into the picking image (ModelInstance id, as referenced by slice_info.config)
    uint32_t                            pick_id = 0;
};

enum class RasterView {
    Iso, // three-quarter view, zoomed to the objects
    Top  // straight from above, the whole plate is visible
};

enum class RasterMode {
    Lit,     // shaded, anti-aliased
    NoLight, // flat filament colours, alpha = 255 - (filament - 1)
    Pick     // object ids encoded as colours
};

// Renders the meshes into `out` (RGBA, 8 bit, bottom row first - the layout the 3MF writer expects).
void render_thumbnail(Slic3r::ThumbnailData &out, unsigned width, unsigned height, const std::vector<RasterMesh> &meshes,
                      const Slic3r::BoundingBoxf3 &plate_box, RasterView view, RasterMode mode);

} // namespace slicy
