// Engine: slicing the plates, what a print file records about a slice, and the pictures of the plates.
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

// The slicer reads the prime tower of the plate that it slices from its entry in wipe_tower_x / wipe_tower_y
// (Print::set_plate_index()). The lists get that position for every plate up to this one: what the other plates
// have does not belong to this slice.
void use_tower_of_plate_at(DynamicPrintConfig &config, int plate)
{
    const size_t count = size_t(std::max(plate, 0)) + 1;
    for (const char *key : {"wipe_tower_x", "wipe_tower_y"})
        if (auto *opt = config.option<ConfigOptionFloats>(key); opt != nullptr && !opt->values.empty()) {
            // a copy: assign() must not get a reference into the vector that it fills
            const double value = opt->values[std::min(count - 1, opt->values.size() - 1)];
            opt->values.assign(count, value);
        }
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
// what a print file records about a slice
// ---------------------------------------------------------------------------------------

DynamicPrintConfig Engine::Impl::print_file_config() const
{
    DynamicPrintConfig cfg = bundle->full_config_for_3mf();
    apply_filament_overrides(cfg);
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
    return cfg;
}

namespace {

// What a print file records about the slice that `print` and `result` hold, as Bambu Studio collects it for a sliced
// plate (PartPlateList::store_to_3mf_structure(), Plater::export_3mf()). The filaments get their material, id and
// colour from `cfg`. What depends on the plate's place in the file is filled in when the file is written.
std::unique_ptr<PlateData> plate_record(Print &print, GCodeProcessorResult &result, const PlateBBoxData &boxes, DynamicPrintConfig &cfg)
{
    auto plate = std::make_unique<PlateData>();
    const PrintEstimatedStatistics::Mode &normal = result.print_statistics.modes[size_t(PrintEstimatedStatistics::ETimeMode::Normal)];
    plate->is_sliced_valid          = true;
    plate->gcode_prediction         = std::to_string(int(normal.time));
    plate->toolpath_outside         = result.toolpath_outside;
    plate->timelapse_warning_code   = result.timelapse_warning_code;
    plate->is_label_object_enabled  = result.label_object_enabled;
    plate->limit_filament_maps      = result.limit_filament_maps;
    plate->layer_filaments          = result.layer_filaments;
    plate->filament_change_sequence = result.filament_change_sequence;
    plate->nozzle_change_sequence   = result.nozzle_change_sequence;
    plate->optimal_assignment       = result.optimal_assignment;
    plate->pause_printing           = result.pause_printing;
    plate->first_layer_time         = std::to_string(boxes.first_layer_time);
    const PrintStatistics &ps = print.print_statistics();
    if (ps.total_weight != 0.)
        plate->gcode_weight = (boost::format("%.2f") % ps.total_weight).str();
    plate->is_support_used                = print.is_support_used();
    plate->support_material_on_wipe_tower = print.support_material_on_wipe_tower();
    plate->parse_filament_info(&result);

    const auto *filament_colors = dynamic_cast<const ConfigOptionStrings *>(cfg.option("filament_colour"));
    const auto *filament_ids    = dynamic_cast<const ConfigOptionStrings *>(cfg.option("filament_ids"));
    for (FilamentInfo &info : plate->slice_filaments_info) {
        std::string display_type;
        info.type        = cfg.get_filament_type(display_type, info.id);
        info.filament_id = filament_ids != nullptr ? filament_ids->get_at(size_t(info.id)) : std::string();
        info.color       = filament_colors != nullptr ? filament_colors->get_at(size_t(info.id)) : std::string("#FFFFFF");
    }
    return plate;
}

// The filament usage of the summary, as the print file records it.
json filaments_json(const PlateData &record, const std::vector<std::string> &presets, const std::vector<int> &maps)
{
    json filaments = json::array();
    for (const FilamentInfo &info : record.slice_filaments_info) {
        json jf;
        jf["index"]       = info.id;
        jf["type"]        = info.type;
        jf["color"]       = info.color;
        jf["id"]          = info.filament_id;
        jf["used_g"]      = info.used_g;
        jf["used_m"]      = info.used_m;
        jf["for_object"]  = info.used_for_object;
        jf["for_support"] = info.used_for_support;
        jf["preset"]      = size_t(info.id) < presets.size() ? presets[size_t(info.id)] : std::string();
        jf["extruder"]    = size_t(info.id) < maps.size() ? maps[size_t(info.id)] : 1;
        filaments.push_back(std::move(jf));
    }
    return filaments;
}

json nozzle_json(const MultiNozzleUtils::NozzleInfo &nozzle)
{
    return {{"diameter", nozzle.diameter}, {"volume_type", int(nozzle.volume_type)}, {"extruder_id", nozzle.extruder_id}, {"group_id", nozzle.group_id}};
}

} // namespace

json nozzle_grouping_json(const GCodeProcessorResult &result)
{
    // DevSliceContext::CreateFromNormal() takes these from the G-code result of the plate.
    const std::shared_ptr<MultiNozzleUtils::NozzleGroupResultBase> &group = result.nozzle_group_result;
    if (!group)
        return nullptr;
    json used = json::array();
    for (const MultiNozzleUtils::NozzleInfo &nozzle : group->get_used_nozzles_in_extruder())
        used.push_back(nozzle_json(nozzle));
    json by_filament = json::object();
    for (unsigned int filament : group->get_used_filaments()) {
        json nozzles = json::array();
        for (const MultiNozzleUtils::NozzleInfo &nozzle : group->get_nozzles_for_filament(int(filament)))
            nozzles.push_back(nozzle_json(nozzle));
        by_filament[std::to_string(filament)] = std::move(nozzles);
    }
    json out;
    out["used_logic_nozzles"]         = std::move(used);
    out["nozzles_by_filament"]        = std::move(by_filament);
    out["filament_change_sequence"]   = result.filament_change_sequence;
    out["support_dynamic_nozzle_map"] = group->is_support_dynamic_nozzle_map();
    return out;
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

void Engine::Impl::print_file_pictures(int plate, const std::vector<std::string> &colors, ThumbnailData &iso, ThumbnailData &no_light,
                                       ThumbnailData &top, ThumbnailData &pick) const
{
    PreviewScene scene;
    build_preview_scene(model, colors, [this, plate](const ModelInstance &instance) {
        return lies_on(&instance, plate) && instance.is_printable();
    }, scene);
    const BoundingBoxf3 plate_box = bed().volume_box();
    render_thumbnail(iso, PREVIEW_SIZE, PREVIEW_SIZE, scene.meshes, plate_box, RasterView::Iso, RasterMode::Lit);
    render_thumbnail(no_light, PREVIEW_SIZE, PREVIEW_SIZE, scene.meshes, plate_box, RasterView::Iso, RasterMode::NoLight);
    render_thumbnail(top, PREVIEW_SIZE, PREVIEW_SIZE, scene.meshes, plate_box, RasterView::Top, RasterMode::Lit);
    render_thumbnail(pick, PREVIEW_SIZE, PREVIEW_SIZE, scene.meshes, plate_box, RasterView::Top, RasterMode::Pick);
}

// ---------------------------------------------------------------------------------------
// slicing
// ---------------------------------------------------------------------------------------

PlateSlice::~PlateSlice()
{
    if (!gcode_path.empty()) {
        boost::system::error_code ec;
        fs::remove(fs::path(gcode_path), ec);
    }
}

Engine::Impl::CancelableCall::CancelableCall(Impl &d) : m_d(d)
{
    std::lock_guard<std::mutex> lock(d.print_mutex);
    d.cancelable       = true;
    d.cancel_requested = false;
}

Engine::Impl::CancelableCall::~CancelableCall()
{
    std::lock_guard<std::mutex> lock(m_d.print_mutex);
    m_d.cancelable = false;
}

void Engine::Impl::check_canceled(const char *message) const
{
    if (cancel_requested.load())
        throw Error(message != nullptr ? message : "Slicing was canceled.", "canceled");
}

void Engine::Impl::invalidate_slice()
{
    for (PlateInfo &info : plates)
        info.slice.reset();
    toolpaths.clear();
    toolpaths_of.reset();
    gcode_result.reset();
    {
        // The slicer starts anew as well: nothing of what it has kept fits another printer.
        std::lock_guard<std::mutex> lock(print_mutex);
        print.reset();
    }
    // (the name that the G-code of a slice had before the plates kept their slices)
    boost::system::error_code ec;
    fs::remove(fs::path(tmp_dir) / "plate_1.gcode", ec);
}

std::shared_ptr<PlateSlice> Engine::Impl::slice_of(int plate) const
{
    if (plate < 0 || plate >= plate_count() || !plates[size_t(plate)].slice)
        return nullptr;
    return slice_of(plate, config_fingerprint());
}

std::shared_ptr<PlateSlice> Engine::Impl::slice_of(int plate, std::uint64_t config_part) const
{
    if (plate < 0 || plate >= plate_count())
        return nullptr;
    const std::shared_ptr<PlateSlice> &slice = plates[size_t(plate)].slice;
    if (!slice || slice->fingerprint != slice_fingerprint(plate, config_part))
        return nullptr;
    // A slice whose G-code has gone (removed from outside the engine) can be neither shown nor written: the plate is
    // sliced again.
    boost::system::error_code ec;
    if (slice->sliced() && !fs::is_regular_file(slice->gcode_path, ec))
        return nullptr;
    return slice;
}

int Engine::Impl::toolpaths_plate() const
{
    if (!toolpaths_of)
        return -1;
    for (int i = 0; i < plate_count(); ++i)
        if (plates[size_t(i)].slice == toolpaths_of)
            return i;
    return -1;
}

json Engine::Impl::slice_plate(int plate, const std::string &output_path, const ProgressFn &progress, bool keep_toolpaths)
{
    Impl &d = *this;
    // Tool paths in memory that belong to the plate's last slice are of no use anymore.
    if (keep_toolpaths || (d.toolpaths_of && d.toolpaths_of == d.plates[size_t(plate)].slice)) {
        d.toolpaths.clear();
        d.toolpaths_of.reset();
    }
    d.plates[size_t(plate)].slice.reset();
    if (d.instances_on(plate).empty())
        throw Error(translate("The plate is empty."), "empty_plate");

    d.clamp_object_filaments();
    d.update_volume_state();
    d.place_wipe_tower();
    const std::uint64_t fingerprint = d.slice_fingerprint(plate);

    // A plate that cannot be sliced keeps the reason while it stays the same, if slicing it again would fail the same
    // way: the checks before the slicer runs depend on nothing else. What may pass (a full disk, a file that cannot be
    // written, cancel, memory) is not kept, so that the plate is sliced again (Bambu Studio checks and slices a plate
    // whose last slice failed again as well).
    auto failed = [&d, plate, fingerprint](const Error &e) {
        if (e.code() != "validation" && e.code() != "outside_plate" && e.code() != "empty_plate")
            return;
        auto result           = std::make_shared<PlateSlice>();
        result->fingerprint   = fingerprint;
        result->error_code    = e.code();
        result->error_message = e.what();
        d.plates[size_t(plate)].slice = std::move(result);
    };

    try {
        std::string outside;
        size_t      printable = 0;
        for (const ModelObject *object : d.model.objects) {
            bool object_outside = false;
            for (const ModelInstance *instance : object->instances) {
                if (!d.lies_on(instance, plate))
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
            throw Error(translate("The plate is empty."), "empty_plate");
        d.check_filament_nozzles(plate);
    } catch (const Error &e) {
        failed(e);
        throw;
    }

    DynamicPrintConfig config = d.build_print_config();
    use_tower_of_plate_at(config, plate);
    const DynamicPrintConfig flat = d.build_flat_config();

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
            if (instance->printable && !d.lies_on(instance, plate)) {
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
        if (object->layer_config_ranges.empty())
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
        d.slicing = true;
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
    // Every slice writes its own file: a plate keeps its G-code while its slice is valid.
    const std::string gcode_path = (fs::path(d.tmp_dir) / ("slice_" + std::to_string(++d.gcode_serial) + ".gcode")).string();
    auto              result     = std::make_shared<PlateSlice>();
    result->fingerprint          = fingerprint;
    result->gcode_path           = gcode_path;
    try {
        try {
            // (the copies stand on their plate at its own coordinates, so its origin is that of the bed)
            print.set_plate_index(plate);
            print.set_plate_origin(Vec3d::Zero());
            {
                // what is planned at the layers of this plate, and of no other
                const OnePlateLayerChanges only(d.model, plate);
                print.apply(d.model, config);
            }
            // The G-code is always written anew, so that statistics and preview belong to this run.
            print.set_gcode_file_invalidated();
            Model::setExtruderParams(flat, int(d.filament_count()));
            Model::setPrintSpeedTable(flat, print.config());
            print.set_BBL_Printer(d.bundle->printers.get_edited_preset().is_bbl_vendor_preset(d.bundle.get()));

            if (print.empty())
                throw Error(translate("The plate is empty."), "empty_plate");

            std::vector<StringObjectException>     validation_warnings;
            Polygons                               collision_polygons;
            std::vector<std::pair<Polygon, float>> height_polygons;
            const StringObjectException            problem = print.validate(&validation_warnings, &collision_polygons, &height_polygons);
            if (!problem.string.empty())
                throw Error(problem.string, "validation");
            for (const StringObjectException &warning : validation_warnings)
                add_unique(warnings, warning.string);

            d.check_canceled();
            d.gcode_result.reset();
            print.process();
            d.check_canceled();
            print.export_gcode(gcode_path, &d.gcode_result, nullptr);
        } catch (const Error &) {
            throw;
        } catch (const CanceledException &) {
            throw Error("Slicing was canceled.", "canceled");
        } catch (const std::bad_alloc &) {
            throw Error(translate("Out of memory"), "memory");
        } catch (const std::exception &e) {
            if (print.canceled() || d.cancel_requested.load())
                throw Error("Slicing was canceled.", "canceled");
            throw Error(e.what(), "slicing");
        }
        d.check_canceled();
    } catch (const Error &e) {
        failed(e);
        throw;
    }

    // --- results ---
    report(ENGINE_PROGRESS_SHARE + 1, translate("Generating G-code"));
    collect_step_warnings(print, warnings);
    std::vector<std::string>                                     errors;
    std::map<std::string, std::pair<std::string, std::string>> warning_codes;
    collect_result_messages(d.gcode_result, d.extruder_count(), d.nozzle_names(), errors, warnings, warning_codes);

    // What a print file records about the slice, while the slicer still has it.
    DynamicPrintConfig file_config = d.print_file_config();
    result->first_layer = first_layer_boxes(print, d.gcode_result);
    result->record      = plate_record(print, d.gcode_result, result->first_layer, file_config);

    ToolpathData  scratch;
    ToolpathData &tp = keep_toolpaths ? d.toolpaths : scratch;
    slicy::build_toolpaths(d.gcode_result.moves, tp);
    // The raw move list is by far the largest part of the result; only the compact copy is kept.
    std::vector<GCodeProcessorResult::MoveVertex>().swap(d.gcode_result.moves);
    std::vector<size_t>().swap(d.gcode_result.lines_ends);
    d.check_canceled();

    const PrintEstimatedStatistics       &estimate = d.gcode_result.print_statistics;
    const PrintEstimatedStatistics::Mode &normal   = estimate.modes[size_t(PrintEstimatedStatistics::ETimeMode::Normal)];
    const PrintStatistics                &ps       = print.print_statistics();

    json out;
    out["time_s"]             = int(std::lround(normal.time));
    out["prepare_time_s"]     = int(std::lround(normal.prepare_time));
    out["first_layer_time_s"] = int(std::lround(d.gcode_result.initial_layer_time));
    out["layers"]             = tp.layer_z.size();
    out["height"]             = tp.layer_z.empty() ? 0.f : *std::max_element(tp.layer_z.begin(), tp.layer_z.end());
    out["weight_g"]           = ps.total_weight;
    out["length_m"]           = ps.total_used_filament / 1000.;
    out["cost"]               = ps.total_cost;
    out["filament_changes"]   = estimate.total_filament_changes;
    out["pauses"]             = d.gcode_result.pause_printing.size();
    out["filaments"]          = filaments_json(*result->record, d.bundle->filament_presets, d.filament_map());

    // Kinds of extrusions that occur, for the legend of the layer preview.
    {
        bool present[256] = {false};
        for (uint8_t role : tp.roles)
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
    out["nozzle_grouping"] = nozzle_grouping_json(d.gcode_result);

    // The slice belongs to the plate from now on, also if its print file cannot be written: export_plates() can write
    // it then. So that a slice() that ends as canceled has no result, the file is written without a cancel point, as
    // the engine has always written it.
    result->summary              = out;
    d.plates[size_t(plate)].slice = result;
    if (keep_toolpaths)
        d.toolpaths_of = result;

    if (!output_path.empty()) {
        report(ENGINE_PROGRESS_SHARE + 3, translate("Exporting 3mf file"));
        try {
            // (the height ranges of the objects are still those that were sliced: the slice is valid, but the
            // fingerprint of the plate would not say so before they are back)
            d.write_print_file(output_path, {{plate, result}}, PrintFileLayout::OnePlate, nullptr, false);
        } catch (const Error &) {
            throw;
        } catch (const std::exception &e) {
            throw Error(translate("The print file could not be written") + ": " + e.what(), "export");
        }
        boost::system::error_code ec;
        const auto                size = fs::file_size(output_path, ec);
        out["output"]                  = output_path;
        out["size"]                    = ec ? 0 : uint64_t(size);
    }
    report(100, "");
    return out;
}

std::string Engine::slice(const std::string &output_path, const ProgressFn &progress)
{
    p->require_init();
    p->refuse_while_painting();
    Impl::CancelableCall call(*p);
    return p->slice_plate(p->current_plate, output_path, progress, true).dump();
}

std::string Engine::slice_all(const ProgressFn &progress)
{
    p->require_init();
    p->refuse_while_painting();
    Impl          &d = *p;
    Impl::CancelableCall call(d);

    std::vector<int> todo;
    for (int i = 0; i < d.plate_count(); ++i)
        if (!d.instances_on(i).empty())
            todo.push_back(i);
    if (todo.empty())
        throw Error(translate("The plate is empty."), "empty_plate");

    const int n       = int(todo.size());
    json      entries = json::array();
    json      printable = json::array();
    for (int k = 0; k < n; ++k) {
        const int   plate = todo[size_t(k)];
        std::string title = translate("Slicing Plate %d");
        try {
            title = (boost::format(title) % (plate + 1)).str();
        } catch (const std::exception &) {
            title = "Slicing Plate " + std::to_string(plate + 1);
        }
        title += " (" + std::to_string(k + 1) + "/" + std::to_string(n) + ")";
        auto report = [&progress, &title, k, n](int percent, const std::string &text) {
            if (progress)
                progress(percent < 0 ? -1 : (k * 100 + std::clamp(percent, 0, 100)) / n, text.empty() ? title : title + ": " + text);
        };
        d.check_canceled();
        report(0, std::string());

        json entry;
        entry["plate"] = plate;
        // As Bambu Studio does, a plate whose slice is still valid is not sliced again. A kept reason why the plate
        // cannot be sliced is given again without slicing: it is what slicing would give (see slice_plate()).
        std::shared_ptr<PlateSlice> slice = d.slice_of(plate);
        json                        error;
        if (!slice) {
            try {
                d.slice_plate(plate, std::string(), report, plate == d.current_plate);
            } catch (const Error &e) {
                if (e.code() == "canceled" || e.code() == "memory")
                    throw;
                // (the reason, also where the plate does not keep it)
                error = {{"code", e.code()}, {"message", e.what()}};
            }
            slice = d.plates[size_t(plate)].slice;
        }
        entry["summary"] = slice && slice->sliced() ? slice->summary : json();
        if (slice && !slice->error_code.empty())
            entry["error"] = {{"code", slice->error_code}, {"message", slice->error_message}};
        else
            entry["error"] = slice && slice->sliced() ? json() : error;
        if (slice && slice->printable())
            printable.push_back(plate);
        entries.push_back(std::move(entry));
        report(100, std::string());
    }

    json out;
    out["plates"]    = std::move(entries);
    out["printable"] = std::move(printable);
    return out.dump();
}

void Engine::cancel()
{
    std::lock_guard<std::mutex> lock(p->print_mutex);
    if (p->cancelable) {
        p->cancel_requested = true;
        if (p->slicing && p->print)
            p->print->cancel();
    }
}

const ToolpathData &Engine::toolpaths() const { return p->toolpaths; }

void Engine::release_toolpaths()
{
    p->toolpaths.clear();
    p->toolpaths_of.reset();
}

} // namespace slicy
