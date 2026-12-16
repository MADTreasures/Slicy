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
};

} // namespace slicy
