// The calls of EngineTesting (engine_testing.hpp). They are built into the host test tool only, so the library that
// the app ships has no project export.
#include "engine_testing.hpp"
#include "engine_impl.hpp"

#include <cstdio>

namespace slicy {

using namespace Slic3r;

void EngineTesting::save_project(Engine &engine, const std::string &path)
{
    Engine::Impl &d = *engine.p;
    d.require_init();
    d.refuse_while_painting();
    DynamicPrintConfig cfg = d.bundle->full_config_for_3mf();
    d.apply_filament_overrides(cfg);

    PlateDataPtrs plates;
    struct Release
    {
        PlateDataPtrs &list;
        ~Release() { release_PlateData_list(list); }
    } release{plates};
    PlateData *plate = new PlateData();
    plates.push_back(plate);
    plate->plate_index   = 0;
    plate->filament_maps = d.filament_map();
    for (size_t o = 0; o < d.model.objects.size(); ++o)
        for (size_t i = 0; i < d.model.objects[o]->instances.size(); ++i)
            plate->objects_and_instances.emplace_back(int(o), int(i));

    StoreParams params;
    params.path             = path.c_str();
    params.model            = &d.model;
    params.plate_data_list  = plates;
    params.export_plate_idx = -1;
    params.config           = &cfg;
    params.strategy         = SaveStrategy::Silence | SaveStrategy::SplitModel | SaveStrategy::SkipAuxiliary | SaveStrategy::Zip64;
    if (!store_bbs_3mf(params))
        throw Error("Writing the project failed.", "export");
}

void EngineTesting::set_paint_history_limit(Engine &engine, size_t bytes)
{
    Engine::Impl &d = *engine.p;
    d.require_init();
    d.paint_history_limit = bytes;
}

void EngineTesting::mirror_part(Engine &engine, int object_index, int part_index, int axis)
{
    Engine::Impl &d = *engine.p;
    d.require_init();
    if (axis < 0 || axis > 2)
        throw Error("Invalid axis");
    ModelObject *obj   = d.object_at(object_index);
    int          index = 0;
    for (ModelVolume *volume : obj->volumes) {
        if (!volume->is_model_part())
            continue;
        if (index++ != part_index)
            continue;
        Vec3d mirror = volume->get_mirror();
        mirror[axis] = -mirror[axis];
        volume->set_mirror(mirror);
        obj->invalidate_bounding_box();
        obj->ensure_on_bed();
        d.update_volume_state();
        d.place_wipe_tower();
        d.invalidate_slice();
        return;
    }
    throw Error("Invalid part index");
}

std::string EngineTesting::part_matrix_json(Engine &engine, int object_index, int part_index)
{
    Engine::Impl &d = *engine.p;
    d.require_init();
    const ModelObject *obj   = d.object_at(object_index);
    int                index = 0;
    for (const ModelVolume *volume : obj->volumes) {
        if (!volume->is_model_part() || index++ != part_index)
            continue;
        const Transform3d &m   = volume->get_matrix();
        std::string        out = "{\"matrix\":[";
        char               value[64];
        for (int c = 0; c < 4; ++c)
            for (int r = 0; r < 4; ++r) {
                std::snprintf(value, sizeof(value), "%s%.9g", c + r > 0 ? "," : "", m(r, c));
                out += value;
            }
        std::snprintf(value, sizeof(value), "],\"det\":%.9g}", m.linear().determinant());
        return out + value;
    }
    throw Error("Invalid part index");
}

void EngineTesting::drop_object(Engine &engine, int object_index)
{
    Engine::Impl &d = *engine.p;
    d.require_init();
    d.object_at(object_index);
    d.model.delete_object(size_t(object_index));
    d.update_volume_state();
    d.place_wipe_tower();
}

} // namespace slicy
