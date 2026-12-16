// Calls that only the host test tool (slicy_cli) makes. The app does not get them.
#pragma once

#include "slicy_core.hpp"

#include <cstddef>
#include <string>

namespace slicy {

struct EngineTesting
{
    // Writes the plate as a Bambu Studio project (3MF with the objects, their settings and their paint), the way
    // Bambu Studio saves a project. Tests read it back to check that paint survives a project file.
    static void save_project(Engine &engine, const std::string &path);
    // Memory limit of the undo history of the painting sessions that begin after the call (bytes), so that tests
    // reach it with small meshes.
    static void set_paint_history_limit(Engine &engine, size_t bytes);
    // Mirrors a model part of an object within the object (axis 0 .. 2), as the desktop mirrors a selected part: the
    // part's own matrix gets the mirror. Project files keep it, so tests can paint parts with a mirrored matrix.
    static void mirror_part(Engine &engine, int object_index, int part_index, int axis);
    // Deletes an object without asking the painting session, as a call that forgets to refuse would; tests check
    // that the session notices.
    static void drop_object(Engine &engine, int object_index);
    // {"matrix": 16 values column by column, "det": determinant of its linear part}: the matrix of a model part
    // within its object, so that tests can see that a part is mirrored (negative determinant).
    static std::string part_matrix_json(Engine &engine, int object_index, int part_index);
    // Sets a setting of an object (part_index -1) or of one of its model parts, as a project file brings them along
    // (the app has no call for it); value as set_setting() takes it.
    static void set_model_config(Engine &engine, int object_index, int part_index, const std::string &key, const std::string &value);
    // Sets a setting of the height range [min_z, max_z] of an object (created if it is missing).
    static void set_range_config(Engine &engine, int object_index, double min_z, double max_z, const std::string &key,
                                 const std::string &value);
    // {"object": {key: value}, "parts": [{key: value}], "ranges": [{"min", "max", "config": {key: value}}]}: the own
    // settings of an object, its model parts and its height ranges.
    static std::string model_config_json(Engine &engine, int object_index);
    // Adds a filament change (or with `color` a colour change) of the plate at height z (the desktop's layer slider
    // makes them) and lists them: [{"plate", "z", "type", "extruder"}] (type: CustomGCode::Type).
    static void        add_filament_change(Engine &engine, double z, int filament, bool color = false);
    static std::string filament_changes_json(Engine &engine);
    // Adds a mesh (STL) to an object as a volume of type 1 negative part, 2 modifier, 3 support blocker or 4 support
    // enforcer (ModelVolumeType), centred at `offset` in object coordinates, as the desktop's "Add part" menu does.
    static void add_volume(Engine &engine, int object_index, const std::string &stl, int type, const double offset[3]);
};

} // namespace slicy
