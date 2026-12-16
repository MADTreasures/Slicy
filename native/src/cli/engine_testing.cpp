// The calls of EngineTesting (engine_testing.hpp). They are built into the host test tool only, so the library that
// the app ships has no project export.
#include "engine_testing.hpp"
#include "engine_impl.hpp"

#include <algorithm>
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

namespace {

ModelConfig &part_config(ModelObject *obj, int part_index)
{
    if (part_index < 0)
        return obj->config;
    int index = 0;
    for (ModelVolume *volume : obj->volumes)
        if (volume->is_model_part() && index++ == part_index)
            return volume->config;
    throw Error("Invalid part index");
}

void set_config(ModelConfig &config, const std::string &key, const std::string &value)
{
    ConfigSubstitutionContext context(ForwardCompatibilitySubstitutionRule::Disable);
    try {
        config.set_deserialize(key, value, context);
    } catch (const std::exception &e) {
        throw Error(std::string("Invalid setting: ") + e.what());
    }
}

nlohmann::json config_json(const ModelConfig &config)
{
    nlohmann::json out = nlohmann::json::object();
    for (const std::string &key : config.keys())
        out[key] = config.opt_serialize(key);
    return out;
}

} // namespace

void EngineTesting::set_model_config(Engine &engine, int object_index, int part_index, const std::string &key, const std::string &value)
{
    Engine::Impl &d = *engine.p;
    d.require_init();
    set_config(part_config(d.object_at(object_index), part_index), key, value);
    d.invalidate_slice();
}

void EngineTesting::set_range_config(Engine &engine, int object_index, double min_z, double max_z, const std::string &key,
                                     const std::string &value)
{
    Engine::Impl &d = *engine.p;
    d.require_init();
    if (!(min_z < max_z))
        throw Error("Invalid height range");
    set_config(d.object_at(object_index)->layer_config_ranges[{min_z, max_z}], key, value);
    d.invalidate_slice();
}

std::string EngineTesting::model_config_json(Engine &engine, int object_index)
{
    Engine::Impl &d = *engine.p;
    d.require_init();
    const ModelObject *obj = d.object_at(object_index);
    nlohmann::json     out;
    out["object"] = config_json(obj->config);
    out["parts"]  = nlohmann::json::array();
    for (const ModelVolume *volume : obj->volumes)
        if (volume->is_model_part())
            out["parts"].push_back(config_json(volume->config));
    out["ranges"] = nlohmann::json::array();
    for (const auto &[range, config] : obj->layer_config_ranges)
        out["ranges"].push_back({{"min", range.first}, {"max", range.second}, {"config", config_json(config)}});
    return out.dump();
}

void EngineTesting::add_filament_change(Engine &engine, double z, int filament, bool color)
{
    Engine::Impl &d = *engine.p;
    d.require_init();
    CustomGCode::Item item;
    item.print_z  = z;
    item.type     = color ? CustomGCode::ColorChange : CustomGCode::ToolChange;
    item.extruder = filament;
    auto &gcodes  = d.model.plates_custom_gcodes[d.current_plate].gcodes;
    gcodes.push_back(item);
    std::sort(gcodes.begin(), gcodes.end());
    d.invalidate_slice();
}

std::string EngineTesting::filament_changes_json(Engine &engine)
{
    Engine::Impl &d = *engine.p;
    d.require_init();
    nlohmann::json out = nlohmann::json::array();
    for (const auto &[plate, info] : d.model.plates_custom_gcodes)
        for (const CustomGCode::Item &item : info.gcodes)
            out.push_back({{"plate", plate}, {"z", item.print_z}, {"type", int(item.type)}, {"extruder", item.extruder}});
    return out.dump();
}

void EngineTesting::add_volume(Engine &engine, int object_index, const std::string &stl, int type, const double offset[3])
{
    Engine::Impl &d = *engine.p;
    d.require_init();
    d.refuse_while_painting();
    if (type < int(ModelVolumeType::NEGATIVE_VOLUME) || type > int(ModelVolumeType::SUPPORT_ENFORCER))
        throw Error("Invalid volume type");
    ModelObject *obj = d.object_at(object_index);
    TriangleMesh mesh;
    if (!mesh.ReadSTLFile(stl.c_str()) || mesh.empty())
        throw Error("Cannot read " + stl);
    ModelVolume *volume = obj->add_volume(std::move(mesh), ModelVolumeType(type));
    volume->set_offset(Vec3d(offset[0], offset[1], offset[2]));
    volume->name = stl.substr(stl.find_last_of("/\\") + 1);
    obj->invalidate_bounding_box();
    d.update_volume_state();
    d.place_wipe_tower();
    d.invalidate_slice();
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
