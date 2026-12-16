// Engine: slicing, the tool path data for the layer preview and the export of the print file.
#include "engine_impl.hpp"
#include "thumbnail.hpp"
#include "translations.hpp"

#include <algorithm>
#include <cmath>
#include <deque>
#include <functional>

#include <boost/filesystem.hpp>
#include <boost/format.hpp>
#include <boost/log/trivial.hpp>

#include "libslic3r/ExtrusionEntity.hpp"
#include "libslic3r/GCode/ThumbnailData.hpp"
#include "libslic3r/ProjectTask.hpp"
#include "libslic3r/Utils.hpp"

namespace slicy {

using namespace Slic3r;
namespace fs = boost::filesystem;

namespace {

// Size of the preview pictures inside the print file (the size Bambu Studio uses).
const unsigned PREVIEW_SIZE = 512;
// Tool path points that are closer together than this are merged for the preview (mm).
const float TOOLPATH_MIN_STEP = 0.05f;
const uint32_t STRIP_RESTART = 0xFFFFFFFFu;

// Share of the progress bar that belongs to the engine; the rest is the export of the print file.
const int ENGINE_PROGRESS_SHARE = 94;

std::string str_format(const std::string &fmt, const std::string &a)
{
    try {
        return (boost::format(fmt) % a).str();
    } catch (const std::exception &) {
        return fmt + " " + a;
    }
}

void add_unique(std::vector<std::string> &list, const std::string &text)
{
    if (!text.empty() && std::find(list.begin(), list.end(), text) == list.end())
        list.push_back(text);
}

// Warnings that the slicing steps left behind. They are kept by the engine for as long as the
// result of the step is valid, so they are complete even when a step was not calculated anew.
void collect_step_warnings(const Print &print, std::vector<std::string> &out)
{
    auto add = [&out](const PrintStateBase::StateWithWarnings &state) {
        for (const PrintStateBase::Warning &warning : state.warnings)
            if (warning.current)
                add_unique(out, warning.message);
    };
    for (int step = 0; step < int(psCount); ++step)
        add(print.step_state_with_warnings(PrintStep(step)));
    for (const PrintObject *object : print.objects())
        for (int step = 0; step < int(posCount); ++step)
            add(object->step_state_with_warnings(PrintObjectStep(step)));
}

// Texts for the checks that the G-code generator runs on its own output. Bambu Studio shows them
// in the preview; the wording (and with it the translation) is taken from there.
// `codes` receives per text the key of a warning and the error code that the print file carries for it.
// `names` are the names of the two nozzles of a printer with two (Engine::Impl::nozzle_names()).
void collect_result_messages(const GCodeProcessorResult &result, int extruder_count, const std::array<std::string, 2> &names,
                             std::vector<std::string> &errors, std::vector<std::string> &warnings,
                             std::map<std::string, std::pair<std::string, std::string>> &codes)
{
    const int code = result.gcode_check_result.error_code;

    if (result.toolpath_outside || (code & (1 << 2)))
        add_unique(errors, translate("A G-code path goes beyond the boundary of plate."));
    if (code & (1 << 3))
        add_unique(errors, translate("A G-code path goes beyond the max print height."));

    auto nozzle_name = [extruder_count, &names](int extruder) -> std::string {
        if (extruder_count == 2)
            return translate(names[extruder == 0 ? 0 : 1] + " nozzle");
        return translate("nozzle") + " " + std::to_string(extruder + 1);
    };
    auto per_extruder = [&](const std::map<int, std::vector<std::pair<int, int>>> &infos, const char *single, const char *plural) {
        for (const auto &[extruder, entries] : infos) {
            std::set<int> ids;
            for (const auto &entry : entries)
                ids.insert(entry.first + 1);
            std::string filaments;
            for (int id : ids)
                filaments += (filaments.empty() ? "" : ", ") + std::to_string(id);
            const std::string name = nozzle_name(extruder);
            try {
                add_unique(errors, (boost::format(translate(ids.size() == 1 ? single : plural)) % filaments % name % name).str());
            } catch (const std::exception &) {
                add_unique(errors, translate(single));
            }
        }
    };
    if (code & 1)
        per_extruder(result.gcode_check_result.print_area_error_infos,
                     "Filament %s is placed in the %s, but the generated G-code path exceeds the printable range of the %s.",
                     "Filaments %s is placed in the %s, but the generated G-code path exceeds the printable range of the %s.");
    if (code & (1 << 1))
        per_extruder(result.gcode_check_result.print_height_error_infos,
                     "Filament %s is placed in the %s, but the generated G-code path exceeds the printable height of the %s.",
                     "Filaments %s is placed in the %s, but the generated G-code path exceeds the printable height of the %s.");
    // Remaining error bits (everything but the "heavy print" hint) also make the result unprintable.
    if ((code & ~((1 << 11) | 0b1111)) != 0)
        add_unique(errors, translate("A G-code path goes beyond the boundary of plate."));

    if (result.filament_printable_reuslt.has_value()) {
        std::string filaments;
        for (int filament : result.filament_printable_reuslt.conflict_filament)
            filaments += std::to_string(filament + 1) + " ";
        add_unique(errors, str_format(translate("filaments %s cannot be printed directly on the surface of this plate."), filaments));
    }

    if (code & (1 << 11))
        add_unique(warnings, translate("The total printed weight exceeds this printer's recommended capacity and may cause slower printing or print defects."));

    if (result.conflict_result.has_value()) {
        const ConflictResult &conflict = *result.conflict_result;
        try {
            add_unique(warnings, (boost::format(translate("Conflicts of gcode paths have been found at layer %d. Please separate the conflicted objects farther (%s <-> %s).")) %
                                  (conflict.layer + 1) % conflict._objName1 % conflict._objName2)
                                     .str());
        } catch (const std::exception &) {
            add_unique(warnings, "Conflicts of gcode paths have been found: " + conflict._objName1 + " <-> " + conflict._objName2);
        }
    }

    for (const GCodeProcessorResult::SliceWarning &warning : result.warnings) {
        std::string text;
        if (warning.msg == NOZZLE_HRC_CHECKER)
            text = translate("The nozzle hardness required by the filament is higher than the default nozzle hardness of the printer. Please replace the "
                             "hardened nozzle or filament, otherwise, the nozzle will be attrited or damaged.");
        else if (warning.msg == NOT_SUPPORT_TRADITIONAL_TIMELAPSE)
            text = translate("Enabling instant timelapse photography may cause surface imperfections. It is recommended to change to smooth mode.");
        else if (warning.msg == SMOOTH_TIMELAPSE_WITHOUT_PRIME_TOWER)
            text = translate("Smooth mode for timelapse is enabled, but the prime tower is off, which may cause print defects. Please enable the prime "
                             "tower, re-slice and print again.");
        else if (warning.msg == NOT_GENERATE_TIMELAPSE)
            continue; // informational only
        else
            text = warning.msg;
        add_unique(warnings, text);
        // the first code of a warning is the current one; the engine adds older ones for older firmware
        codes.emplace(text, std::make_pair(warning.msg, warning.error_code));
    }
}

// Gives the configuration of a slice the position of the prime tower of one plate (as the only one).
void use_tower_of_plate(DynamicPrintConfig &config, int plate)
{
    for (const char *key : {"wipe_tower_x", "wipe_tower_y"})
        if (auto *opt = config.option<ConfigOptionFloats>(key); opt != nullptr && !opt->values.empty())
            opt->values = {opt->values[std::min(size_t(std::max(plate, 0)), opt->values.size() - 1)]};
}

// Triangle meshes of everything that is printed, coloured by filament, for the preview pictures.
struct PreviewScene
{
    std::deque<indexed_triangle_set> storage; // sub meshes of colour painted parts
    std::vector<RasterMesh>          meshes;
};

void build_preview_scene(const Model &model, const std::vector<std::string> &colors, const std::function<bool(const ModelInstance &)> &shown,
                         PreviewScene &scene)
{
    const int n = std::max<int>(1, int(colors.size()));
    auto color_of = [&colors, n](int filament) {
        const int idx = std::clamp(filament, 1, n) - 1;
        return idx < int(colors.size()) ? parse_color(colors[size_t(idx)]) : std::array<uint8_t, 3>{{128, 128, 128}};
    };
    for (const ModelObject *object : model.objects)
        for (const ModelInstance *instance : object->instances) {
            if (!shown(*instance))
                continue;
            for (const ModelVolume *volume : object->volumes) {
                if (!volume->is_model_part())
                    continue;
                RasterMesh mesh;
                mesh.world   = instance->get_matrix() * volume->get_matrix();
                mesh.pick_id = uint32_t(instance->id().id);
                const int base_filament = std::clamp(volume->extruder_id(), 1, n);
                if (!volume->mmu_segmentation_facets.empty()) {
                    std::vector<indexed_triangle_set> per_filament;
                    volume->mmu_segmentation_facets.get_facets(*volume, per_filament);
                    for (size_t t = 0; t < per_filament.size(); ++t) {
                        if (per_filament[t].indices.empty())
                            continue;
                        scene.storage.emplace_back(std::move(per_filament[t]));
                        mesh.its      = &scene.storage.back();
                        mesh.filament = t == 0 ? base_filament : std::clamp(int(t), 1, n);
                        mesh.color    = color_of(mesh.filament);
                        scene.meshes.push_back(mesh);
                    }
                } else {
                    mesh.its      = &volume->mesh().its;
                    mesh.filament = base_filament;
                    mesh.color    = color_of(base_filament);
                    scene.meshes.push_back(mesh);
                }
            }
        }
}

// What the slicer knows about the area that the first layer covers. The printer uses it for its
// first layer inspection and the bed levelling of the used area.
PlateBBoxData first_layer_boxes(Print &print, const GCodeProcessorResult &result)
{
    PlateBBoxData data;
    data.is_seq_print     = print.config().print_sequence.value == PrintSequence::ByObject;
    data.first_extruder   = int(print.get_tool_ordering().first_extruder());
    data.bed_type         = bed_type_to_gcode_string(print.config().curr_bed_type.value);
    data.first_layer_time = result.initial_layer_time;
    if (const auto *opt = print.config().option<ConfigOptionFloatsNullable>("nozzle_diameter"); opt != nullptr && !opt->values.empty())
        data.nozzle_diameter = float(opt->get_at(size_t(data.first_extruder)));

    BoundingBoxf all;
    BBoxData     item;
    for (PrintObject *object : print.objects()) {
        const BoundingBox  scaled_box = object->get_first_layer_bbox(item.area, item.layer_height, item.name);
        const BoundingBoxf box        = unscaled(scaled_box);
        all.merge(box);
        item.area *= float(SCALING_FACTOR * SCALING_FACTOR);
        item.id   = int(object->id().id);
        item.bbox = {box.min.x(), box.min.y(), box.max.x(), box.max.y()};
        data.bbox_objs.emplace_back(item);
    }
    if (print.has_wipe_tower()) {
        const std::vector<Point> corners = print.first_layer_wipe_tower_corners();
        if (corners.size() >= 3) {
            const BoundingBoxf box = unscaled(BoundingBox(corners[0], corners[2]));
            all.merge(box);
            item.name = "wipe_tower";
            item.id   = 1000; // plate index + 1000
            item.bbox = {box.min.x(), box.min.y(), box.max.x(), box.max.y()};
            data.bbox_objs.emplace_back(item);
        }
    }
    if (all.defined)
        data.bbox_all = {all.min.x(), all.min.y(), all.max.x(), all.max.y()};
    return data;
}

} // namespace

// ---------------------------------------------------------------------------------------
// tool paths for the layer preview
// ---------------------------------------------------------------------------------------

void Engine::Impl::build_toolpaths()
{
    toolpaths.clear();
    const std::vector<GCodeProcessorResult::MoveVertex> &moves = gcode_result.moves;
    if (moves.size() < 2)
        return;

    size_t extrusions = 0;
    for (const GCodeProcessorResult::MoveVertex &move : moves)
        if (move.type == EMoveType::Extrude)
            ++extrusions;
    ToolpathData &tp = toolpaths;
    tp.positions.reserve((extrusions + extrusions / 4) * 3);
    tp.roles.reserve(extrusions + extrusions / 4);
    tp.filaments.reserve(extrusions + extrusions / 4);
    tp.indices.reserve(extrusions + extrusions / 2);

    const float min_step2      = TOOLPATH_MIN_STEP * TOOLPATH_MIN_STEP;
    bool        strip_open     = false;
    uint8_t     strip_role     = 0;
    uint8_t     strip_filament = 0;
    Vec3f       last_vertex    = Vec3f::Zero();
    bool        have_layer     = false;
    float       layer_z        = 0.f;

    auto add_vertex = [&](const Vec3f &pos, uint8_t role, uint8_t filament) {
        tp.indices.push_back(uint32_t(tp.positions.size() / 3));
        tp.positions.push_back(pos.x());
        tp.positions.push_back(pos.y());
        tp.positions.push_back(pos.z());
        tp.roles.push_back(role);
        tp.filaments.push_back(filament);
        last_vertex = pos;
    };
    auto end_strip = [&]() {
        if (strip_open) {
            tp.indices.push_back(STRIP_RESTART);
            strip_open = false;
        }
    };

    for (size_t i = 1; i < moves.size(); ++i) {
        const GCodeProcessorResult::MoveVertex &curr = moves[i];
        if (curr.type != EMoveType::Extrude) {
            end_strip();
            continue;
        }
        // A new layer starts whenever the nominal print height changes. Extrusions of the start
        // sequence (before the first layer) are shown together with the first layer.
        if (curr.print_z > 0.f && (!have_layer || std::abs(curr.print_z - layer_z) > 1e-4f)) {
            end_strip();
            if (have_layer)
                tp.layer_index_end.push_back(int32_t(tp.indices.size()));
            tp.layer_z.push_back(curr.print_z);
            layer_z    = curr.print_z;
            have_layer = true;
        }
        const uint8_t role     = uint8_t(curr.extrusion_role);
        const uint8_t filament = curr.extruder_id;
        if (!strip_open || role != strip_role || filament != strip_filament) {
            end_strip();
            add_vertex(moves[i - 1].position, role, filament);
            strip_open     = true;
            strip_role     = role;
            strip_filament = filament;
        }
        auto add_point = [&](const Vec3f &pos) {
            if ((pos - last_vertex).squaredNorm() >= min_step2)
                add_vertex(pos, role, filament);
        };
        if (curr.is_arc_move_with_interpolation_points())
            for (const Vec3f &pos : curr.interpolation_points)
                add_point(pos);
        add_point(curr.position);
    }
    end_strip();
    if (!tp.indices.empty()) {
        if (!have_layer)
            tp.layer_z.push_back(0.f);
        tp.layer_index_end.push_back(int32_t(tp.indices.size()));
    } else {
        tp.layer_z.clear();
        tp.layer_index_end.clear();
    }
    tp.positions.shrink_to_fit();
    tp.roles.shrink_to_fit();
    tp.filaments.shrink_to_fit();
    tp.indices.shrink_to_fit();
}

// ---------------------------------------------------------------------------------------
// print file (.gcode.3mf)
// ---------------------------------------------------------------------------------------

// Writes the sliced plate in the container format that Bambu printers accept, the same way Bambu
// Studio does for "send": G-code, slicing information, used settings and preview pictures.
// The geometry itself is not stored. Returns the filament usage as it is recorded in the file.
json Engine::Impl::export_3mf(const std::string &output_path)
{
    Print        &pr = *print;
    const BedInfo b  = bed();

    // --- configuration that is stored in the file ---
    DynamicPrintConfig cfg = bundle->full_config_for_3mf();
    apply_filament_overrides(cfg);
    use_tower_of_plate(cfg, current_plate);
    {
        // In single diameter mode every filament prints with the printer's nozzle diameter.
        auto *diameter_map = cfg.option<ConfigOptionStrings>("filament_diameter_map", true);
        if (multi_nozzle_diameter_mode_enabled(project_config())) {
            if (const auto *selected = project_config().option<ConfigOptionStrings>("filament_diameter_map"))
                diameter_map->values = selected->values;
        } else {
            const double primary = primary_nozzle_diameter(cfg);
            if (primary > 0.)
                diameter_map->values.assign(diameter_map->values.size(), format_diameter_to_str(primary));
        }
    }

    // --- preview pictures ---
    std::vector<std::string> colors;
    if (const auto *opt = cfg.option<ConfigOptionStrings>("filament_colour"))
        colors = opt->values;
    PreviewScene scene;
    build_preview_scene(model, colors, [](const ModelInstance &instance) { return instance.is_printable(); }, scene);
    ThumbnailData       thumb, thumb_no_light, thumb_top, thumb_pick;
    const BoundingBoxf3 plate_box = b.volume_box();
    render_thumbnail(thumb, PREVIEW_SIZE, PREVIEW_SIZE, scene.meshes, plate_box, RasterView::Iso, RasterMode::Lit);
    render_thumbnail(thumb_no_light, PREVIEW_SIZE, PREVIEW_SIZE, scene.meshes, plate_box, RasterView::Iso, RasterMode::NoLight);
    render_thumbnail(thumb_top, PREVIEW_SIZE, PREVIEW_SIZE, scene.meshes, plate_box, RasterView::Top, RasterMode::Lit);
    render_thumbnail(thumb_pick, PREVIEW_SIZE, PREVIEW_SIZE, scene.meshes, plate_box, RasterView::Top, RasterMode::Pick);
    scene = PreviewScene();

    // --- first layer information ---
    PlateBBoxData boxes = first_layer_boxes(pr, gcode_result);

    // --- description of the plate ---
    PlateDataPtrs plates;
    struct Release
    {
        PlateDataPtrs &list;
        ~Release() { release_PlateData_list(list); }
    } release{plates};
    PlateData *plate = new PlateData();
    plates.push_back(plate);

    plate->plate_index   = 0;
    plate->filament_maps = filament_map();
    if (extruder_count() > 1 || has_nozzle_rack()) {
        // The nozzle of every filament is fixed by the app (see build_print_config()).
        plate->config.set_key_value("filament_map_mode", new ConfigOptionEnum<FilamentMapMode>(fmmManual));
        plate->config.set_key_value("filament_map", new ConfigOptionInts(plate->filament_maps));
    }
    if (boxes.is_valid())
        plate->pattern_bbox_file = "valid_pattern_bbox";
    plate->plate_thumbnail.load_from(thumb);
    plate->no_light_thumbnail_file = "valid_no_light";
    plate->top_file                = "valid_top";
    plate->pick_file               = "valid_pick";
    for (size_t o = 0; o < model.objects.size(); ++o)
        for (size_t i = 0; i < model.objects[o]->instances.size(); ++i)
            if (model.objects[o]->instances[i]->is_printable())
                plate->objects_and_instances.emplace_back(int(o), int(i));

    const PrintEstimatedStatistics::Mode &normal = gcode_result.print_statistics.modes[size_t(PrintEstimatedStatistics::ETimeMode::Normal)];
    plate->gcode_file               = gcode_result.filename;
    plate->is_sliced_valid          = true;
    plate->gcode_prediction         = std::to_string(int(normal.time));
    plate->toolpath_outside         = gcode_result.toolpath_outside;
    plate->timelapse_warning_code   = gcode_result.timelapse_warning_code;
    plate->is_label_object_enabled  = gcode_result.label_object_enabled;
    plate->limit_filament_maps      = gcode_result.limit_filament_maps;
    plate->layer_filaments          = gcode_result.layer_filaments;
    plate->filament_change_sequence = gcode_result.filament_change_sequence;
    plate->nozzle_change_sequence   = gcode_result.nozzle_change_sequence;
    plate->optimal_assignment       = gcode_result.optimal_assignment;
    plate->pause_printing           = gcode_result.pause_printing;
    plate->first_layer_time         = std::to_string(boxes.first_layer_time);
    const PrintStatistics &ps = pr.print_statistics();
    if (ps.total_weight != 0.)
        plate->gcode_weight = (boost::format("%.2f") % ps.total_weight).str();
    plate->is_support_used                = pr.is_support_used();
    plate->support_material_on_wipe_tower = pr.support_material_on_wipe_tower();
    plate->parse_filament_info(&gcode_result);

    plate->printer_model_id = bundle->printers.get_edited_preset().get_printer_type(bundle.get());
    if (const auto *opt = dynamic_cast<const ConfigOptionFloatsNullable *>(cfg.option("nozzle_diameter")))
        plate->nozzle_diameters = opt->serialize();

    const auto *filament_colors = dynamic_cast<const ConfigOptionStrings *>(cfg.option("filament_colour"));
    const auto *filament_ids    = dynamic_cast<const ConfigOptionStrings *>(cfg.option("filament_ids"));
    const std::vector<int> maps = filament_map();
    json filaments = json::array();
    for (FilamentInfo &info : plate->slice_filaments_info) {
        std::string display_type;
        info.type        = cfg.get_filament_type(display_type, info.id);
        info.filament_id = filament_ids != nullptr ? filament_ids->get_at(size_t(info.id)) : std::string();
        info.color       = filament_colors != nullptr ? filament_colors->get_at(size_t(info.id)) : std::string("#FFFFFF");
        boxes.filament_ids.push_back(info.id);
        boxes.filament_colors.push_back(info.color);

        json jf;
        jf["index"]       = info.id;
        jf["type"]        = info.type;
        jf["color"]       = info.color;
        jf["id"]          = info.filament_id;
        jf["used_g"]      = info.used_g;
        jf["used_m"]      = info.used_m;
        jf["for_object"]  = info.used_for_object;
        jf["for_support"] = info.used_for_support;
        jf["preset"]      = size_t(info.id) < bundle->filament_presets.size() ? bundle->filament_presets[size_t(info.id)] : std::string();
        jf["extruder"]    = size_t(info.id) < maps.size() ? maps[size_t(info.id)] : 1;
        filaments.push_back(std::move(jf));
    }

    // --- write the container ---
    const std::string tmp_path = output_path + ".part";
    boost::system::error_code ec;
    fs::remove(tmp_path, ec);

    StoreParams params;
    params.path                    = tmp_path.c_str();
    params.model                   = &model;
    params.plate_data_list         = plates;
    params.export_plate_idx        = 0;
    params.config                  = &cfg;
    params.thumbnail_data          = {&thumb};
    params.no_light_thumbnail_data = {&thumb_no_light};
    params.top_thumbnail_data      = {&thumb_top};
    params.pick_thumbnail_data     = {&thumb_pick};
    params.id_bboxes               = {&boxes};
    params.strategy = SaveStrategy::Silence | SaveStrategy::SkipModel | SaveStrategy::WithGcode | SaveStrategy::SkipAuxiliary | SaveStrategy::Zip64;

    bool stored = false;
    try {
        stored = store_bbs_3mf(params);
    } catch (const std::exception &e) {
        fs::remove(tmp_path, ec);
        throw Error(std::string("Writing the print file failed: ") + e.what(), "export");
    }
    if (!stored) {
        fs::remove(tmp_path, ec);
        throw Error("Writing the print file failed.", "export");
    }
    fs::rename(tmp_path, output_path, ec);
    if (ec) {
        fs::remove(tmp_path, ec);
        throw Error("Writing the print file failed: " + ec.message(), "export");
    }
    return filaments;
}

// ---------------------------------------------------------------------------------------
// pictures of the plates
// ---------------------------------------------------------------------------------------

std::vector<uint8_t> Engine::Impl::plate_picture(int plate, int width, int height, int view) const
{
    std::vector<std::string> colors;
    if (const auto *opt = project_config().option<ConfigOptionStrings>("filament_colour"))
        colors = opt->values;
    PreviewScene scene;
    build_preview_scene(model, colors, [this, plate](const ModelInstance &instance) {
        return lies_on(&instance, plate) && instance.printable && instance.get_object()->printable;
    }, scene);
    ThumbnailData picture;
    render_thumbnail(picture, unsigned(width), unsigned(height), scene.meshes, bed().volume_box(), view == 1 ? RasterView::Top : RasterView::Iso,
                     RasterMode::Lit);
    // (the renderer writes the bottom row first)
    std::vector<uint8_t> out(picture.pixels.size());
    const size_t         row = size_t(width) * 4;
    for (size_t y = 0; y < size_t(height) && (y + 1) * row <= picture.pixels.size(); ++y)
        std::copy_n(picture.pixels.begin() + long((size_t(height) - 1 - y) * row), row, out.begin() + long(y * row));
    return out;
}

// ---------------------------------------------------------------------------------------
// slicing
// ---------------------------------------------------------------------------------------

void Engine::Impl::invalidate_slice()
{
    sliced_plate = -1;
    toolpaths.clear();
    gcode_result.reset();
    {
        // The slicer starts anew as well: nothing of what it has kept fits another printer.
        std::lock_guard<std::mutex> lock(print_mutex);
        print.reset();
    }
    boost::system::error_code ec;
    fs::remove(fs::path(tmp_dir) / "plate_1.gcode", ec);
}

std::string Engine::slice(const std::string &output_path, const ProgressFn &progress)
{
    p->require_init();
    Impl &d = *p;

    if (d.instances_on(d.current_plate).empty())
        throw Error("The plate is empty.", "empty_plate");
    d.sliced_plate = -1;

    d.toolpaths.clear();
    d.clamp_object_filaments();
    d.update_volume_state();
    {
        std::string outside;
        size_t      printable = 0;
        for (const ModelObject *object : d.model.objects) {
            bool object_outside = false;
            for (const ModelInstance *instance : object->instances) {
                if (!d.lies_on(instance, d.current_plate))
                    continue;
                if (instance->print_volume_state != ModelInstancePVS_Inside)
                    object_outside = true;
                else if (instance->is_printable())
                    ++printable;
            }
            if (object_outside)
                outside += (outside.empty() ? "" : ", ") + object->name;
        }
        if (!outside.empty())
            throw Error(translate("An object is layed over the boundary of plate.") + " (" + outside + ")", "outside_plate");
        if (printable == 0)
            throw Error("The plate is empty.", "empty_plate");
    }
    d.check_filament_nozzles();

    d.place_wipe_tower();
    DynamicPrintConfig config = d.build_print_config();
    // The slicer reads the position of the prime tower of plate 0: that of the current plate goes there.
    use_tower_of_plate(config, d.current_plate);
    const DynamicPrintConfig flat        = d.build_flat_config();
    const std::uint64_t      fingerprint = d.slice_fingerprint(d.current_plate);

    // The copies on the other plates are not part of this slice: the slicer leaves out what is not printable.
    struct OtherPlates
    {
        std::vector<ModelInstance *> hidden;
        ~OtherPlates()
        {
            for (ModelInstance *instance : hidden)
                instance->printable = true;
        }
    } other_plates;
    for (ModelObject *object : d.model.objects)
        for (ModelInstance *instance : object->instances)
            if (instance->printable && !d.lies_on(instance, d.current_plate)) {
                instance->printable = false;
                other_plates.hidden.push_back(instance);
            }

    // Height ranges are printed with a layer height that the nozzles printing them can print (see
    // fit_layer_ranges()); the objects keep the heights that their author gave them.
    struct FittedRanges
    {
        std::vector<std::pair<ModelObject *, t_layer_config_ranges>> authored;
        ~FittedRanges()
        {
            for (auto &[object, ranges] : authored)
                object->layer_config_ranges = std::move(ranges);
        }
    } fitted_ranges;
    for (ModelObject *object : d.model.objects) {
        if (object->layer_config_ranges.empty() || d.copies_on(*object, d.current_plate).empty())
            continue;
        t_layer_config_ranges ranges = object->layer_config_ranges;
        if (!d.fit_layer_ranges(*object, ranges))
            continue;
        fitted_ranges.authored.emplace_back(object, std::move(object->layer_config_ranges));
        object->layer_config_ranges = std::move(ranges);
    }

    // From here on cancel() has something to stop.
    {
        std::lock_guard<std::mutex> lock(d.print_mutex);
        if (!d.print)
            d.print = std::make_unique<Print>();
        d.print->restart();
        d.cancel_requested = false;
        d.slicing          = true;
    }
    struct Busy
    {
        Impl &d;
        ~Busy()
        {
            std::lock_guard<std::mutex> lock(d.print_mutex);
            d.slicing = false;
            if (d.print) {
                d.print->set_status_silent();
                d.print->restart();
            }
        }
    } busy{d};
    Print &print = *d.print;

    auto check_canceled = [&d]() {
        if (d.cancel_requested.load())
            throw Error("Slicing was canceled.", "canceled");
    };

    std::mutex progress_mutex; // the engine reports its status from worker threads, too
    auto       report = [&](int percent, const std::string &text) {
        if (!progress)
            return;
        std::lock_guard<std::mutex> lock(progress_mutex);
        progress(percent, text);
    };
    print.set_status_callback([&](const PrintBase::SlicingStatus &status) {
        // Warnings are read from the state of the slicing steps once the slicer is done.
        if (status.flags & (PrintBase::SlicingStatus::UPDATE_PRINT_STEP_WARNINGS | PrintBase::SlicingStatus::UPDATE_PRINT_OBJECT_STEP_WARNINGS))
            return;
        report(status.percent < 0 ? -1 : std::min(status.percent, 100) * ENGINE_PROGRESS_SHARE / 100, status.text);
    });

    std::vector<std::string> warnings;
    const std::string        gcode_path = (fs::path(d.tmp_dir) / "plate_1.gcode").string();
    try {
        print.set_plate_index(0);
        print.set_plate_origin(Vec3d::Zero());
        print.apply(d.model, config);
        // The G-code is always written anew, so that statistics and preview belong to this run.
        print.set_gcode_file_invalidated();
        Model::setExtruderParams(flat, int(d.filament_count()));
        Model::setPrintSpeedTable(flat, print.config());
        print.set_BBL_Printer(d.bundle->printers.get_edited_preset().is_bbl_vendor_preset(d.bundle.get()));

        if (print.empty())
            throw Error("The plate is empty.", "empty_plate");

        std::vector<StringObjectException>     validation_warnings;
        Polygons                               collision_polygons;
        std::vector<std::pair<Polygon, float>> height_polygons;
        const StringObjectException            problem = print.validate(&validation_warnings, &collision_polygons, &height_polygons);
        if (!problem.string.empty())
            throw Error(problem.string, "validation");
        for (const StringObjectException &warning : validation_warnings)
            add_unique(warnings, warning.string);

        check_canceled();
        d.gcode_result.reset();
        print.process();
        check_canceled();
        print.export_gcode(gcode_path, &d.gcode_result, nullptr);
    } catch (const Error &) {
        throw;
    } catch (const CanceledException &) {
        throw Error("Slicing was canceled.", "canceled");
    } catch (const std::exception &e) {
        if (print.canceled() || d.cancel_requested.load())
            throw Error("Slicing was canceled.", "canceled");
        throw Error(e.what(), "slicing");
    }
    check_canceled();

    // --- results ---
    report(ENGINE_PROGRESS_SHARE + 1, translate("Generating G-code"));
    collect_step_warnings(print, warnings);
    std::vector<std::string>                                     errors;
    std::map<std::string, std::pair<std::string, std::string>> warning_codes;
    collect_result_messages(d.gcode_result, d.extruder_count(), d.nozzle_names(), errors, warnings, warning_codes);

    d.build_toolpaths();
    // The raw move list is by far the largest part of the result; only the compact copy is kept.
    std::vector<GCodeProcessorResult::MoveVertex>().swap(d.gcode_result.moves);
    std::vector<size_t>().swap(d.gcode_result.lines_ends);
    check_canceled();

    report(ENGINE_PROGRESS_SHARE + 3, translate("Exporting 3mf file"));
    json filaments;
    try {
        filaments = d.export_3mf(output_path);
    } catch (const Error &) {
        throw;
    } catch (const std::exception &e) {
        throw Error(std::string("Writing the print file failed: ") + e.what(), "export");
    }

    const PrintEstimatedStatistics       &estimate = d.gcode_result.print_statistics;
    const PrintEstimatedStatistics::Mode &normal   = estimate.modes[size_t(PrintEstimatedStatistics::ETimeMode::Normal)];
    const PrintStatistics                &ps       = print.print_statistics();

    json out;
    out["output"]             = output_path;
    boost::system::error_code ec;
    const auto                size = fs::file_size(output_path, ec);
    out["size"]               = ec ? 0 : uint64_t(size);
    out["time_s"]             = int(std::lround(normal.time));
    out["prepare_time_s"]     = int(std::lround(normal.prepare_time));
    out["first_layer_time_s"] = int(std::lround(d.gcode_result.initial_layer_time));
    out["layers"]             = d.toolpaths.layer_z.size();
    out["height"]             = d.toolpaths.layer_z.empty() ? 0.f : *std::max_element(d.toolpaths.layer_z.begin(), d.toolpaths.layer_z.end());
    out["weight_g"]           = ps.total_weight;
    out["length_m"]           = ps.total_used_filament / 1000.;
    out["cost"]               = ps.total_cost;
    out["filament_changes"]   = estimate.total_filament_changes;
    out["filaments"]          = std::move(filaments);

    // Kinds of extrusions that occur, for the legend of the layer preview.
    {
        bool present[256] = {false};
        for (uint8_t role : d.toolpaths.roles)
            present[role] = true;
        json roles = json::array();
        for (int role = 0; role < int(erCount); ++role) {
            if (!present[role])
                continue;
            float time = 0.f;
            for (const auto &entry : normal.roles_times)
                if (int(entry.first) == role)
                    time = entry.second;
            roles.push_back({{"id", role}, {"name", translate(ExtrusionEntity::role_to_string(ExtrusionRole(role)))}, {"time_s", time}});
        }
        out["roles"] = std::move(roles);
    }

    out["warnings"]         = warnings;
    {
        // the same warnings with what identifies them independently of the language, where the engine has that
        json details = json::array();
        for (const std::string &text : warnings) {
            const auto code = warning_codes.find(text);
            details.push_back({{"text", text},
                               {"key", code != warning_codes.end() ? code->second.first : std::string()},
                               {"code", code != warning_codes.end() ? code->second.second : std::string()}});
        }
        out["warning_details"] = std::move(details);
    }
    out["errors"]           = errors;
    out["printable"]        = errors.empty();
    out["bed_type"]         = bed_type_to_gcode_string(print.config().curr_bed_type.value);
    out["printer"]          = d.bundle->printers.get_selected_preset_name();
    out["printer_model"]    = d.printer_config().opt_string("printer_model");
    out["printer_model_id"] = d.bundle->printers.get_edited_preset().get_printer_type(d.bundle.get());
    out["support_used"]     = print.is_support_used();
    out["wipe_tower"]       = print.has_wipe_tower();
    out["filament_map"]     = d.filament_map();
    if (const auto *opt = d.printer_config().option<ConfigOptionFloatsNullable>("nozzle_diameter"); opt != nullptr && !opt->values.empty())
        out["nozzle_diameter"] = opt->values.front();

    d.sliced_plate       = d.current_plate;
    d.sliced_fingerprint = fingerprint;
    report(100, "");
    return out.dump();
}

void Engine::cancel()
{
    std::lock_guard<std::mutex> lock(p->print_mutex);
    if (p->slicing && p->print) {
        p->cancel_requested = true;
        p->print->cancel();
    }
}

const ToolpathData &Engine::toolpaths() const { return p->toolpaths; }

void Engine::release_toolpaths() { p->toolpaths.clear(); }

} // namespace slicy
