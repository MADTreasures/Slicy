// Engine: the objects on the plate (import, placement, arrangement).
#include "engine_impl.hpp"
#include "step.hpp"
#include "translations.hpp"

#include <algorithm>
#include <cmath>
#include <cstdlib>
#include <limits>

#include <boost/algorithm/string.hpp>
#include <boost/filesystem.hpp>
#include <boost/format.hpp>
#include <boost/log/trivial.hpp>

#include "libslic3r/Arrange.hpp"
#include "libslic3r/ClipperUtils.hpp"
#include "libslic3r/GCode/WipeTower.hpp"
#include "libslic3r/Geometry.hpp"
#include "libslic3r/LocalesUtils.hpp"
#include "libslic3r/ModelArrange.hpp"
#include "libslic3r/Orient.hpp"
#include "libslic3r/Semver.hpp"

namespace slicy {

using namespace Slic3r;
namespace fs = boost::filesystem;

namespace {

// Distance that the engine keeps between the prime tower and the plate border.
const double WIPE_TOWER_BORDER = 15.;
// Bambu Studio lays the plates of a project out in a grid with this gap (relative to the plate size).
const double PLATE_GAP = 1. / 5.;

// A rectangle of the plate that the prime tower has to keep clear of.
struct TowerObstacle
{
    Vec2d min, max;
};

// Gap that the prime tower keeps from what it has to keep clear of, and the overlap that does not count (Bambu
// Studio: WIPE_TOWER_ARRANGE_GAP, WIPE_TOWER_OVERLAP_EPS).
const double TOWER_OBSTACLE_GAP = 1.;
const double TOWER_OVERLAP_EPS  = 1e-3;

// Port of Bambu Studio's avoid_wipe_tower_with_brim_footprint() / avoid_forbidden_regions_for_wipe_tower(): the
// tower (corner x, y, size w x h) with its brim footprint (twice the brim) is moved out of the first rectangle it
// overlaps, by the shortest of the four straight pushes that keeps the corner within [x_min, x_max] x [y_min, y_max]
// and leaves it clear of every rectangle. If none does, it stays where it is (the slicer then refuses it).
void avoid_tower_obstacles(double &x, double &y, double w, double h, double x_min, double x_max, double y_min, double y_max,
                           const std::vector<TowerObstacle> &obstacles, double brim)
{
    if (obstacles.empty())
        return;
    const double expand = 2. * std::max(0., brim);
    const double ax = x - expand, ay = y - expand, aw = w + 2. * expand, ah = h + 2. * expand;
    const double lo_x = x_min - expand, hi_x = std::max(lo_x, x_max - expand);
    const double lo_y = y_min - expand, hi_y = std::max(lo_y, y_max - expand);
    auto overlaps = [aw, ah](double cx, double cy, const TowerObstacle &o) {
        return cx < o.max.x() + TOWER_OBSTACLE_GAP - TOWER_OVERLAP_EPS && cx + aw > o.min.x() - TOWER_OBSTACLE_GAP + TOWER_OVERLAP_EPS &&
               cy < o.max.y() + TOWER_OBSTACLE_GAP - TOWER_OVERLAP_EPS && cy + ah > o.min.y() - TOWER_OBSTACLE_GAP + TOWER_OVERLAP_EPS;
    };
    for (const TowerObstacle &anchor : obstacles) {
        if (!overlaps(ax, ay, anchor))
            continue;
        // +x, -x, +y, -y: how far the corner may go, and how far it has to go to clear this rectangle
        const double reach[4] = {hi_x - ax, ax - lo_x, hi_y - ay, ay - lo_y};
        const double need[4]  = {anchor.max.x() + TOWER_OBSTACLE_GAP - ax, ax + aw - (anchor.min.x() - TOWER_OBSTACLE_GAP),
                                 anchor.max.y() + TOWER_OBSTACLE_GAP - ay, ay + ah - (anchor.min.y() - TOWER_OBSTACLE_GAP)};
        int order[4] = {0, 1, 2, 3};
        std::stable_sort(order, order + 4, [&need](int a, int b) { return need[a] < need[b]; });
        for (const int d : order) {
            if (need[d] <= 1e-9 || need[d] > reach[d] + 1e-9)
                continue;
            const double cx = ax + (d == 0 ? need[d] : d == 1 ? -need[d] : 0.);
            const double cy = ay + (d == 2 ? need[d] : d == 3 ? -need[d] : 0.);
            if (std::none_of(obstacles.begin(), obstacles.end(), [&](const TowerObstacle &o) { return overlaps(cx, cy, o); })) {
                x = cx + expand;
                y = cy + expand;
                return;
            }
        }
    }
}

// Process settings that describe how a model should be printed rather than how a specific
// machine prints, and the clumping detection that the author chose for the print. Only these are
// taken over from a project file.
const char *const PROJECT_SETTING_KEYS[] = {
    "enable_support", "support_type", "support_style", "support_threshold_angle", "support_on_build_plate_only",
    "support_critical_regions_only", "support_remove_small_overhang", "raft_layers",
    "brim_type", "brim_width", "brim_object_gap",
    "wall_loops", "top_shell_layers", "bottom_shell_layers", "top_shell_thickness", "bottom_shell_thickness",
    "sparse_infill_density", "sparse_infill_pattern", "seam_position", "ironing_type", "spiral_mode",
    "print_sequence", "xy_hole_compensation", "xy_contour_compensation", "elefant_foot_compensation",
    "enable_prime_tower", "fuzzy_skin", "fuzzy_skin_thickness", "fuzzy_skin_point_distance", "detect_thin_wall",
    "only_one_wall_top", "wall_generator", "interface_shells", "infill_direction", "enable_wrapping_detection",
};

int plate_columns(int plate_count)
{
    const float value   = std::sqrt(float(plate_count));
    const float rounded = std::round(value);
    return int(value > rounded ? rounded + 1 : rounded);
}

std::string first_value(const ConfigOption &opt)
{
    if (opt.is_scalar())
        return opt.serialize();
    const std::vector<std::string> values = static_cast<const ConfigOptionVectorBase &>(opt).vserialize();
    return values.empty() ? std::string() : values.front();
}

// The process settings of a project file that differ from the preset they were derived from.
std::vector<std::pair<std::string, std::string>> project_settings(const DynamicPrintConfig &config)
{
    std::vector<std::pair<std::string, std::string>> out;
    const auto *diff = config.option<ConfigOptionStrings>("different_settings_to_system");
    if (diff == nullptr || diff->values.empty())
        return out;
    std::vector<std::string> changed;
    boost::split(changed, diff->values.front(), boost::is_any_of(";"));
    const std::set<std::string> changed_keys(changed.begin(), changed.end());
    for (const char *key : PROJECT_SETTING_KEYS)
        if (changed_keys.count(key) != 0)
            if (const ConfigOption *opt = config.option(key))
                out.emplace_back(key, first_value(*opt));
    return out;
}

// A setting of a project file as open_file() describes it.
json setting_entry(const std::string &key, const std::string &value)
{
    json                   s;
    const ConfigOptionDef *def = print_config_def.get(key);
    // The choice of a plate between standard and high flow nozzles per filament has no name of its own in Bambu
    // Studio: it is that of the kind of nozzle.
    const ConfigOptionDef *named = key == "filament_volume_map" ? print_config_def.get("nozzle_volume_type") : def;
    const std::string      label = named == nullptr ? std::string() : (named->full_label.empty() ? named->label : named->full_label);
    s["key"]   = key;
    s["label"] = label.empty() ? key : translate(label);
    s["value"] = value;
    if (key == "filament_volume_map" && named != nullptr) {
        // per filament the name of the kind of nozzle (NozzleVolumeType)
        std::vector<std::string> kinds;
        boost::split(kinds, value, boost::is_any_of(","));
        std::string shown;
        for (const std::string &kind : kinds) {
            char       *end    = nullptr;
            const long  number = std::strtol(kind.c_str(), &end, 10);
            std::string name   = kind;
            if (end != kind.c_str() && *end == '\0' && named->enum_keys_map != nullptr)
                for (const auto &[enum_key, enum_number] : *named->enum_keys_map)
                    if (enum_number == number)
                        for (size_t i = 0; i < named->enum_values.size(); ++i)
                            if (named->enum_values[i] == enum_key)
                                name = translate(i < named->enum_labels.size() ? named->enum_labels[i] : enum_key);
            shown += (shown.empty() ? "" : ", ") + name;
        }
        s["display"] = shown;
    }
    if (def != nullptr) {
        // what the user reads instead of the bare value: "Off" for a switch, the name of a choice
        s["bool"] = def->type == coBool || def->type == coBools;
        s["unit"] = translate(def->sidetext);
        for (size_t i = 0; i < def->enum_values.size(); ++i)
            if (def->enum_values[i] == value) {
                s["display"] = translate(i < def->enum_labels.size() ? def->enum_labels[i] : value);
                break;
            }
    }
    return s;
}

// Settings that a plate of a project file can have for itself (what Bambu Studio reads into the configuration of a
// plate, PlateData::config, apart from enable_filament_dynamic_map and has_filament_switcher: it writes those two for
// every plate, they describe the printer). The engine has them for the whole project only.
const char *const PLATE_SETTING_KEYS[] = {
    "curr_bed_type", "print_sequence", "first_layer_print_sequence", "other_layers_print_sequence",
    "other_layers_print_sequence_nums", "spiral_mode", "filament_map_mode", "filament_map", "filament_volume_map",
};

bool is_step(const std::string &path)
{
    return boost::algorithm::iends_with(path, ".step") || boost::algorithm::iends_with(path, ".stp");
}

bool is_step_result(const std::string &path)
{
    return boost::algorithm::iends_with(path, ".slicystep");
}

// Reads a model file. plate_id > 0 restricts a project file to the objects of one plate.
void read_model_file(const std::string &path, int plate_id, const ProgressFn &progress, Model &model, PlateDataPtrs &plates,
                     DynamicPrintConfig &config, bool &is_project)
{
    is_project = boost::algorithm::iends_with(path, ".3mf");
    if (!fs::exists(fs::path(path)))
        throw Error("File not found: " + path, "file");

    std::vector<Preset *>     project_presets;
    ConfigSubstitutionContext substitutions(ForwardCompatibilitySubstitutionRule::EnableSilent);
    bool                      is_bbl_project = false;
    Semver                    file_version;
    LoadStrategy              strategy = LoadStrategy::AddDefaultInstances | LoadStrategy::LoadModel;
    if (is_project)
        strategy = strategy | LoadStrategy::LoadConfig;

    int  last_percent = -1;
    auto report       = [&progress, &last_percent](int percent) {
        if (progress && percent != last_percent) {
            last_percent = percent;
            progress(percent, std::string());
        }
    };
    Import3mfProgressFn project_progress = [&report](int stage, int current, int total, bool &cancel) {
        const double within = total > 0 ? std::clamp(double(current) / double(total), 0., 1.) : 0.;
        report(int(std::clamp((double(stage) + within) * 100. / double(IMPORT_STAGE_MAX), 0., 99.)));
        cancel = false;
    };
    ImportstlProgressFn stl_progress = [&report](int current, int total, bool &cancel, std::string &, std::string &, std::string &,
                                                 std::string &, std::string &) {
        report(total > 0 ? int(std::clamp(double(current) * 100. / double(total), 0., 99.)) : -1);
        cancel = false;
    };

    try {
        if (is_step_result(path)) {
            read_step_result(path, model);
        } else if (is_step(path)) {
#ifdef __ANDROID__
            throw Error("STEP conversion requires an isolated process", "file");
#else
            read_trusted_step(path, model, progress);
#endif
        } else {
            model = Model::read_from_file(path, &config, &substitutions, strategy, &plates, &project_presets, &is_bbl_project, &file_version,
                                          project_progress, stl_progress, nullptr, plate_id);
        }
    } catch (const Error &) {
        throw;
    } catch (const std::exception &e) {
        for (Preset *preset : project_presets)
            delete preset;
        release_PlateData_list(plates);
        throw Error(e.what(), "file");
    }
    for (Preset *preset : project_presets)
        delete preset;

    // Drop everything that cannot be printed.
    for (int i = int(model.objects.size()) - 1; i >= 0; --i) {
        const ModelObject *obj       = model.objects[size_t(i)];
        const bool         has_parts = std::any_of(obj->volumes.begin(), obj->volumes.end(),
                                                   [](const ModelVolume *v) { return v->is_model_part() && !v->mesh().empty(); });
        if (!has_parts)
            model.delete_object(size_t(i));
    }
    if (model.objects.empty())
        throw Error(translate("The supplied file couldn't be read because it's empty"), "file");
}

// Highest filament (1-based) that an object refers to.
int max_filament_of(const ModelObject &object)
{
    int out = 1;
    for (const ModelVolume *volume : object.volumes) {
        for (int id : volume->get_extruders(GlobalFeatureFilaments()))
            out = std::max(out, id);
        for (const char *key : {"support_filament", "support_interface_filament"})
            if (const ConfigOption *opt = volume->config.option(key))
                out = std::max(out, opt->getInt());
    }
    for (const char *key : {"extruder", "support_filament", "support_interface_filament", "wall_filament", "sparse_infill_filament",
                            "solid_infill_filament"})
        if (const ConfigOption *opt = object.config.option(key))
            out = std::max(out, opt->getInt());
    return out;
}

// What a project plans at the layers of a plate (Metadata/custom_gcode_per_layer.xml), as far as the engine takes it
// over: pauses and changes of the filament. G-code that the file inserts at a layer stays out, like every other
// G-code text of a project file (the printer's G-codes come from its own profile), and so does a change that names
// no filament or one beyond those a project can have (the slicer would index its tables with it). A colour change
// (written by other slicers; this one makes nothing of it but a mark and its text) goes along without a text.
// `changes` counts the pauses and filament changes that are kept, `skipped` what is left out.
CustomGCode::Info kept_layer_changes(const CustomGCode::Info &planned, int &changes, int &skipped)
{
    CustomGCode::Info kept;
    kept.mode = planned.mode;
    const int max_filaments = int(EnforcerBlockerType::ExtruderMax);
    for (const CustomGCode::Item &item : planned.gcodes) {
        const bool filament_ok = item.extruder >= 1 && item.extruder <= max_filaments;
        if (!std::isfinite(item.print_z)) {
            ++skipped;
        } else if (item.type == CustomGCode::PausePrint || (item.type == CustomGCode::ToolChange && filament_ok)) {
            kept.gcodes.push_back(item);
            ++changes;
        } else if (item.type == CustomGCode::ColorChange && item.extra.empty()) {
            if (filament_ok)
                kept.gcodes.push_back(item);
        } else {
            ++skipped;
        }
    }
    // (the slicer expects them in the order of their heights, as Bambu Studio writes them)
    std::stable_sort(kept.gcodes.begin(), kept.gcodes.end(),
                     [](const CustomGCode::Item &a, const CustomGCode::Item &b) { return a.print_z < b.print_z; });
    return kept;
}

// The plates of a project file can become plates of the scene if the file says how large they are (see
// Engine::import_pending()).
bool has_plate_layout(const PendingImport &imp)
{
    if (!imp.is_project || imp.plates.empty())
        return false;
    const auto *area = imp.config.option<ConfigOptionPoints>("printable_area");
    if (area == nullptr || area->values.size() < 3)
        return false;
    const Vec2d size = BoundingBoxf(area->values).size();
    return size.x() > 1. && size.y() > 1.;
}

// The filaments (1-based) that height ranges of an object have for themselves: in its range they print the parts of
// the object. Bambu Studio counts them among the filaments of a plate.
std::vector<int> range_filaments(const ModelObject &object)
{
    std::vector<int> out;
    for (const auto &[range, config] : object.layer_config_ranges)
        if (const ConfigOption *opt = config.option("extruder"); opt != nullptr && opt->getInt() > 0)
            out.push_back(opt->getInt());
    return out;
}

json vec3_json(const Vec3d &v) { return json::array({v.x(), v.y(), v.z()}); }

// A place on the plate that is taken, in scaled plate coordinates.
struct OccupiedPlace
{
    Polygon     shape;
    BoundingBox box;
    coord_t     margin = 0; // free space that this item wants around itself
};

// The arranger keeps at least 1 mm of free space around every item.
coord_t arrange_margin(const ArrangePolygon &ap) { return std::max<coord_t>(ap.inflation, scaled<coord_t>(1.)); }

OccupiedPlace occupied_place(const ArrangePolygon &ap)
{
    OccupiedPlace place;
    place.shape = ap.poly.contour;
    place.shape.translate(Point(ap.translation.x(), ap.translation.y()));
    place.box    = get_extents(place.shape);
    place.margin = arrange_margin(ap);
    return place;
}

// Moves the item to the free place that is closest to where it is now, on a grid of its own size.
// This is what Bambu Studio does with copies and added models: nothing else is moved.
bool move_to_nearest_free_place(ArrangePolygon &item, const std::vector<OccupiedPlace> &occupied, const BoundingBox &limits)
{
    const Polygon    &shape  = item.poly.contour;
    const BoundingBox box    = get_extents(shape);
    const coord_t     margin = arrange_margin(item);
    const coord_t     slack  = scaled<coord_t>(0.05);
    const coord_t     pitch_x = box.size().x() + 2 * margin + slack, pitch_y = box.size().y() + 2 * margin + slack;
    const Point       origin(item.translation.x(), item.translation.y());

    // grid cells in which the footprint and its margin stay inside the limits
    const long i0 = long(std::ceil(double(limits.min.x() - (origin.x() + box.min.x() - margin)) / double(pitch_x)));
    const long i1 = long(std::floor(double(limits.max.x() - (origin.x() + box.max.x() + margin)) / double(pitch_x)));
    const long j0 = long(std::ceil(double(limits.min.y() - (origin.y() + box.min.y() - margin)) / double(pitch_y)));
    const long j1 = long(std::floor(double(limits.max.y() - (origin.y() + box.max.y() + margin)) / double(pitch_y)));
    if (i0 > i1 || j0 > j1 || double(i1 - i0 + 1) * double(j1 - j0 + 1) > 250000.)
        return false;

    struct Cell
    {
        long   i, j;
        double distance;
    };
    std::vector<Cell> cells;
    cells.reserve(size_t(i1 - i0 + 1) * size_t(j1 - j0 + 1));
    for (long j = j0; j <= j1; ++j)
        for (long i = i0; i <= i1; ++i) {
            const double dx = double(i) * double(pitch_x), dy = double(j) * double(pitch_y);
            cells.push_back({i, j, dx * dx + dy * dy});
        }
    // nearest first; of equally distant places the one to the right, then the one in front
    std::sort(cells.begin(), cells.end(), [](const Cell &a, const Cell &b) {
        if (a.distance != b.distance)
            return a.distance < b.distance;
        return a.i != b.i ? a.i > b.i : a.j < b.j;
    });

    std::map<coord_t, Polygons> grown; // the footprint plus the distance to keep, by distance
    for (const Cell &cell : cells) {
        const Point shift(origin.x() + coord_t(cell.i) * pitch_x, origin.y() + coord_t(cell.j) * pitch_y);
        const Point lo = box.min + shift, hi = box.max + shift;
        bool        is_free = true;
        for (const OccupiedPlace &other : occupied) {
            const coord_t distance = margin + other.margin;
            if (lo.x() - distance >= other.box.max.x() || hi.x() + distance <= other.box.min.x() ||
                lo.y() - distance >= other.box.max.y() || hi.y() + distance <= other.box.min.y())
                continue;
            auto it = grown.find(distance);
            if (it == grown.end())
                it = grown.emplace(distance, offset(shape, float(distance))).first;
            Polygons here = it->second;
            for (Polygon &polygon : here)
                polygon.translate(shift);
            if (!intersection(here, Polygons{other.shape}).empty()) {
                is_free = false;
                break;
            }
        }
        if (is_free) {
            item.translation = Vec2crd(shift.x(), shift.y());
            return true;
        }
    }
    return false;
}

} // namespace

Vec2d studio_plate_origin(int plate, int plate_count, const Vec2d &size)
{
    const int cols = plate_columns(std::max(plate_count, 1));
    return Vec2d((plate % cols) * size.x() * (1. + PLATE_GAP), -(plate / cols) * size.y() * (1. + PLATE_GAP));
}

// ---------------------------------------------------------------------------------------
// plate geometry
// ---------------------------------------------------------------------------------------

BedInfo Engine::Impl::bed() const
{
    BedInfo                   info;
    const DynamicPrintConfig &cfg = printer_config();
    if (const auto *opt = cfg.option<ConfigOptionPoints>("printable_area"))
        info.area = opt->values;
    if (info.area.size() < 3)
        info.area = {Vec2d(0, 0), Vec2d(256, 0), Vec2d(256, 256), Vec2d(0, 256)};
    if (const auto *opt = cfg.option<ConfigOptionFloat>("printable_height"))
        info.height = opt->value;
    if (const auto *opt = cfg.option<ConfigOptionPointsGroups>("extruder_printable_area"))
        info.extruder_areas = opt->values;
    if (const auto *opt = cfg.option<ConfigOptionFloatsNullable>("extruder_printable_height"))
        info.extruder_heights = opt->values;
    if (const auto *opt = cfg.option<ConfigOptionPoints>("bed_exclude_area"))
        info.exclude = opt->values;
    info.bbox = BoundingBoxf(info.area);
    return info;
}

void Engine::Impl::update_volume_state()
{
    if (!model.objects.empty())
        model.update_print_volume_state(bed().build_volume());
}

int Engine::Impl::main_extruder() const
{
    const int count = std::max(1, extruder_count());
    if (const auto *opt = printer_config().option<ConfigOptionInt>("master_extruder_id"))
        return std::clamp(opt->value, 1, count);
    return 1;
}

ModelObject *Engine::Impl::object_at(int index) const
{
    if (index < 0 || size_t(index) >= model.objects.size())
        throw Error("Invalid object index");
    return model.objects[size_t(index)];
}

std::set<int> Engine::Impl::used_filaments(int plate) const
{
    if (plate == ALL_PLATES) {
        // (what is planned at the layers of a plate counts with its own copies)
        std::set<int> used;
        for (int i = 0; i < plate_count(); ++i) {
            const std::set<int> own = used_filaments(i);
            used.insert(own.begin(), own.end());
        }
        return used;
    }
    plate = plate_or_current(plate);
    const std::vector<ModelInstance *> copies = instances_on(plate);
    std::set<int>                      used   = used_filaments_of(std::vector<const ModelInstance *>(copies.begin(), copies.end()));
    add_layer_change_filaments(plate, used);
    return used;
}

void Engine::Impl::add_layer_change_filaments(int plate, std::set<int> &used) const
{
    const auto it = model.plates_custom_gcodes.find(plate);
    const int  n  = int(filament_count());
    if (it == model.plates_custom_gcodes.end() || used.empty() || n < 2)
        return;
    for (const CustomGCode::Item &item : it->second.gcodes)
        if (item.type == CustomGCode::ToolChange && item.extruder >= 1 && item.extruder <= n)
            used.insert(item.extruder);
}

std::set<int> Engine::Impl::used_filaments_of(const std::vector<const ModelInstance *> &copies) const
{
    std::set<int> used;
    const int     n = int(filament_count());
    if (n == 0)
        return used;
    std::set<const ModelObject *> objects;
    for (const ModelInstance *inst : copies)
        objects.insert(inst->get_object());
    const DynamicPrintConfig     &process  = process_config();
    const GlobalFeatureFilaments  features = GlobalFeatureFilaments::from_config(process, size_t(n));
    auto                          add      = [&used, n](int id) {
        if (id > 0)
            used.insert(std::min(id, n));
    };
    for (const ModelObject *obj : model.objects) {
        if (!obj->printable || objects.count(obj) == 0)
            continue;
        for (const ModelVolume *volume : obj->volumes)
            for (int id : volume->get_extruders(features))
                add(id);
        for (int id : range_filaments(*obj))
            add(id);
        auto option = [&](const char *key) -> const ConfigOption * {
            const ConfigOption *opt = obj->config.option(key);
            return opt != nullptr ? opt : process.option(key);
        };
        const ConfigOption *support = option("enable_support");
        const ConfigOption *raft    = option("raft_layers");
        if ((support != nullptr && support->getBool()) || (raft != nullptr && raft->getInt() > 0)) {
            if (const ConfigOption *opt = option("support_filament"))
                add(opt->getInt());
            if (const ConfigOption *opt = option("support_interface_filament"))
                add(opt->getInt());
        }
    }
    return used;
}

void Engine::Impl::clamp_object_filaments()
{
    const int n = int(filament_count());
    if (n == 0)
        return;
    auto fix = [n](ModelConfig &config) {
        if (const ConfigOption *opt = config.option("extruder"); opt != nullptr && opt->getInt() > n)
            config.set_key_value("extruder", new ConfigOptionInt(1));
        for (const char *key : {"support_filament", "support_interface_filament", "wall_filament", "sparse_infill_filament", "solid_infill_filament"})
            if (const ConfigOption *opt = config.option(key); opt != nullptr && opt->getInt() > n)
                config.set_key_value(key, new ConfigOptionInt(0));
    };
    for (ModelObject *obj : model.objects) {
        fix(obj->config);
        for (ModelVolume *volume : obj->volumes)
            fix(volume->config);
    }
}

// ---------------------------------------------------------------------------------------
// prime tower
// ---------------------------------------------------------------------------------------

// Port of PartPlate::estimate_wipe_tower_size() / estimate_wipe_tower_polygon() of Bambu Studio's GUI:
// the footprint that has to be kept free for the prime tower before the plate has been sliced.
std::optional<WipeTowerBox> Engine::Impl::wipe_tower_box(int plate) const
{
    std::optional<DynamicPrintConfig> flat;
    return wipe_tower_box(plate, flat);
}

std::optional<WipeTowerBox> Engine::Impl::wipe_tower_box(int plate, std::optional<DynamicPrintConfig> &flat) const
{
    plate = plate_or_current(plate);
    const std::vector<ModelInstance *> copies = instances_on(plate);
    return tower_for(std::vector<const ModelInstance *>(copies.begin(), copies.end()), plate, flat);
}

std::optional<WipeTowerBox> Engine::Impl::tower_for(const std::vector<const ModelInstance *> &copies, int plate,
                                                    std::optional<DynamicPrintConfig> &flat) const
{
    if (copies.empty())
        return std::nullopt;
    const DynamicPrintConfig &process = process_config();
    auto                      flag    = [&process](const char *key) {
        const auto *opt = process.option<ConfigOptionBool>(key);
        return opt != nullptr && opt->value;
    };
    // With the clumping detection of a printer that has an area for it, the slicer prints a prime tower whatever
    // the filaments are (Print::has_wipe_tower()).
    const auto *clumping_area  = printer_config().option<ConfigOptionPoints>("wrapping_exclude_area");
    const bool  clumping_tower = flag("enable_wrapping_detection") && has_clumping_area();
    if (!flag("enable_prime_tower") || (flag("spiral_mode") && !clumping_tower))
        return std::nullopt;

    bool smooth_timelapse = false;
    if (const auto *opt = process.option<ConfigOptionEnum<TimelapseType>>("timelapse_type"))
        smooth_timelapse = opt->value == TimelapseType::tlSmooth;
    std::set<int> used = used_filaments_of(copies);
    // (a change of the filament at a layer needs the tower as well)
    add_layer_change_filaments(plate, used);
    const int count = int(used.size());
    if (count == 0 || (count < 2 && !smooth_timelapse && !clumping_tower))
        return std::nullopt;

    if (!flat)
        flat = build_flat_config();
    const DynamicPrintConfig &cfg = *flat;
    auto number = [&cfg](const char *key, double fallback) {
        const ConfigOption *opt = cfg.option(key);
        return opt != nullptr ? opt->getFloat() : fallback;
    };
    auto max_of = [&cfg](const char *key, double fallback) {
        const auto *opt = cfg.option<ConfigOptionFloats>(key);
        return (opt == nullptr || opt->values.empty()) ? fallback : *std::max_element(opt->values.begin(), opt->values.end());
    };

    double max_height = 0.;
    for (const ModelInstance *inst : copies) {
        const ModelObject *obj = inst->get_object();
        const auto         it  = std::find(obj->instances.begin(), obj->instances.end(), inst);
        max_height = std::max(max_height, obj->instance_bounding_box(size_t(it - obj->instances.begin())).max.z());
    }

    const bool wrapping = cfg.option<ConfigOptionBool>("enable_wrapping_detection") != nullptr && cfg.opt_bool("enable_wrapping_detection");
    const bool need_tower    = smooth_timelapse || wrapping;
    const double extra_spacing = number("prime_tower_infill_gap", 100.) / 100.;
    const bool   rib_wall      = cfg.option<ConfigOptionBool>("prime_tower_rib_wall") == nullptr || cfg.opt_bool("prime_tower_rib_wall");
    double       rib_width     = number("prime_tower_rib_width", 8.);
    const double tower_width   = number("prime_tower_width", 60.);

    const double diameter               = max_of("filament_diameter", 1.75);
    const double filament_change_volume = max_of("filament_change_length", 0.) * PI * diameter * diameter / 4.;
    double       wipe_volume            = max_of("filament_prime_volume", 45.);
    if (const auto *opt = cfg.option<ConfigOptionEnum<PrimeVolumeMode>>("prime_volume_mode"); opt != nullptr && opt->value == pvmSaving)
        wipe_volume = 15.;

    const int extruders   = std::max(1, extruder_count());
    int       depth_count = extruders == 2 ? count : count - 1;
    if (count == 1 && smooth_timelapse)
        depth_count = 1;
    double volume = wipe_volume * depth_count;
    if (extruders == 2)
        volume += filament_change_volume * (count / 2);
    if (const auto *opt = cfg.option<ConfigOptionBool>("handle_hotend_as_extruder"); opt != nullptr && opt->value && count >= 2)
        volume += filament_change_volume * (count - 1);

    const std::vector<int> filament_ids(used.begin(), used.end());
    const double           layer_height = std::max(0.04, wipe_tower_estimate_layer_height(cfg, filament_ids));

    WipeTowerBox box;
    box.height = max_height;
    const double min_depth = WipeTower::get_limit_depth_by_height(float(max_height));
    if (rib_wall) {
        const double volume_depth = std::sqrt(volume / layer_height * extra_spacing);
        double       depth        = std::max(min_depth, volume_depth);
        if (wrapping)
            depth = std::max(depth, WipeTower::wrapping_wipe_tower_depth);
        rib_width = std::min(rib_width, depth / 2.);
        depth     = rib_width / std::sqrt(2.) + std::max(depth + number("prime_tower_extra_rib_length", 0.), volume_depth);
        box.width = box.depth = depth;
    } else {
        double depth = volume / (layer_height * tower_width) * extra_spacing;
        if (need_tower || depth > EPSILON) {
            depth = std::max(min_depth, depth);
            if (wrapping)
                depth = std::max(depth, WipeTower::wrapping_wipe_tower_depth);
        }
        box.width = tower_width;
        box.depth = depth;
    }
    box.brim = number("prime_tower_brim_width", 3.);
    if (box.brim < 0.)
        box.brim = WipeTower::get_auto_brim_by_height(float(max_height));

    // The place on the plate, inside the area that every nozzle can reach (relative to the plate origin).
    const BedInfo b = bed();
    Vec2d         lo = b.bbox.min, hi = b.bbox.max;
    for (const Pointfs &area : b.extruder_areas) {
        if (area.size() < 3)
            continue;
        const BoundingBoxf abox(area);
        lo = lo.cwiseMax(abox.min);
        hi = hi.cwiseMin(abox.max);
    }
    lo -= b.bbox.min;
    hi -= b.bbox.min;

    // What the tower has to keep clear of: the areas that the printer needs for itself and, with the clumping
    // detection, its area (rectangles relative to the plate origin, as Bambu Studio takes their bounding boxes).
    std::vector<TowerObstacle> forbidden;
    for (size_t i = 0; i + 3 < b.exclude.size(); i += 4) {
        const BoundingBoxf area(Pointfs(b.exclude.begin() + long(i), b.exclude.begin() + long(i) + 4));
        forbidden.push_back({area.min - b.bbox.min, area.max - b.bbox.min});
    }
    if (wrapping && clumping_area != nullptr && !clumping_area->values.empty()) {
        const BoundingBoxf area(clumping_area->values);
        forbidden.push_back({area.min - b.bbox.min, area.max - b.bbox.min});
    }

    if (plate >= 0 && plate < plate_count() && plates[size_t(plate)].tower) {
        // Where the author of the project put it, as far as it stays within reach with its brim (as Bambu Studio
        // pulls the tower back into the plate). Bambu Studio leaves a tower that the user placed where it is; only one
        // that the slicer would refuse - its outline, with the ring of the side scrape, on what it must keep clear of
        // (Print::validate()) - is pushed out of the way, as Bambu Studio's arrangement does.
        const Vec2d  pos   = *plates[size_t(plate)].tower;
        const double x_min = lo.x() + box.brim, x_max = std::max(x_min, hi.x() - box.width - box.brim);
        const double y_min = lo.y() + box.brim, y_max = std::max(y_min, hi.y() - box.depth - box.brim);
        box.x = std::clamp(pos.x(), x_min, x_max);
        box.y = std::clamp(pos.y(), y_min, y_max);
        double scrape = 0.;
        if (const auto *opt = cfg.option<ConfigOptionBool>("prime_tower_side_scrape"); opt != nullptr && opt->value)
            scrape = std::max(0., number("prime_tower_side_scrape_wall_gap", 0.) + number("prime_tower_side_scrape_length", 0.));
        const bool refused = std::any_of(forbidden.begin(), forbidden.end(), [&box, scrape](const TowerObstacle &o) {
            return box.x - scrape < o.max.x() - TOWER_OVERLAP_EPS && box.x + box.width + scrape > o.min.x() + TOWER_OVERLAP_EPS &&
                   box.y - scrape < o.max.y() - TOWER_OVERLAP_EPS && box.y + box.depth + scrape > o.min.y() + TOWER_OVERLAP_EPS;
        });
        if (refused)
            avoid_tower_obstacles(box.x, box.y, box.width, box.depth, x_min, x_max, y_min, y_max, forbidden, box.brim);
        return box;
    }
    // Default position of the printer, kept away from the border and pushed out of what it must keep clear of
    // (PartPlateList::set_default_wipe_tower_pos_for_plate() with wipe_tower_pullback_then_avoid()).
    Vec2d pos(0.644, 0.977);
    if (const auto *opt = cfg.option<ConfigOptionPoint>("default_wipe_tower_pos"))
        pos = opt->value;
    const Vec2d  size  = b.bbox.size();
    const double x_min = lo.x() + WIPE_TOWER_BORDER, x_max = std::max(x_min, hi.x() - box.width - WIPE_TOWER_BORDER);
    const double y_min = lo.y() + WIPE_TOWER_BORDER, y_max = std::max(y_min, hi.y() - box.depth - WIPE_TOWER_BORDER);
    box.x = std::clamp(std::clamp(pos.x(), 0., 1.) * size.x(), x_min, x_max);
    box.y = std::clamp(std::clamp(pos.y(), 0., 1.) * size.y(), y_min, y_max);
    avoid_tower_obstacles(box.x, box.y, box.width, box.depth, x_min, x_max, y_min, y_max, forbidden, box.brim);
    return box;
}

void Engine::Impl::place_wipe_tower()
{
    if (!initialized || !bundle)
        return;
    std::optional<DynamicPrintConfig> flat;
    std::vector<double>               xs, ys;
    for (int plate = 0; plate < plate_count(); ++plate) {
        const std::optional<WipeTowerBox> box = wipe_tower_box(plate, flat);
        double                            x = 0., y = 0.;
        if (box) {
            x = box->x;
            y = box->y;
        } else if (plates[size_t(plate)].tower) {
            x = plates[size_t(plate)].tower->x();
            y = plates[size_t(plate)].tower->y();
        } else {
            const BedInfo b = bed();
            Vec2d         pos(0.644, 0.977);
            if (const auto *opt = printer_config().option<ConfigOptionPoint>("default_wipe_tower_pos"))
                pos = opt->value;
            x = std::clamp(pos.x(), 0., 1.) * b.bbox.size().x();
            y = std::clamp(pos.y(), 0., 1.) * b.bbox.size().y();
        }
        xs.push_back(x);
        ys.push_back(y);
    }
    // one value per plate, as Bambu Studio keeps them
    project_config().option<ConfigOptionFloats>("wipe_tower_x", true)->values = xs;
    project_config().option<ConfigOptionFloats>("wipe_tower_y", true)->values = ys;
}

// ---------------------------------------------------------------------------------------
// arrangement
// ---------------------------------------------------------------------------------------

namespace {

// A place of the plate that the arranger has to leave free, in bin `bin`.
void add_fixed_box(ArrangePolygons &out, double x0, double y0, double x1, double y1, const char *name, bool is_tower, int bin)
{
    ArrangePolygon ap;
    ap.poly.contour   = Polygon({{scaled(x0), scaled(y0)}, {scaled(x1), scaled(y0)}, {scaled(x1), scaled(y1)}, {scaled(x0), scaled(y1)}});
    ap.translation    = {0, 0};
    ap.rotation       = 0.;
    ap.bed_idx        = bin;
    ap.setter         = nullptr;
    ap.name           = name;
    ap.is_virt_object = true;
    ap.is_wipe_tower  = is_tower;
    ap.height         = 1.;
    out.emplace_back(std::move(ap));
}

// The places of a plate that the arranger has to leave free in bin `bin`: the prime tower, the areas that the
// printer needs for itself (always rectangles) and the area of the clumping check.
void add_fixed_places(ArrangePolygons &out, const BedInfo &b, const std::optional<WipeTowerBox> &tower, const DynamicPrintConfig &cfg, int bin)
{
    if (tower) {
        const double x = b.bbox.min.x() + tower->x, y = b.bbox.min.y() + tower->y;
        add_fixed_box(out, x - tower->brim, y - tower->brim, x + tower->width + tower->brim, y + tower->depth + tower->brim, "WipeTower", true, bin);
    }
    for (size_t i = 0; i + 3 < b.exclude.size(); i += 4) {
        const BoundingBoxf box(Pointfs(b.exclude.begin() + long(i), b.exclude.begin() + long(i) + 4));
        add_fixed_box(out, box.min.x(), box.min.y(), box.max.x(), box.max.y(), "ExcludedRegion", false, bin);
    }
    if (const auto *opt = cfg.option<ConfigOptionBool>("enable_wrapping_detection"); opt != nullptr && opt->value)
        if (const auto *area = cfg.option<ConfigOptionPoints>("wrapping_exclude_area"); area != nullptr && area->values.size() > 2) {
            const BoundingBoxf box(area->values);
            add_fixed_box(out, box.min.x(), box.min.y(), box.max.x(), box.max.y(), "WrappingRegion", false, bin);
        }
}

// Settings of the arranger as Bambu Studio sets them for a plate. With `keep_layout` the objects that are on the
// plate stay and new ones are put beside them.
ArrangeParams arrange_params(const DynamicPrintConfig &cfg, bool keep_layout)
{
    auto number = [&cfg](const char *key, double fallback) {
        const ConfigOption *opt = cfg.option(key);
        return opt != nullptr ? opt->getFloat() : fallback;
    };
    ArrangeParams params;
    params.min_obj_distance                    = 0; // automatic spacing
    params.allow_rotations                     = false;
    params.allow_multi_materials_on_same_plate = true;
    params.avoid_extrusion_cali_region         = false;
    params.clearance_height_to_rod             = float(number("extruder_clearance_height_to_rod", 0.));
    params.clearance_height_to_lid             = float(number("extruder_clearance_height_to_lid", 0.));
    params.cleareance_radius                   = float(number("extruder_clearance_max_radius", 0.));
    params.printable_height                    = float(number("printable_height", 250.));
    params.nozzle_height                       = float(number("nozzle_height", 4.));
    // Moving the result to the preferred place of the plate would take the new items away from the places that were
    // found for them beside the objects that stay.
    params.do_final_align = !keep_layout;
    if (const auto *opt = cfg.option<ConfigOptionPoint>("best_object_pos"); opt != nullptr && !keep_layout)
        params.align_center = opt->value;
    if (const auto *opt = cfg.option<ConfigOptionEnum<PrintSequence>>("print_sequence"))
        params.is_seq_print = opt->value == PrintSequence::ByObject;
    if (params.is_seq_print) {
        params.bed_shrink_x = BED_SHRINK_SEQ_PRINT;
        params.bed_shrink_y = BED_SHRINK_SEQ_PRINT;
    }
    if (const auto *opt = cfg.option<ConfigOptionEnum<PrinterStructure>>("printer_structure"))
        params.align_to_y_axis = opt->value == PrinterStructure::psI3;
    params.progressind = [](unsigned, std::string) {};
    return params;
}

} // namespace

bool Engine::Impl::arrange_instances(const std::set<const ModelInstance *> &selected_set, std::vector<ModelInstance *> *unplaced, int plate)
{
    if (unplaced != nullptr)
        unplaced->clear();
    plate = plate_or_current(plate);
    if (instances_on(plate).empty())
        return true;
    place_wipe_tower();
    const DynamicPrintConfig cfg = build_flat_config();
    Model::setExtruderParams(cfg, int(filament_count()));

    ArrangePolygons              selected, unselected;
    std::vector<ModelInstance *> owners; // of the selected items
    for (ModelObject *obj : model.objects)
        for (ModelInstance *inst : obj->instances) {
            if (!lies_on(inst, plate))
                continue;
            ArrangePolygon ap = get_instance_arrange_poly(inst, cfg);
            if (ap.poly.contour.size() < 3)
                continue; // degenerate footprint, nothing to place
            if (selected_set.empty() || selected_set.count(inst) != 0) {
                ap.itemid = int(selected.size());
                selected.emplace_back(std::move(ap));
                owners.push_back(inst);
            } else {
                ap.itemid = int(unselected.size());
                unselected.emplace_back(std::move(ap));
            }
        }
    if (selected.empty())
        return true;
    // Other objects stay where they are: the new ones are put beside them.
    const bool keep_layout = !unselected.empty();

    const BedInfo b = bed();
    add_fixed_places(unselected, b, wipe_tower_box(plate), cfg, 0);

    ArrangeParams params = arrange_params(cfg, keep_layout);
    arrangement::update_arrange_params(params, cfg, selected);
    arrangement::update_selected_items_inflation(selected, cfg, params);
    arrangement::update_unselected_items_inflation(unselected, cfg, params);
    const Points bed_points = arrangement::get_shrink_bedpts(cfg, params);

    if (keep_layout && !params.is_seq_print) {
        // the part of the plate that every nozzle reaches
        BoundingBox limits(bed_points);
        for (const Pointfs &area : b.extruder_areas) {
            if (area.size() < 3)
                continue;
            const BoundingBoxf reach(area);
            limits.min = Point(std::max(limits.min.x(), scaled<coord_t>(reach.min.x())), std::max(limits.min.y(), scaled<coord_t>(reach.min.y())));
            limits.max = Point(std::min(limits.max.x(), scaled<coord_t>(reach.max.x())), std::min(limits.max.y(), scaled<coord_t>(reach.max.y())));
        }
        std::vector<OccupiedPlace> occupied;
        occupied.reserve(unselected.size() + selected.size());
        for (const ArrangePolygon &ap : unselected)
            occupied.push_back(occupied_place(ap));
        ArrangePolygons              remaining;
        std::vector<ModelInstance *> remaining_owners;
        for (size_t i = 0; i < selected.size(); ++i) {
            ArrangePolygon &ap = selected[i];
            if (limits.min.x() < limits.max.x() && limits.min.y() < limits.max.y() && move_to_nearest_free_place(ap, occupied, limits)) {
                ap.bed_idx = 0;
                ap.apply();
                occupied.push_back(occupied_place(ap));
                unselected.push_back(ap); // in the way of those that could not be placed like this
            } else {
                ap.itemid = int(remaining.size());
                remaining.push_back(std::move(ap));
                remaining_owners.push_back(owners[i]);
            }
        }
        selected = std::move(remaining);
        owners   = std::move(remaining_owners);
    }

    bool all_fit = true;
    if (!selected.empty()) {
        // items that need space again after a failed attempt
        ArrangePolygons originals = selected;
        try {
            arrangement::arrange(selected, unselected, bed_points, params);
        } catch (const std::exception &e) {
            BOOST_LOG_TRIVIAL(error) << "Arranging failed: " << e.what();
            selected = std::move(originals);
            for (ArrangePolygon &ap : selected)
                ap.bed_idx = arrangement::UNARRANGED;
        }
        // Whatever found no place is put beside the plate, where it is visibly not part of the print.
        double beside = b.bbox.max.x() + 20.;
        for (size_t i = 0; i < selected.size(); ++i) {
            ArrangePolygon &ap = selected[i];
            if (ap.bed_idx != 0) {
                all_fit = false;
                const BoundingBox box = get_extents(ap.poly.contour);
                ap.translation = Vec2crd(scaled<coord_t>(beside) - box.min.x(), scaled<coord_t>(b.center().y()) - box.center().y());
                ap.bed_idx     = 0;
                beside += unscale<double>(box.size().x()) + 10.;
                if (unplaced != nullptr)
                    unplaced->push_back(owners[i]);
            }
            ap.apply();
        }
    }
    for (ModelObject *obj : model.objects)
        obj->invalidate_bounding_box();
    update_volume_state();
    return all_fit;
}

std::vector<ModelInstance *> Engine::Impl::place_new_instances(const std::set<const ModelInstance *> &added, const ModelObject *copies_of,
                                                              int plate)
{
    plate = plate_or_current(plate);
    std::vector<ModelInstance *> unplaced;
    if (added.empty() || arrange_instances(added, &unplaced, plate))
        return {};

    // There is not enough room beside what is on the plate: try again with a new layout of the whole plate.
    std::vector<std::pair<ModelInstance *, Geometry::Transformation>> layout;
    for (ModelInstance *inst : instances_on(plate))
        layout.emplace_back(inst, inst->get_transformation());
    std::vector<ModelInstance *> unplaced_anew;
    if (arrange_instances({}, &unplaced_anew, plate))
        return {};
    // Copies of one object are interchangeable. If only such copies are left over and fewer than before,
    // the new layout is the better one.
    if (copies_of != nullptr && unplaced_anew.size() < unplaced.size() &&
        std::all_of(unplaced_anew.begin(), unplaced_anew.end(), [copies_of](const ModelInstance *inst) { return inst->get_object() == copies_of; }))
        return unplaced_anew;

    for (auto &[inst, transformation] : layout)
        inst->set_transformation(transformation);
    for (ModelObject *obj : model.objects)
        obj->invalidate_bounding_box();
    update_volume_state();
    return unplaced;
}

std::vector<int> Engine::Impl::pack_into_plates(const std::vector<ModelInstance *> &copies, int max_bins, int first_plate)
{
    std::vector<int> bins(copies.size(), -1);
    if (copies.empty() || max_bins <= 0)
        return bins;
    place_wipe_tower();
    const DynamicPrintConfig cfg = build_flat_config();
    Model::setExtruderParams(cfg, int(filament_count()));
    const BedInfo b = bed();

    ArrangePolygons     selected, fixed;
    std::vector<size_t> owners; // index in `copies` of each selected item
    for (size_t i = 0; i < copies.size(); ++i) {
        ArrangePolygon ap = get_instance_arrange_poly(copies[i], cfg);
        if (ap.poly.contour.size() < 3) {
            bins[i] = NO_FOOTPRINT; // degenerate footprint, nothing to place
            continue;
        }
        ap.itemid  = int(selected.size());
        ap.bed_idx = 0; // (the arranger takes items of bin -1 for ones that fit nowhere and skips them)
        selected.emplace_back(std::move(ap));
        owners.push_back(i);
    }
    if (selected.empty())
        return bins;

    // Every plate keeps the places free that the printer needs, and the place of a prime tower if the copies
    // together need one: which of them end up on a plate is not known before (Bambu Studio does the same when it
    // arranges all plates). The tower stands where the plate has it.
    std::optional<DynamicPrintConfig> flat;
    const std::vector<const ModelInstance *> packed(copies.begin(), copies.end());
    for (int bin = 0; bin < max_bins; ++bin)
        add_fixed_places(fixed, b, tower_for(packed, first_plate + bin, flat), cfg, bin);

    ArrangeParams params = arrange_params(cfg, false);
    arrangement::update_arrange_params(params, cfg, selected);
    arrangement::update_selected_items_inflation(selected, cfg, params);
    arrangement::update_unselected_items_inflation(fixed, cfg, params);
    const Points bed_points = arrangement::get_shrink_bedpts(cfg, params);
    try {
        arrangement::arrange(selected, fixed, bed_points, params);
    } catch (const std::exception &e) {
        BOOST_LOG_TRIVIAL(error) << "Arranging failed: " << e.what();
        return bins;
    }
    for (size_t k = 0; k < selected.size(); ++k) {
        ArrangePolygon &ap = selected[k];
        if (ap.bed_idx < 0 || ap.bed_idx >= max_bins)
            continue;
        ap.apply(); // (plate coordinates: every bin is a plate of its own)
        bins[owners[k]] = ap.bed_idx;
    }
    for (ModelObject *obj : model.objects)
        obj->invalidate_bounding_box();
    return bins;
}

bool Engine::Impl::layout_fits(bool footprint_only, int plate) const
{
    plate = plate_or_current(plate);
    const BedInfo b = bed();

    // Places on the plate that have to stay free. Like the check that Bambu Studio runs before it slices, the outlines
    // of a copy (see outlines()) have to stay clear of them, not just its bounding box.
    Polygons taken;
    auto     rectangle = [](double x0, double y0, double x1, double y1) {
        return Polygon({{scaled(x0), scaled(y0)}, {scaled(x1), scaled(y0)}, {scaled(x1), scaled(y1)}, {scaled(x0), scaled(y1)}});
    };
    for (size_t i = 0; i + 3 < b.exclude.size(); i += 4) {
        const BoundingBoxf box(Pointfs(b.exclude.begin() + long(i), b.exclude.begin() + long(i) + 4));
        taken.push_back(rectangle(box.min.x(), box.min.y(), box.max.x(), box.max.y()));
    }
    if (const auto *opt = process_config().option<ConfigOptionBool>("enable_wrapping_detection"); opt != nullptr && opt->value)
        if (const auto *area = printer_config().option<ConfigOptionPoints>("wrapping_exclude_area"); area != nullptr && area->values.size() > 2) {
            Polygon polygon;
            for (const Vec2d &pt : area->values)
                polygon.points.emplace_back(scaled(pt.x()), scaled(pt.y()));
            taken.push_back(std::move(polygon));
        }
    if (const std::optional<WipeTowerBox> tower = wipe_tower_box(plate)) {
        const double x = b.bbox.min.x() + tower->x, y = b.bbox.min.y() + tower->y;
        taken.push_back(rectangle(x - tower->brim, y - tower->brim, x + tower->width + tower->brim, y + tower->depth + tower->brim));
    }

    const std::vector<int>       maps     = filament_map();
    const int                    n        = std::max(1, int(filament_count()));
    const GlobalFeatureFilaments features = GlobalFeatureFilaments::from_config(process_config(), size_t(n));
    for (const ModelObject *obj : model.objects) {
        // the part of the plate that the nozzles of this object reach
        Vec2d            lo = b.bbox.min, hi = b.bbox.max;
        std::vector<int> ids = range_filaments(*obj);
        for (const ModelVolume *volume : obj->volumes)
            for (int id : volume->get_extruders(features))
                ids.push_back(id);
        for (int id : ids) {
            const size_t filament = size_t(std::clamp(id, 1, n)) - 1;
            const size_t extruder = filament < maps.size() ? size_t(maps[filament]) : 1;
            if (extruder < 1 || extruder > b.extruder_areas.size() || b.extruder_areas[extruder - 1].size() < 3)
                continue;
            const BoundingBoxf reach(b.extruder_areas[extruder - 1]);
            lo = lo.cwiseMax(reach.min);
            hi = hi.cwiseMin(reach.max);
        }
        for (size_t i = 0; i < obj->instances.size(); ++i) {
            const ModelInstance *inst = obj->instances[i];
            if (!lies_on(inst, plate))
                continue;
            // (the footprint against the plate is part of the reach below)
            if (!footprint_only && inst->print_volume_state != ModelInstancePVS_Inside)
                return false;
            const BoundingBoxf3 box = obj->instance_bounding_box(i);
            if (box.min.x() < lo.x() - EPSILON || box.max.x() > hi.x() + EPSILON || box.min.y() < lo.y() - EPSILON || box.max.y() > hi.y() + EPSILON)
                return false;
            if (!taken.empty() && !intersection(taken, outlines(inst)).empty())
                return false;
        }
    }
    return true;
}

Polygons Engine::Impl::outlines(const ModelInstance *instance) const
{
    const ModelObject *obj = instance->get_object();
    const auto        *sequence = process_config().option<ConfigOptionEnum<PrintSequence>>("print_sequence");
    if (sequence != nullptr && sequence->value == PrintSequence::ByObject)
        return {obj->convex_hull_2d(instance->get_matrix())};
    Polygons out;
    for (const ModelVolume *volume : obj->volumes)
        if (volume->is_model_part())
            out.push_back(volume->get_convex_hull_2d(instance->get_matrix()));
    return out;
}

void Engine::Impl::refit_objects()
{
    if (model.objects.empty())
        return;
    for (ModelObject *obj : model.objects)
        obj->invalidate_bounding_box();
    update_volume_state();
    place_wipe_tower();
    const BedInfo b = bed();
    for (int plate = 0; plate < plate_count(); ++plate) {
        // An object that is only too tall for the printer stays where it is: no other place helps it, and the other
        // objects keep their places. The slice reports it.
        if (layout_fits(true, plate))
            continue;

        // First the layout of the plate as a whole into the middle of what every nozzle reaches: the objects keep
        // their places relative to each other.
        Vec2d lo = b.bbox.min, hi = b.bbox.max;
        for (const Pointfs &area : b.extruder_areas) {
            if (area.size() < 3)
                continue;
            const BoundingBoxf reach(area);
            lo = lo.cwiseMax(reach.min);
            hi = hi.cwiseMin(reach.max);
        }
        BoundingBoxf3 all;
        for (const ModelObject *obj : model.objects)
            for (size_t i = 0; i < obj->instances.size(); ++i)
                if (lies_on(obj->instances[i], plate))
                    all.merge(obj->instance_bounding_box(i));
        const Vec2d delta = 0.5 * (lo + hi) - Vec2d(all.center().x(), all.center().y());
        for (ModelObject *obj : model.objects) {
            for (ModelInstance *inst : obj->instances)
                if (lies_on(inst, plate))
                    inst->set_offset(inst->get_offset() + Vec3d(delta.x(), delta.y(), 0.));
            obj->invalidate_bounding_box();
        }
        // A prime tower that the author placed goes along, as in Bambu Studio.
        if (plates[size_t(plate)].tower)
            *plates[size_t(plate)].tower += delta;
        update_volume_state();
        if (layout_fits(true, plate))
            continue;

        // Not enough room for the layout: a new one. What fits nowhere is put beside the plate.
        arrange_instances({}, nullptr, plate);
    }
    place_wipe_tower();
}

// ---------------------------------------------------------------------------------------
// project files
// ---------------------------------------------------------------------------------------

std::string Engine::Impl::match_filament_preset(const std::string &project_preset, const std::string &type, const std::string &vendor) const
{
    const std::string alias = strip_vendor_suffix(project_preset);
    const Preset     *by_type = nullptr, *generic = nullptr, *basic = nullptr, *by_vendor = nullptr;
    for (const Preset &preset : bundle->filaments) {
        if (!preset.is_system || !preset.is_compatible)
            continue;
        const std::string preset_alias = preset.alias.empty() ? strip_vendor_suffix(preset.name) : preset.alias;
        if (!alias.empty() && preset_alias == alias)
            return preset.name;
        if (type.empty())
            continue;
        const auto *preset_type = preset.config.option<ConfigOptionStrings>("filament_type");
        if (preset_type == nullptr || preset_type->values.empty() || preset_type->values.front() != type)
            continue;
        if (by_type == nullptr)
            by_type = &preset;
        if (generic == nullptr && boost::starts_with(preset_alias, "Generic "))
            generic = &preset;
        if (basic == nullptr && preset_alias == "Bambu " + type + " Basic")
            basic = &preset;
        if (by_vendor == nullptr && !vendor.empty())
            if (const auto *preset_vendor = preset.config.option<ConfigOptionStrings>("filament_vendor");
                preset_vendor != nullptr && !preset_vendor->values.empty() && preset_vendor->values.front() == vendor)
                by_vendor = &preset;
    }
    // Of the vendor's materials of this kind the plain one comes first.
    if (by_vendor != nullptr && basic != nullptr && vendor == "Bambu Lab")
        by_vendor = basic;
    for (const Preset *candidate : {by_vendor, basic, generic, by_type})
        if (candidate != nullptr)
            return candidate->name;
    return default_filament_name();
}

void Engine::Impl::apply_project_settings(const DynamicPrintConfig &config)
{
    // 1. the process preset of this printer that corresponds to the one of the project
    std::string wanted;
    if (const auto *opt = config.option<ConfigOptionString>("print_settings_id"))
        wanted = strip_vendor_suffix(opt->value);
    double layer_height = -1.;
    if (const auto *opt = config.option<ConfigOptionFloat>("layer_height"))
        layer_height = opt->value;

    const Preset *by_name = nullptr, *by_height = nullptr;
    double        best    = 1e9;
    for (const Preset &preset : bundle->prints) {
        if (!preset.is_system || !preset.is_compatible)
            continue;
        const std::string label = strip_vendor_suffix(preset.name);
        if (!wanted.empty() && label == wanted && by_name == nullptr)
            by_name = &preset;
        if (layer_height > 0.) {
            double       diff     = std::abs(preset.config.opt_float("layer_height") - layer_height);
            const bool   standard = label.find("Standard") != std::string::npos;
            // prefer the standard profile among those with the same layer height
            diff += standard ? 0. : 1e-4;
            if (diff < best) {
                best      = diff;
                by_height = &preset;
            }
        }
    }
    const Preset *preset = by_name != nullptr ? by_name : (best < 0.021 ? by_height : nullptr);
    if (preset != nullptr && preset->name != bundle->prints.get_selected_preset_name()) {
        try {
            select_process(preset->name);
        } catch (const std::exception &e) {
            BOOST_LOG_TRIVIAL(warning) << "Cannot select process " << preset->name << ": " << e.what();
        }
    }

    // 2. the model related settings that the author changed (the clumping detection stays off on a printer without
    // it, see set_setting())
    for (const auto &[key, value] : project_settings(config)) {
        try {
            set_setting("process", key, value);
        } catch (const std::exception &e) {
            BOOST_LOG_TRIVIAL(warning) << "Project setting " << key << " ignored: " << e.what();
        }
    }
}

// ---------------------------------------------------------------------------------------
// scene description
// ---------------------------------------------------------------------------------------

json Engine::Impl::scene() const
{
    json          out;
    const BedInfo b = bed();
    {
        json bed_json;
        bed_json["area"]   = points_to_json(b.area);
        bed_json["min"]    = {b.bbox.min.x(), b.bbox.min.y()};
        bed_json["max"]    = {b.bbox.max.x(), b.bbox.max.y()};
        bed_json["height"] = b.height;
        json areas         = json::array();
        for (const Pointfs &area : b.extruder_areas)
            areas.push_back(points_to_json(area));
        bed_json["extruder_areas"]   = std::move(areas);
        bed_json["extruder_heights"] = b.extruder_heights;
        bed_json["exclude"]          = points_to_json(b.exclude);
        out["bed"]                   = std::move(bed_json);
    }

    const int                    n        = std::max(1, int(filament_count()));
    const GlobalFeatureFilaments features = GlobalFeatureFilaments::from_config(process_config(), size_t(n));
    json                         objects  = json::array();
    bool                         all_inside = true;
    size_t                       triangles_total = 0;
    for (size_t i = 0; i < model.objects.size(); ++i) {
        const ModelObject *obj = model.objects[i];
        json               item;
        item["index"] = i;
        item["name"]  = obj->name;

        size_t        triangles = 0;
        json          parts     = json::array();
        std::set<int> filaments;
        bool          painted    = false;
        int           part_index = 0;
        json          paint      = {{"color", false}, {"support", false}, {"seam", false}};
        for (const ModelVolume *volume : obj->volumes) {
            if (!volume->is_model_part())
                continue;
            triangles += volume->mesh().facets_count();
            json part;
            part["index"]    = part_index++;
            part["name"]     = volume->name;
            part["filament"] = std::clamp(volume->extruder_id(), 1, n);
            part["painted"]  = !volume->mmu_segmentation_facets.empty();
            part["paint"]    = paint_kinds(*volume);
            for (const auto &kind : part["paint"].items())
                paint[kind.key()] = paint[kind.key()].get<bool>() || kind.value().get<bool>();
            painted          = painted || !volume->mmu_segmentation_facets.empty();
            parts.push_back(std::move(part));
            for (int id : volume->get_extruders(features))
                if (id > 0)
                    filaments.insert(std::min(id, n));
        }
        for (int id : range_filaments(*obj))
            filaments.insert(std::min(id, n));
        triangles_total += triangles;
        int object_filament = 1;
        if (const ConfigOption *opt = obj->config.option("extruder"))
            object_filament = std::clamp(opt->getInt(), 1, n);
        item["filament"]  = object_filament;
        item["filaments"] = filaments;
        item["painted"]   = painted;
        item["paint"]     = std::move(paint);
        item["support_enforcers"] = support_enforcers_json(*obj, process_config(), this->paint.get(), model);
        item["triangles"] = triangles;
        item["parts"]     = std::move(parts);

        json          instances = json::array();
        std::set<int> on_plates;
        // "size" is that of the first copy on the current plate (copies on other plates can be turned differently),
        // else that of the first copy.
        bool size_of_current_plate = false;
        for (size_t k = 0; k < obj->instances.size(); ++k) {
            const ModelInstance *inst = obj->instances[k];
            const BoundingBoxf3  box  = obj->instance_bounding_box(k);
            const int            plate = plate_of(inst);
            json                 ji;
            ji["index"]    = k;
            ji["plate"]    = plate;
            on_plates.insert(plate);
            ji["offset"]   = vec3_json(inst->get_offset());
            ji["rotation"] = vec3_json(inst->get_rotation());
            ji["scale"]    = vec3_json(inst->get_scaling_factor());
            ji["inside"]   = inst->print_volume_state == ModelInstancePVS_Inside;
            ji["min"]      = vec3_json(box.min);
            ji["max"]      = vec3_json(box.max);
            const Transform3d &m = inst->get_matrix();
            json               matrix = json::array();
            for (int c = 0; c < 4; ++c)
                for (int r = 0; r < 4; ++r)
                    matrix.push_back(m(r, c));
            ji["matrix"] = std::move(matrix); // column major, as OpenGL expects it
            if (plate == current_plate)
                all_inside = all_inside && inst->print_volume_state == ModelInstancePVS_Inside;
            if (k == 0 || (plate == current_plate && !size_of_current_plate))
                item["size"] = vec3_json(box.size());
            size_of_current_plate = size_of_current_plate || plate == current_plate;
            instances.push_back(std::move(ji));
        }
        item["instances"] = std::move(instances);
        item["plates"]    = on_plates;
        objects.push_back(std::move(item));
    }
    out["objects"]        = std::move(objects);
    out["all_inside"]     = all_inside;
    out["triangles"]      = triangles_total;
    out["filaments_used"] = used_filaments();
    out["current_plate"]  = current_plate;
    out["plates"]         = plates_list();
    {
        json changes = json::array();
        for (const RangeChange &change : range_changes())
            changes.push_back({{"object", change.object_index}, {"name", change.name}, {"min_z", change.min_z}, {"max_z", change.max_z},
                               {"from", change.from}, {"to", change.to}});
        out["range_changes"] = std::move(changes);
    }
    out["paint_session"]  = paint_session_json(paint.get(), model);
    if (const std::optional<WipeTowerBox> tower = wipe_tower_box()) {
        json t;
        t["x"]      = b.bbox.min.x() + tower->x;
        t["y"]      = b.bbox.min.y() + tower->y;
        t["width"]  = tower->width;
        t["depth"]  = tower->depth;
        t["height"] = tower->height;
        t["brim"]   = tower->brim;
        out["wipe_tower"] = std::move(t);
    } else {
        out["wipe_tower"] = nullptr;
    }
    return out;
}

// ---------------------------------------------------------------------------------------
// import
// ---------------------------------------------------------------------------------------

std::string Engine::open_file(const std::string &path, const ProgressFn &progress)
{
    p->require_init();
    p->pending.reset();

    auto imp  = std::make_unique<PendingImport>();
    imp->path = path;
    read_model_file(path, 0, progress, imp->model, imp->plates, imp->config, imp->is_project);

    json out;
    out["project"] = imp->is_project;
    out["name"]    = fs::path(path).filename().string();
    out["objects"] = imp->model.objects.size();
    size_t triangles = 0;
    for (const ModelObject *obj : imp->model.objects)
        triangles += obj->facets_count();
    out["triangles"] = triangles;

    json plates = json::array();
    if (imp->is_project)
        for (size_t i = 0; i < imp->plates.size(); ++i) {
            json plate;
            plate["index"]   = i + 1;
            plate["name"]    = imp->plates[i]->plate_name;
            plate["objects"] = imp->plates[i]->obj_inst_map.size();
            json own = json::array();
            for (const char *key : PLATE_SETTING_KEYS)
                if (const ConfigOption *opt = imp->plates[i]->config.option(key))
                    own.push_back(setting_entry(key, opt->serialize()));
            plate["settings"] = std::move(own);
            int changes = 0, skipped = 0;
            if (const auto it = imp->model.plates_custom_gcodes.find(int(i)); it != imp->model.plates_custom_gcodes.end())
                kept_layer_changes(it->second, changes, skipped);
            plate["layer_changes"] = changes;
            plate["layer_skipped"] = skipped;
            plates.push_back(std::move(plate));
        }
    out["plates"]       = std::move(plates);
    out["keeps_plates"] = has_plate_layout(*imp);

    json filaments = json::array();
    json settings  = json::array();
    if (imp->is_project) {
        if (const auto *opt = imp->config.option<ConfigOptionStrings>("filament_colour"))
            imp->filament_colors = opt->values;
        if (const auto *opt = imp->config.option<ConfigOptionStrings>("filament_settings_id"))
            imp->filament_presets = opt->values;
        if (const auto *opt = imp->config.option<ConfigOptionStrings>("filament_type"))
            imp->filament_types = opt->values;
        for (size_t i = 0; i < imp->filament_colors.size(); ++i) {
            json f;
            f["color"]  = normalize_color(imp->filament_colors[i]);
            f["type"]   = i < imp->filament_types.size() ? imp->filament_types[i] : std::string();
            f["preset"] = i < imp->filament_presets.size() ? imp->filament_presets[i] : std::string();
            filaments.push_back(std::move(f));
        }
        for (const auto &[key, value] : project_settings(imp->config))
            settings.push_back(setting_entry(key, value));
        if (const auto *opt = imp->config.option<ConfigOptionString>("printer_settings_id"))
            out["printer"] = opt->value;
        if (const auto *opt = imp->config.option<ConfigOptionString>("print_settings_id"))
            out["process"] = opt->value;
        if (const auto *opt = imp->config.option<ConfigOptionFloat>("layer_height"))
            out["layer_height"] = opt->value;
    } else if (!is_step(path) && !is_step_result(path)) {
        // STEP has explicit units. OCCT already converts them to millimetres.
        if (imp->model.looks_like_saved_in_meters())
            imp->unit_hint = "m";
        else if (imp->model.looks_like_imperial_units())
            imp->unit_hint = "in";
    }
    out["filaments"] = std::move(filaments);
    out["settings"]  = std::move(settings);
    out["unit_hint"] = imp->unit_hint;

    p->pending = std::move(imp);
    if (progress)
        progress(100, std::string());
    return out.dump();
}

void Engine::discard_pending()
{
    p->require_init();
    p->pending.reset();
}

std::string Engine::import_pending(const std::string &options_json)
{
    p->require_init();
    if (!p->pending)
        throw Error("No file has been opened");
    json options = json::object();
    try {
        if (!options_json.empty())
            options = json::parse(options_json);
    } catch (const std::exception &) {
        throw Error("Invalid import options");
    }
    const int    plate         = options.value("plate", 0);
    const double scale         = options.value("scale", 1.0);
    const bool   use_filaments = options.value("use_filaments", true);
    const bool   use_settings  = options.value("use_settings", true);
    const bool   keep_plates   = options.value("keep_plates", false);
    if (keep_plates)
        p->refuse_while_painting();
    if (!(scale > 0.) || !std::isfinite(scale))
        throw Error("Invalid scale");

    // Plate layout of the project file.
    Vec2d        plate_origin(0., 0.);
    double       file_w = 0., file_d = 0.;
    BoundingBoxf file_area;
    if (p->pending->is_project)
        if (const auto *area = p->pending->config.option<ConfigOptionPoints>("printable_area"); area != nullptr && area->values.size() >= 3) {
            file_area = BoundingBoxf(area->values);
            file_w    = file_area.size().x();
            file_d    = file_area.size().y();
        }
    const bool has_grid = file_w > 1. && file_d > 1.;

    // With "keep_plates" the plates of a project become plates of the scene: they replace the plates of an empty
    // scene and are added after the last plate otherwise. Without plates of its own (or without their size) a file
    // goes onto the current plate.
    const bool scene_was_empty = p->model.objects.empty();
    const int  file_plates     = p->pending->is_project ? int(p->pending->plates.size()) : 0;
    const bool as_plates       = keep_plates && plate <= 0 && file_plates > 0 && has_grid;
    const int  first_plate     = as_plates ? (scene_was_empty ? 0 : p->plate_count()) : p->current_plate;
    if (as_plates && first_plate + file_plates > MAX_PLATES)
        throw Error((boost::format(translate("A project can have at most %1% plates.")) % MAX_PLATES).str(), "too_many_plates");

    std::unique_ptr<PendingImport> imp = std::move(p->pending);
    const int                      plate_count = int(imp->plates.size());
    Model                         *src = &imp->model;
    Model                          plate_model;
    if (imp->is_project && plate > 0 && plate_count > 1) {
        if (plate > plate_count)
            throw Error("Invalid plate");
        PlateDataPtrs      plates;
        DynamicPrintConfig config;
        bool               is_project = true;
        read_model_file(imp->path, plate, nullptr, plate_model, plates, config, is_project);
        release_PlateData_list(plates);
        src = &plate_model;
    }

    if (has_grid && plate > 0 && plate_count > 1) {
        const int cols = plate_columns(plate_count);
        plate_origin   = Vec2d(((plate - 1) % cols) * file_w * (1. + PLATE_GAP), -((plate - 1) / cols) * file_d * (1. + PLATE_GAP));
        // An object can have copies on several plates: keep those of the selected plate.
        for (ModelObject *obj : src->objects) {
            if (obj->instances.size() < 2)
                continue;
            std::vector<size_t> elsewhere;
            for (size_t i = 0; i < obj->instances.size(); ++i) {
                const Vec3d c = obj->instance_bounding_box(i).center();
                const bool  on_plate = c.x() >= plate_origin.x() - 0.1 * file_w && c.x() <= plate_origin.x() + 1.1 * file_w &&
                                       c.y() >= plate_origin.y() - 0.1 * file_d && c.y() <= plate_origin.y() + 1.1 * file_d;
                if (!on_plate)
                    elsewhere.push_back(i);
            }
            if (elsewhere.size() < obj->instances.size())
                for (auto it = elsewhere.rbegin(); it != elsewhere.rend(); ++it)
                    obj->delete_instance(*it);
        }
    }

    const bool    plate_was_empty = as_plates || p->instances_on(p->current_plate).empty();
    const size_t  max_filaments   = size_t(EnforcerBlockerType::ExtruderMax);
    int           max_filament    = 1;
    for (const ModelObject *obj : src->objects)
        max_filament = std::max(max_filament, max_filament_of(*obj));

    // What the file plans at the layers of its plates goes with them where it is clear what it belongs to: with the
    // plates themselves, or with the only plate of the import onto an empty plate. Together with other plates or
    // with what lies on the plate already, a pause at a height would hit other objects than it was planned for, so
    // it stays out (open_file() counts it for the notice). The filaments of the changes are filaments of the import.
    std::map<int, CustomGCode::Info> layer_changes; // plate of the scene -> what it gets
    if (imp->is_project) {
        const std::map<int, CustomGCode::Info> &planned = imp->model.plates_custom_gcodes; // by 0-based plate of the file
        int                                     changes = 0, skipped = 0;
        if (as_plates) {
            for (const auto &[k, info] : planned)
                if (k >= 0 && k < file_plates)
                    layer_changes[first_plate + k] = kept_layer_changes(info, changes, skipped);
        } else if (plate_was_empty && (plate_count <= 1 || plate > 0)) {
            if (const auto it = planned.find(plate_count <= 1 ? 0 : plate - 1); it != planned.end())
                layer_changes[p->current_plate] = kept_layer_changes(it->second, changes, skipped);
        }
        for (auto it = layer_changes.begin(); it != layer_changes.end();)
            it = it->second.gcodes.empty() ? layer_changes.erase(it) : std::next(it);
        for (const auto &entry : layer_changes)
            for (const CustomGCode::Item &item : entry.second.gcodes)
                if (item.type == CustomGCode::ToolChange)
                    max_filament = std::max(max_filament, item.extruder);
    }

    if (imp->is_project && scene_was_empty && use_filaments && !imp->filament_colors.empty()) {
        const size_t n = std::min(max_filaments, std::max(imp->filament_colors.size(), size_t(max_filament)));
        // which nozzle prints which filament, if the project was made for a printer with the same number of nozzles
        std::vector<int> nozzle_of;
        if (const auto *diameters = imp->config.option<ConfigOptionFloatsNullable>("nozzle_diameter");
            diameters != nullptr && int(diameters->values.size()) == p->extruder_count() && p->extruder_count() > 1)
            if (const auto *maps = imp->config.option<ConfigOptionInts>("filament_map"))
                nozzle_of = maps->values;
        json arr = json::array();
        for (size_t i = 0; i < n; ++i) {
            json f;
            f["preset"]   = p->match_filament_preset(i < imp->filament_presets.size() ? imp->filament_presets[i] : std::string(),
                                                     i < imp->filament_types.size() ? imp->filament_types[i] : std::string());
            f["color"]    = i < imp->filament_colors.size() ? imp->filament_colors[i] : p->default_filament_color(i);
            f["extruder"] = i < nozzle_of.size() ? nozzle_of[i] : p->main_extruder();
            arr.push_back(std::move(f));
        }
        p->set_filaments(arr);
    } else {
        p->ensure_filament_count(std::min(max_filaments, size_t(max_filament)));
    }
    if (imp->is_project && scene_was_empty && use_settings)
        p->apply_project_settings(imp->config);

    const BedInfo              bed = p->bed();
    std::vector<ModelObject *> added_objects;
    for (const ModelObject *source : src->objects) {
        ModelObject *obj = p->model.add_object(*source);
        if (obj->instances.empty())
            obj->add_instance();
        added_objects.push_back(obj);
    }

    if (!imp->is_project) {
        // Plain geometry: one copy in the middle of the plate, standing on the bed.
        const Vec2d center = bed.center();
        for (ModelObject *obj : added_objects) {
            obj->center_around_origin();
            while (obj->instances.size() > 1)
                obj->delete_last_instance();
            ModelInstance *inst = obj->instances.front();
            inst->set_offset(Vec3d(center.x(), center.y(), 0.));
            if (scale != 1.)
                inst->set_scaling_factor(Vec3d(scale, scale, scale));
            obj->invalidate_bounding_box();
            obj->ensure_on_bed();
        }
        for (const ModelObject *obj : added_objects)
            for (const ModelInstance *inst : obj->instances)
                p->put_on_plate(inst, p->current_plate);
    } else if (!as_plates) {
        // Project: keep the layout that the author chose, moved onto this plate.
        BoundingBoxf3 box;
        for (const ModelObject *obj : added_objects)
            for (size_t i = 0; i < obj->instances.size(); ++i)
                box.merge(obj->instance_bounding_box(i));
        const bool same_bed = has_grid && std::abs(file_w - bed.bbox.size().x()) < 1. && std::abs(file_d - bed.bbox.size().y()) < 1. &&
                              (plate > 0 || plate_count <= 1);
        const Vec2d delta = same_bed ? Vec2d(-plate_origin) : Vec2d(bed.center() - Vec2d(box.center().x(), box.center().y()));
        for (ModelObject *obj : added_objects) {
            for (ModelInstance *inst : obj->instances)
                inst->set_offset(inst->get_offset() + Vec3d(delta.x(), delta.y(), 0.));
            obj->invalidate_bounding_box();
        }
        for (const ModelObject *obj : added_objects)
            for (const ModelInstance *inst : obj->instances)
                p->put_on_plate(inst, p->current_plate);
    } else {
        // Project with its plates: every copy goes onto the plate of the file that it lies on (the first one that it
        // touches, as Bambu Studio decides it when it loads a project, else the nearest one), with the layout that
        // the author chose there.
        const int cols   = plate_columns(file_plates);
        auto      origin = [&](int k) { return Vec2d((k % cols) * file_w * (1. + PLATE_GAP), -(k / cols) * file_d * (1. + PLATE_GAP)); };
        std::vector<std::pair<ModelInstance *, int>> placed; // copy -> plate of the file
        for (ModelObject *obj : added_objects)
            for (size_t i = 0; i < obj->instances.size(); ++i) {
                const BoundingBoxf3 box = obj->instance_bounding_box(i);
                int                 on  = -1;
                for (int k = 0; k < file_plates && on < 0; ++k) {
                    const Vec2d lo = file_area.min + origin(k), hi = file_area.max + origin(k);
                    if (box.min.x() < hi.x() && box.max.x() > lo.x() && box.min.y() < hi.y() && box.max.y() > lo.y())
                        on = k;
                }
                if (on < 0) {
                    double nearest = std::numeric_limits<double>::max();
                    for (int k = 0; k < file_plates; ++k) {
                        const Vec2d  center   = file_area.center() + origin(k);
                        const double distance = (Vec2d(box.center().x(), box.center().y()) - center).squaredNorm();
                        if (distance < nearest) {
                            nearest = distance;
                            on      = k;
                        }
                    }
                }
                placed.emplace_back(obj->instances[i], std::max(on, 0));
            }
        if (scene_was_empty) {
            // (the slices go with the plates)
            p->plates.clear();
            p->instance_plates.clear();
            p->toolpaths_of.reset();
            p->model.plates_custom_gcodes.clear();
        }
        // On a plate of the same size the copies keep their places, and so does the prime tower (Bambu Studio keeps
        // its place per plate in wipe_tower_x / wipe_tower_y, padded with the first one); else the layout of each
        // plate is centred on it.
        const bool same_bed = std::abs(file_w - bed.bbox.size().x()) < 1. && std::abs(file_d - bed.bbox.size().y()) < 1.;
        const auto *tower_x = imp->config.option<ConfigOptionFloats>("wipe_tower_x");
        const auto *tower_y = imp->config.option<ConfigOptionFloats>("wipe_tower_y");
        for (int k = 0; k < file_plates; ++k) {
            PlateInfo info{imp->plates[size_t(k)]->plate_name};
            if (same_bed && tower_x != nullptr && tower_y != nullptr && !tower_x->values.empty() && !tower_y->values.empty())
                info.tower = Vec2d(tower_x->get_at(size_t(k)), tower_y->get_at(size_t(k)));
            p->plates.push_back(std::move(info));
        }
        p->current_plate = first_plate;

        std::vector<BoundingBoxf> layouts(static_cast<size_t>(file_plates));
        for (const auto &[inst, k] : placed) {
            const ModelObject *obj = inst->get_object();
            const auto         it  = std::find(obj->instances.begin(), obj->instances.end(), inst);
            const BoundingBoxf3 box = obj->instance_bounding_box(size_t(it - obj->instances.begin()));
            layouts[size_t(k)].merge(BoundingBoxf(Vec2d(box.min.x(), box.min.y()), Vec2d(box.max.x(), box.max.y())));
        }
        for (const auto &[inst, k] : placed) {
            const Vec2d delta = same_bed ? Vec2d(-origin(k)) : Vec2d(bed.center() - layouts[size_t(k)].center());
            inst->set_offset(inst->get_offset() + Vec3d(delta.x(), delta.y(), 0.));
            p->put_on_plate(inst, first_plate + k);
        }
        for (ModelObject *obj : added_objects)
            obj->invalidate_bounding_box();
    }

    // Line widths and other settings that the objects of a project got for another nozzle size do not suit this one,
    // as on a change of the printer.
    if (imp->is_project) {
        double project_nozzle = 0.;
        if (const auto *opt = imp->config.option<ConfigOptionString>("printer_variant"); opt != nullptr && !opt->value.empty())
            project_nozzle = string_to_double_decimal_point(opt->value);
        else if (const auto *diameters = imp->config.option<ConfigOptionFloatsNullable>("nozzle_diameter");
                 diameters != nullptr && !diameters->values.empty() && !diameters->is_nil(0))
            project_nozzle = diameters->values.front();
        const double nozzle = string_to_double_decimal_point(p->printer_config().opt_string("printer_variant"));
        if (project_nozzle > 0. && std::abs(project_nozzle - nozzle) > 1e-3)
            p->drop_nozzle_bound_object_settings(added_objects);
    }

    for (auto &[target, info] : layer_changes)
        p->model.plates_custom_gcodes[target] = std::move(info);

    p->clamp_object_filaments();
    p->update_volume_state();
    p->place_wipe_tower();

    std::set<const ModelInstance *> added;
    for (const ModelObject *obj : added_objects)
        for (const ModelInstance *inst : obj->instances)
            added.insert(inst);

    // Whether the copies on a plate (all of them added now) need a new layout.
    auto layout_needed = [&](int target, bool needs_arrange) {
        for (const ModelInstance *inst : added)
            if (p->lies_on(inst, target))
                needs_arrange = needs_arrange || inst->print_volume_state != ModelInstancePVS_Inside;
        if (!needs_arrange)
            if (const std::optional<WipeTowerBox> tower = p->wipe_tower_box(target)) {
                // The prime tower needs its place as well, with a little room around it. As for the places that
                // the printer needs, the outlines of a copy count, not its bounding box.
                const double  gap = tower->brim + 2.;
                const double  x0 = bed.bbox.min.x() + tower->x - gap, y0 = bed.bbox.min.y() + tower->y - gap;
                const double  x1 = x0 + tower->width + 2. * gap, y1 = y0 + tower->depth + 2. * gap;
                const Polygon place({{scaled(x0), scaled(y0)}, {scaled(x1), scaled(y0)}, {scaled(x1), scaled(y1)}, {scaled(x0), scaled(y1)}});
                for (const ModelInstance *inst : added)
                    if (p->lies_on(inst, target) && !intersection(Polygons{place}, p->outlines(inst)).empty())
                        needs_arrange = true;
            }
        // A project made for another printer can have objects where this one needs the plate for itself, or where the
        // nozzle of their filament does not reach: the slice would refuse them.
        if (!needs_arrange && imp->is_project)
            needs_arrange = !p->layout_fits(false, target);
        return needs_arrange;
    };
    if (as_plates) {
        for (int target = first_plate; target < first_plate + file_plates; ++target)
            if (layout_needed(target, false))
                p->arrange_instances({}, nullptr, target);
    } else if (layout_needed(p->current_plate, !plate_was_empty || (!imp->is_project && added.size() > 1))) {
        if (plate_was_empty)
            p->arrange_instances({});
        else
            p->place_new_instances(added);
    }
    return p->scene().dump();
}

std::string Engine::add_model_file(const std::string &path, const ProgressFn &progress)
{
    open_file(path, progress);
    return import_pending();
}

// ---------------------------------------------------------------------------------------
// scene operations
// ---------------------------------------------------------------------------------------

void Engine::clear_scene()
{
    p->require_init();
    p->refuse_while_painting();
    p->model.clear_objects();
    p->model.plates_custom_gcodes.clear();
    // a new project: one plate without a name
    p->plates.assign(1, PlateInfo());
    p->current_plate = 0;
    p->instance_plates.clear();
    p->toolpaths_of.reset();
    p->place_wipe_tower();
}

std::string Engine::scene_json() const
{
    p->require_init();
    return p->scene().dump();
}

MeshData Engine::object_mesh(int object_index) const
{
    p->require_init();
    const ModelObject *obj = p->object_at(object_index);
    const int          n   = std::max(1, int(p->filament_count()));
    MeshData           out;
    // in a colour session the session's display data shows the colours
    const bool         colors = !paint_hides_colors(p->paint.get(), p->model, obj);

    auto append = [&out](const indexed_triangle_set &its, const Transform3d &trafo, int filament) {
        if (its.indices.empty())
            return;
        const uint32_t base = uint32_t(out.positions.size() / 3);
        out.positions.reserve(out.positions.size() + its.vertices.size() * 3);
        for (const stl_vertex &v : its.vertices) {
            const Vec3d w = trafo * v.cast<double>();
            out.positions.push_back(float(w.x()));
            out.positions.push_back(float(w.y()));
            out.positions.push_back(float(w.z()));
        }
        MeshPart part;
        part.first_index = int(out.indices.size());
        part.index_count = int(its.indices.size() * 3);
        part.filament    = filament;
        // keep the faces pointing outwards when the part is mirrored
        const bool flip = trafo.linear().determinant() < 0.;
        out.indices.reserve(out.indices.size() + its.indices.size() * 3);
        for (const stl_triangle_vertex_indices &f : its.indices) {
            out.indices.push_back(base + uint32_t(f[0]));
            out.indices.push_back(base + uint32_t(f[flip ? 2 : 1]));
            out.indices.push_back(base + uint32_t(f[flip ? 1 : 2]));
        }
        out.parts.push_back(part);
    };

    for (const ModelVolume *volume : obj->volumes) {
        if (!volume->is_model_part())
            continue;
        const int          base_filament = std::clamp(volume->extruder_id(), 1, n);
        const Transform3d &matrix        = volume->get_matrix();
        if (colors && !volume->mmu_segmentation_facets.empty()) {
            // colour painted part: one sub mesh per filament
            std::vector<indexed_triangle_set> per_filament;
            volume->mmu_segmentation_facets.get_facets(*volume, per_filament);
            for (size_t t = 0; t < per_filament.size(); ++t)
                append(per_filament[t], matrix, t == 0 ? base_filament : std::clamp(int(t), 1, n));
        } else {
            append(volume->mesh().its, matrix, base_filament);
        }
    }
    return out;
}

void Engine::remove_object(int object_index)
{
    p->require_init();
    p->refuse_while_painting();
    ModelObject *obj = p->object_at(object_index);
    // The copies on the current plate go; the object goes with its last copy.
    if (!obj->instances.empty()) {
        const std::vector<size_t> here = p->copies_on_current_plate(*obj);
        if (here.size() < obj->instances.size()) {
            for (auto it = here.rbegin(); it != here.rend(); ++it) {
                p->instance_plates.erase(obj->instances[*it]->id().id);
                obj->delete_instance(*it);
            }
            obj->invalidate_bounding_box();
            p->drop_layer_changes_of_empty_plates();
            p->update_volume_state();
            p->place_wipe_tower();
            return;
        }
    }
    for (const ModelInstance *inst : obj->instances)
        p->instance_plates.erase(inst->id().id);
    p->model.delete_object(size_t(object_index));
    p->drop_layer_changes_of_empty_plates();
    p->update_volume_state();
    p->place_wipe_tower();
}

int Engine::set_instance_count(int object_index, int count)
{
    p->require_init();
    ModelObject *obj = p->object_at(object_index);
    count            = std::clamp(count, 1, 200);
    if (obj->instances.empty())
        p->put_on_plate(obj->add_instance(), p->current_plate);
    // Only the copies on the current plate count; those on other plates stay as they are.
    auto on_plate = [&]() {
        std::vector<size_t> out;
        for (size_t i = 0; i < obj->instances.size(); ++i)
            if (p->lies_on(obj->instances[i], p->current_plate))
                out.push_back(i);
        return out;
    };
    std::vector<size_t> here = on_plate();
    while (int(here.size()) > count) {
        obj->delete_instance(here.back());
        here.pop_back();
    }
    // New copies are made from the first copy on the plate, or from the first one of the object.
    const ModelInstance            *model_copy = obj->instances[here.empty() ? 0 : here.front()];
    std::set<const ModelInstance *> added;
    for (int k = int(here.size()); k < count; ++k) {
        ModelInstance *inst = obj->add_instance(*model_copy);
        p->put_on_plate(inst, p->current_plate);
        added.insert(inst);
    }
    obj->invalidate_bounding_box();
    if (!added.empty()) {
        // Copies that find no place on the plate are not kept.
        for (const ModelInstance *inst : p->place_new_instances(added, obj)) {
            const auto it = std::find(obj->instances.begin(), obj->instances.end(), inst);
            if (it != obj->instances.end())
                obj->delete_instance(size_t(it - obj->instances.begin()));
        }
        obj->invalidate_bounding_box();
    }
    p->update_volume_state();
    p->place_wipe_tower();
    return int(on_plate().size());
}

void Engine::set_instance_transform(int object_index, int instance_index, const double offset[3], const double rotation[3],
                                    const double scale[3])
{
    p->require_init();
    ModelObject *obj = p->object_at(object_index);
    if (instance_index < 0 || size_t(instance_index) >= obj->instances.size())
        throw Error("Invalid instance index");
    for (int i = 0; i < 3; ++i)
        if (!std::isfinite(offset[i]) || !std::isfinite(rotation[i]) || !std::isfinite(scale[i]) || std::abs(scale[i]) < 1e-6)
            throw Error("Invalid transformation");
    ModelInstance *inst = obj->instances[size_t(instance_index)];
    inst->set_offset(Vec3d(offset[0], offset[1], offset[2]));
    inst->set_rotation(Vec3d(rotation[0], rotation[1], rotation[2]));
    inst->set_scaling_factor(Vec3d(std::abs(scale[0]), std::abs(scale[1]), std::abs(scale[2])));
    inst->set_mirror(Vec3d(scale[0] < 0. ? -1. : 1., scale[1] < 0. ? -1. : 1., scale[2] < 0. ? -1. : 1.));
    obj->invalidate_bounding_box();
    p->update_volume_state();
    p->place_wipe_tower();
}

void Engine::set_object_filament(int object_index, int part_index, int filament)
{
    p->require_init();
    ModelObject *obj = p->object_at(object_index);
    if (filament < 1 || size_t(filament) > p->filament_count())
        throw Error("Invalid filament");
    if (part_index < 0) {
        obj->config.set_key_value("extruder", new ConfigOptionInt(filament));
        for (ModelVolume *volume : obj->volumes)
            if (volume->is_model_part())
                volume->config.erase("extruder");
    } else {
        int index = 0;
        ModelVolume *target = nullptr;
        for (ModelVolume *volume : obj->volumes)
            if (volume->is_model_part() && index++ == part_index)
                target = volume;
        if (target == nullptr)
            throw Error("Invalid part index");
        target->config.set_key_value("extruder", new ConfigOptionInt(filament));
    }
    p->place_wipe_tower();
}

void Engine::rotate_object(int object_index, int axis, double angle_rad)
{
    p->require_init();
    ModelObject *obj = p->object_at(object_index);
    if (axis < 0 || axis > 2 || !std::isfinite(angle_rad))
        throw Error("Invalid rotation");
    const Vec3d    direction = axis == 0 ? Vec3d::UnitX() : (axis == 1 ? Vec3d::UnitY() : Vec3d::UnitZ());
    const Matrix3d rotation  = Eigen::AngleAxisd(angle_rad, direction).toRotationMatrix();
    // (the copies on the current plate; those on other plates keep their turn and their places)
    for (size_t i : p->copies_on_current_plate(*obj))
        obj->instances[i]->rotate(rotation);
    obj->invalidate_bounding_box();
    p->drop_copies_to_bed(*obj);
    p->update_volume_state();
    p->place_wipe_tower();
}

void Engine::drop_to_bed(int object_index)
{
    p->require_init();
    ModelObject *obj = p->object_at(object_index);
    p->copies_on_current_plate(*obj);
    obj->invalidate_bounding_box();
    p->drop_copies_to_bed(*obj);
    p->update_volume_state();
}

void Engine::auto_orient(int object_index)
{
    p->require_init();
    ModelObject *obj = p->object_at(object_index);
    try {
        orientation::orient(obj);
    } catch (const std::exception &e) {
        throw Error(e.what());
    }
    // The object itself is turned, so its copies on every plate are; each plate's copies stand on its bed.
    obj->invalidate_bounding_box();
    for (int plate = 0; plate < p->plate_count(); ++plate)
        p->drop_copies_to_bed(*obj, plate);
    p->update_volume_state();
    p->place_wipe_tower();
}

bool Engine::arrange()
{
    p->require_init();
    return p->arrange_instances({});
}

} // namespace slicy
