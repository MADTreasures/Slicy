// Internal state of slicy::Engine. Not part of the public interface.
#pragma once

#include "slicy_core.hpp"

#include <array>
#include <atomic>
#include <cstdint>
#include <locale>
#include <map>
#include <memory>
#include <mutex>
#include <optional>
#include <set>
#include <sstream>
#include <string>
#include <vector>

#include <nlohmann/json.hpp>
#include <tbb/global_control.h>

#include "libslic3r/libslic3r.h"
#include "libslic3r/AppConfig.hpp"
#include "libslic3r/BuildVolume.hpp"
#include "libslic3r/Format/bbs_3mf.hpp"
#include "libslic3r/GCode/GCodeProcessor.hpp"
#include "libslic3r/Model.hpp"
#include "libslic3r/PresetBundle.hpp"
#include "libslic3r/Print.hpp"
#include "libslic3r/PrintConfig.hpp"

namespace slicy {

using json = nlohmann::json;

// Geometry of the build plate of the selected printer.
struct BedInfo
{
    Slic3r::Pointfs              area;             // printable area (mm)
    double                       height = 0.;      // printable height
    std::vector<Slic3r::Pointfs> extruder_areas;   // per extruder reachable area (dual nozzle printers)
    std::vector<double>          extruder_heights; // per extruder printable height
    Slic3r::Pointfs              exclude;          // area that must stay free (purge / calibration zone)
    Slic3r::BoundingBoxf         bbox;             // bounding box of `area`

    Slic3r::Vec2d         center() const { return 0.5 * (bbox.min + bbox.max); }
    Slic3r::BuildVolume   build_volume() const { return Slic3r::BuildVolume(area, height, extruder_areas, extruder_heights); }
    Slic3r::BoundingBoxf3 volume_box() const
    {
        return Slic3r::BoundingBoxf3(Slic3r::Vec3d(bbox.min.x(), bbox.min.y(), 0.), Slic3r::Vec3d(bbox.max.x(), bbox.max.y(), height));
    }
};

// Footprint reserved for the prime tower (only present when more than one filament is printed).
struct WipeTowerBox
{
    double x = 0., y = 0.; // lower left corner, relative to the plate origin
    double width = 0., depth = 0.;
    double brim   = 0.;    // width of the brim around the tower
    double height = 0.;    // height of the tallest object
};

// What slicing a plate gave (Engine::slice(), Engine::slice_all()). It belongs to the plate for as long as nothing that
// the slice depends on changes (Engine::Impl::slice_fingerprint()); a plate that is removed takes it along.
struct PlateSlice
{
    std::uint64_t fingerprint = 0;
    // The summary as slice() returns it, without "output" and "size"; null if the plate could not be sliced.
    json summary;
    // Why the plate could not be sliced (code and text of the Error), if it could not.
    // Only reasons that stay while the plate stays the same are kept (see Engine::Impl::slice_plate()).
    std::string error_code, error_message;
    // The G-code of the plate in the temporary directory; it is removed together with this.
    std::string gcode_path;
    // What a print file records about the slice: Bambu Studio keeps it with the G-code result and the Print of the
    // plate, which the engine does not keep for every plate.
    std::unique_ptr<Slic3r::PlateData> record;
    Slic3r::PlateBBoxData              first_layer;

    PlateSlice() = default;
    PlateSlice(const PlateSlice &)            = delete;
    PlateSlice &operator=(const PlateSlice &) = delete;
    ~PlateSlice();
    bool sliced() const { return !summary.is_null(); }
    bool printable() const { return sliced() && summary.value("printable", false); }
};

// A build plate of the project. Bambu Studio keeps its plates in the user interface (PartPlate); the engine keeps
// what matters without one: the name and the place of the prime tower. Which copies lie on a plate is kept per copy
// (Engine::Impl::instance_plates).
struct PlateInfo
{
    std::string name;
    // Where the author of a project put the prime tower of the plate (lower left corner, relative to the plate
    // origin, as Bambu Studio keeps wipe_tower_x / wipe_tower_y). Without one it stands where the printer puts it.
    std::optional<Slic3r::Vec2d> tower;
    // The last slice of the plate, if any; whether it is still valid says Engine::Impl::slice_of().
    std::shared_ptr<PlateSlice> slice;
};

// A height range of an object whose layer height the nozzles that print it cannot print: the slice prints it with
// `to` instead of `from` (the object keeps `from`).
struct RangeChange
{
    size_t      object_index = 0;
    std::string name;
    double      min_z = 0., max_z = 0.;
    double      from = 0., to = 0.;
};

// Bambu Studio's limit of plates per project (MAX_PLATE_COUNT).
constexpr int MAX_PLATES = 36;
// For the functions below that take a plate: the current one, or all plates together.
constexpr int CURRENT_PLATE = -1;
constexpr int ALL_PLATES    = -2;

// A file that has been read but not yet added to the plate.
// While it lives, the model shows what is planned at the layers of one plate (Model::plates_custom_gcodes) as that
// of its first and current plate, and nothing of the other plates. Bambu Studio has a Print for every plate; here one
// Print slices all plates, one after the other, and compares what is planned for "the current plate" with what it
// had at its last run (Print::apply()). Shown like this, another plate is a change that the Print sees. The same
// serves the print file of one plate, which lists it as plate 1.
struct OnePlateLayerChanges
{
    OnePlateLayerChanges(Slic3r::Model &model, int plate) : m_model(model), m_current(model.curr_plate_index)
    {
        m_all.swap(model.plates_custom_gcodes);
        if (const auto it = m_all.find(plate); it != m_all.end() && !it->second.gcodes.empty())
            model.plates_custom_gcodes.emplace(0, it->second);
        model.curr_plate_index = 0;
    }
    ~OnePlateLayerChanges()
    {
        m_model.plates_custom_gcodes.swap(m_all);
        m_model.curr_plate_index = m_current;
    }
    OnePlateLayerChanges(const OnePlateLayerChanges &)            = delete;
    OnePlateLayerChanges &operator=(const OnePlateLayerChanges &) = delete;

private:
    Slic3r::Model                           &m_model;
    std::map<int, Slic3r::CustomGCode::Info> m_all;
    int                                      m_current;
};

struct PendingImport
{
    std::string                path;
    bool                       is_project = false; // 3MF (objects carry their own placement)
    Slic3r::Model              model;
    Slic3r::PlateDataPtrs      plates;
    Slic3r::DynamicPrintConfig config;           // settings stored in a project file (may be empty)
    std::vector<std::string>   filament_colors;  // from the project file, if any
    std::vector<std::string>   filament_presets; // preset names of the project file, if any
    std::vector<std::string>   filament_types;
    std::string                unit_hint;        // "m" / "in" if the geometry looks like it is not in millimetres

    ~PendingImport() { Slic3r::release_PlateData_list(plates); }
};

// An open painting session (engine_paint.cpp).
struct PaintSession;
struct PaintSessionDeleter
{
    void operator()(PaintSession *session) const;
};
// {"color": bool, "support": bool, "seam": bool}: the kinds of paint that a part carries
json paint_kinds(const Slic3r::ModelVolume &volume);
// null, or {"object": index, "kind": "color" | "support" | "seam"} of the open session
json paint_session_json(const PaintSession *session, const Slic3r::Model &model);
// A colour session is open on the object: its display mesh shows the parts without their colours, the session's
// display data shows them.
bool paint_hides_colors(const PaintSession *session, const Slic3r::Model &model, const Slic3r::ModelObject *object);
// "none": the object has no support enforcers (painted or enforcer parts); "supports_off": it has some, but its
// supports are off, so they do nothing (the warning of Print::validate()); "auto": supports are on with an automatic
// type, the enforcers add to the automatic supports; "manual": supports are on with a manual type, only enforcers get
// support. The paint of an open support session on the object counts as the session has it.
json support_enforcers_json(const Slic3r::ModelObject &object, const Slic3r::DynamicPrintConfig &process, const PaintSession *session,
                            const Slic3r::Model &model);

struct Engine::Impl
{
    bool        initialized = false;
    std::string resources_dir;
    std::string data_dir;
    std::string tmp_dir;

    std::unique_ptr<tbb::global_control> tbb_threads;
    std::unique_ptr<tbb::global_control> tbb_stack;

    Slic3r::AppConfig                     app_config;
    std::unique_ptr<Slic3r::PresetBundle> bundle;
    // Names of the printer models in the order in which the profiles list them.
    std::vector<std::string> model_order;
    // Further ids under which printers of a model show up (model name -> ids), and the first characters of their
    // serial numbers; read from printer_ids.json of the resources.
    std::map<std::string, std::vector<std::string>> model_ids, serial_prefixes;

    // What the user chose for the hotends of a printer with a nozzle rack, per printer model, for as long as the
    // engine runs. The engine keeps the hotends of such a printer for every nozzle size alike; here a printer has
    // one nozzle size at a time, and the hotends are made up from these choices for the selected size.
    struct RackChoice
    {
        // extruder with a rack (0-based) -> the kind the user made all of its hotends; else the printer's own mix
        std::map<int, Slic3r::NozzleVolumeType> rack_kind;
        // extruder with a rack (0-based) -> hotends at hand; else all slots
        std::map<int, int> rack_count;
        // (nozzle size, extruder without a rack) -> kind of its hotend; else the printer's default for that size
        std::map<std::pair<std::string, int>, Slic3r::NozzleVolumeType> single_kind;
    };
    std::map<std::string, RackChoice> rack_choices;

    // Per filament overrides of filament settings: key -> serialised single value.
    std::vector<std::map<std::string, std::string>> filament_overrides;

    Slic3r::Model                  model;
    std::unique_ptr<PendingImport> pending;

    // The plates of the project, at least one. Every copy of every object lies on exactly one of them: the plate of a
    // copy is kept here by the id of its ModelInstance (a copy without an entry lies on plate 0). The coordinates of
    // a copy are those on its own plate, so copies on different plates may overlap.
    std::vector<PlateInfo> plates = std::vector<PlateInfo>(1);
    int                    current_plate = 0;
    std::map<size_t, int>  instance_plates;

    // slicing
    std::mutex                           print_mutex; // guards `print` against cancel() from other threads
    std::unique_ptr<Slic3r::Print>       print;
    bool                                 slicing = false; // guarded by print_mutex
    // A call that cancel() can stop is running (slicing, loading G-code, writing a print file); guarded by print_mutex.
    bool                                 cancelable = false;
    std::atomic<bool>                    cancel_requested{false};
    Slic3r::GCodeProcessorResult         gcode_result;
    ToolpathData                         toolpaths;
    // The slice whose tool paths `toolpaths` holds (none after release_toolpaths()).
    std::shared_ptr<const PlateSlice>    toolpaths_of;
    // Numbers the G-code files of the plates in the temporary directory.
    std::uint64_t                        gcode_serial = 0;

    // --- presets ---
    Slic3r::DynamicPrintConfig       &printer_config() { return bundle->printers.get_edited_preset().config; }
    const Slic3r::DynamicPrintConfig &printer_config() const { return bundle->printers.get_edited_preset().config; }
    Slic3r::DynamicPrintConfig       &process_config() { return bundle->prints.get_edited_preset().config; }
    const Slic3r::DynamicPrintConfig &process_config() const { return bundle->prints.get_edited_preset().config; }
    Slic3r::DynamicPrintConfig       &project_config() { return bundle->project_config; }
    const Slic3r::DynamicPrintConfig &project_config() const { return bundle->project_config; }

    void   require_init() const;
    size_t filament_count() const { return bundle->filament_presets.size(); }
    int    extruder_count() const { return bundle->get_printer_extruder_count(); }
    // An extruder of the printer holds several hotends ready and changes between them.
    bool has_nozzle_rack() const;
    // 1-based extruder of each filament
    std::vector<int> filament_map() const;
    // Kind of hotend (value of NozzleVolumeType) that each filament is printed with: that of its nozzle, or on a rack
    // with hotends of several kinds one that suits the filament.
    std::vector<int> filament_volume_types() const;
    // Throws Error("validation") if a filament on the plate goes to a nozzle that cannot print it, as Bambu Studio
    // refuses to slice then.
    void check_filament_nozzles(int plate = CURRENT_PLATE) const;
    // Gives the hotends of a printer with a nozzle rack the nozzle size of the selected printer preset and the
    // number and kinds that the user chose (see RackChoice), and the single nozzles of such a printer the kind that
    // the user chose for that size.
    void fit_nozzle_rack();
    // Kinds of hotend that an extruder can get at the selected nozzle size: those that the printer profile has
    // parameters for and that are made in that size.
    std::vector<Slic3r::NozzleVolumeType> offered_nozzle_kinds(int extruder /* 1-based */) const;
    // Kinds of hotend that the printer profile puts into the slots of an extruder at the selected nozzle size.
    std::vector<Slic3r::NozzleVolumeType> default_slot_kinds(int extruder /* 0-based */) const;
    // The hotends by kind that the rack of an extruder holds after the user's choices, at the selected nozzle size.
    std::map<Slic3r::NozzleVolumeType, int> chosen_rack(int extruder /* 0-based */) const;
    // Makes the state of the bundle consistent after printer / filament changes.
    void after_printer_change();
    // The printer has an area that the clumping detection watches (wrapping_exclude_area): the printers that Bambu
    // Studio offers the detection on.
    bool has_clumping_area() const;
    // Switches the clumping detection off on a printer without it, as Bambu Studio does; true if it was on.
    bool fit_clumping_check();
    // Selects another printer preset and takes the project (process, filaments, settings, objects) along.
    void change_printer(const std::string &preset_name);
    // The models of the profiles with what an app needs to offer them (see Engine::printer_models_json()).
    json printer_models() const;
    void sync_filament_selection();
    void ensure_filament_count(size_t count);
    void recalc_flush_volumes();
    std::string default_filament_name() const;
    std::string default_filament_color(size_t index) const;
    // Full print configuration as it is handed to the slicer.
    Slic3r::DynamicPrintConfig build_print_config() const;
    // Configuration with one value per filament / extruder, for arrangement and estimates.
    Slic3r::DynamicPrintConfig build_flat_config() const;
    void apply_filament_overrides(Slic3r::DynamicPrintConfig &config) const;
    void select_process(const std::string &preset_name);
    void set_filaments(const json &filaments);
    void set_setting(const std::string &scope, const std::string &key, const std::string &value);
    // Keeps a changed filament setting; a value equal to that of the preset is no change.
    void set_filament_override(size_t filament, const std::string &key, const std::string &value);
    // The filament preset of the selected printer that corresponds to a preset / material of a project file or of
    // another printer. With a vendor, a material of the same kind from that vendor is preferred to others.
    std::string match_filament_preset(const std::string &project_preset, const std::string &type, const std::string &vendor = std::string()) const;
    // Takes over the process preset and the model related settings of a project file.
    void apply_project_settings(const Slic3r::DynamicPrintConfig &config);

    // --- scene ---
    // Functions that take a plate act on the current one by default (CURRENT_PLATE).
    BedInfo                     bed() const;
    void                        update_volume_state();
    // Every copy on the plate is inside the printable volume, where the nozzles of its filaments reach it, and its
    // outline is clear of the places that the printer and the prime tower need. With `footprint_only` an object that
    // is only too tall counts as fitting: no other place on the plate helps it.
    bool                        layout_fits(bool footprint_only = false, int plate = CURRENT_PLATE) const;
    // The outlines with which a copy covers the plate as Bambu Studio checks them against the places that have to
    // stay free before it slices: one per part when printing layer by layer, that of the whole object when printing
    // object by object.
    Slic3r::Polygons            outlines(const Slic3r::ModelInstance *instance) const;
    // Puts the objects back onto their plates after the printer has changed. The layout of a plate that still fits
    // stays as it is.
    void                        refit_objects();
    // A new nozzle size: settings of the objects and their parts that depend on it are dropped, height ranges only
    // keep their layer height (see fit_layer_ranges()).
    void                        drop_nozzle_bound_object_settings(const std::vector<Slic3r::ModelObject *> &objects);
    // Gives every height range of the object (in `ranges`, a copy of its ranges) a layer height that the nozzles
    // printing it can print, as Bambu Studio limits the layer height of a range that is edited; a range without a
    // layer height gets the one that Bambu Studio gives a new range (that of the object). The object keeps its own
    // ranges: the slice prints with these. Returns whether anything changed; `changes` receives the ranges whose
    // layer height had to change.
    bool fit_layer_ranges(const Slic3r::ModelObject &object, Slic3r::t_layer_config_ranges &ranges, std::vector<RangeChange> *changes = nullptr) const;
    // The height ranges of all objects that the slice prints with another layer height than their own.
    std::vector<RangeChange>    range_changes() const;
    Slic3r::ModelObject        *object_at(int index) const;
    // Indices of the copies of the object that lie on the plate.
    std::vector<size_t>         copies_on(const Slic3r::ModelObject &object, int plate = CURRENT_PLATE) const;
    // The same for the object tools that act on the copies of the current plate: an error if there are none.
    std::vector<size_t>         copies_on_current_plate(const Slic3r::ModelObject &object) const;
    // Puts the copies of the object on the plate back onto the bed together, as ModelObject::ensure_on_bed() does with
    // all copies: the lowest of them touches it.
    void                        drop_copies_to_bed(Slic3r::ModelObject &object, int plate = CURRENT_PLATE);
    // Objects must not refer to filaments that do not exist (anymore).
    void                        clamp_object_filaments();
    int                         main_extruder() const; // 1-based
    // 1-based, by the printable objects with a copy on the plate (or on any plate with ALL_PLATES) and by the changes
    // of the filament that are planned at its layers
    std::set<int>               used_filaments(int plate = CURRENT_PLATE) const;
    // Adds the filaments that the changes of the filament at the layers of the plate bring into its print, as the
    // slicer counts them (Print::extruders()). `used` are those of its copies: without any there is no print.
    void                        add_layer_change_filaments(int plate, std::set<int> &used) const;
    // 1-based, by the printable objects of the copies
    std::set<int>               used_filaments_of(const std::vector<const Slic3r::ModelInstance *> &copies) const;
    std::optional<WipeTowerBox> wipe_tower_box(int plate = CURRENT_PLATE) const;
    // The same with the configuration of build_flat_config(), which is built into `flat` when it is needed first.
    std::optional<WipeTowerBox> wipe_tower_box(int plate, std::optional<Slic3r::DynamicPrintConfig> &flat) const;
    // The prime tower that the copies need together (none if they do not need one), in the place that plate `plate`
    // has for it (a plate after the last one: the printer's place).
    std::optional<WipeTowerBox> tower_for(const std::vector<const Slic3r::ModelInstance *> &copies, int plate,
                                          std::optional<Slic3r::DynamicPrintConfig> &flat) const;
    // Puts the prime tower of every plate in its place (wipe_tower_x / wipe_tower_y hold one value per plate).
    void                        place_wipe_tower();
    // Arranges the given instances of a plate (or all of them if empty); everything else stays where it is. Returns
    // false if something did not fit: those instances are put beside the plate and reported in `unplaced`.
    bool arrange_instances(const std::set<const Slic3r::ModelInstance *> &selected, std::vector<Slic3r::ModelInstance *> *unplaced = nullptr,
                           int plate = CURRENT_PLATE);
    // Finds places for instances that were just added to a plate: beside the objects on it or, if there is no room,
    // with a new layout of the whole plate. Returns the instances that fit nowhere (put beside the plate). If the
    // instances are copies of `copies_of`, any of its copies on that plate may be among them.
    std::vector<Slic3r::ModelInstance *> place_new_instances(const std::set<const Slic3r::ModelInstance *> &added,
                                                             const Slic3r::ModelObject *copies_of = nullptr, int plate = CURRENT_PLATE);
    json scene() const;

    // --- plates ---
    int  plate_count() const { return int(plates.size()); }
    int  plate_or_current(int plate) const { return plate == CURRENT_PLATE ? current_plate : plate; }
    void require_plate(int plate) const;
    int  plate_of(const Slic3r::ModelInstance *instance) const;
    void put_on_plate(const Slic3r::ModelInstance *instance, int plate);
    // The copy lies on the plate; ALL_PLATES matches every copy.
    bool lies_on(const Slic3r::ModelInstance *instance, int plate) const;
    std::vector<Slic3r::ModelInstance *> instances_on(int plate) const;
    // Removes a plate whose copies are gone already; the plates after it move up.
    void erase_plate(int plate);
    // What a project planned at the layers of a plate (pauses, changes of the filament) was planned for the objects
    // that came with it: a plate without copies loses it, so that it cannot hit what is put there later.
    void drop_layer_changes_of_empty_plates();
    // Distributes copies over bins of the size of a plate like Bambu Studio's arrangement of all plates: the first
    // bin is filled first, what does not fit there goes on to the next one. Bin k stands for plate first_plate + k:
    // it keeps the places free that the printer needs and, if the copies together need a prime tower, the place of
    // that plate's tower (a plate that does not exist yet: the printer's place). A copy that gets a place is moved
    // there; the result holds its bin, -1 if it fits nowhere or NO_FOOTPRINT if it has no outline to place (as in
    // arrange_instances(), such a copy is left alone). Copies without a bin are not moved.
    static constexpr int NO_FOOTPRINT = -2;
    std::vector<int> pack_into_plates(const std::vector<Slic3r::ModelInstance *> &copies, int max_bins, int first_plate);
    // The "plates" list of the scene.
    json plates_list() const;
    // What the slice of a plate is made from: the copies on it with their objects and the configuration.
    std::uint64_t slice_fingerprint(int plate) const;
    // The same in two steps, for several plates: the part of the configuration, then that of the plate.
    std::uint64_t config_fingerprint() const;
    std::uint64_t slice_fingerprint(int plate, std::uint64_t config_part) const;
    // The slice of the plate if it is still valid (nothing that it depends on has changed, and its G-code is still
    // there), else null. A kept reason why the plate cannot be sliced is valid as well, as long as the plate stays
    // the same (see PlateSlice::error_code).
    std::shared_ptr<PlateSlice> slice_of(int plate) const;
    std::shared_ptr<PlateSlice> slice_of(int plate, std::uint64_t config_part) const;
    // The names that Bambu Studio's printer descriptions give the two nozzles of the printer, short and in
    // lower case: first extruder, second extruder ("left", "right" or "main", "auxiliary").
    std::array<std::string, 2> nozzle_names() const;
    // The copies on the plate in the colours of their filaments, for pictures of the plate.
    std::vector<uint8_t> plate_picture(int plate, int width, int height, int view) const;

    // --- slicing ---
    // The results of the slices do not belong to the project anymore: those of all plates are dropped.
    void invalidate_slice();
    // Slices a plate and keeps the result with it (PlateSlice); with `keep_toolpaths` its tool paths stay in
    // `toolpaths`. With an output path the print file of the plate is written as by slice() and the summary names it.
    // `progress` gets the progress of this plate (0..100). A plate that cannot be sliced keeps the reason (Error) as
    // its result if slicing it again would fail the same way while it stays the same (codes "validation",
    // "outside_plate", "empty_plate"); other errors (a full disk, cancel, memory) are not kept. The Error is thrown in
    // any case. Once the slice is done it belongs to the plate, also if the print file cannot be written then; that
    // write cannot be canceled. Expects a cancelable call around it (CancelableCall).
    json slice_plate(int plate, const std::string &output_path, const ProgressFn &progress, bool keep_toolpaths);
    // The tool paths of the slice of the plate become those of `toolpaths`, read anew from its G-code if they are
    // not in memory. Error "not_sliced" if the plate has no valid slice.
    void load_plate_toolpaths(int plate, const ProgressFn &progress);
    // The plate whose slice the tool paths in memory belong to, -1 if none.
    int  toolpaths_plate() const;
    // Throws Error("canceled") if cancel() was called during the running call, with `message` (that of a slice if none).
    void check_canceled(const char *message = nullptr) const;
    // Marks a call that Engine::cancel() can stop, for as long as it exists. Clears an earlier cancel request.
    class CancelableCall
    {
    public:
        explicit CancelableCall(Impl &d);
        ~CancelableCall();
        CancelableCall(const CancelableCall &)            = delete;
        CancelableCall &operator=(const CancelableCall &) = delete;

    private:
        Impl &m_d;
    };

    // --- print files (.gcode.3mf) ---
    // The configuration that a print file stores (project_settings.config), with the prime towers of all plates.
    Slic3r::DynamicPrintConfig print_file_config() const;
    // The pictures of a plate that a print file holds, as Bambu Studio renders them for it.
    void print_file_pictures(int plate, const std::vector<std::string> &colors, Slic3r::ThumbnailData &iso, Slic3r::ThumbnailData &no_light,
                             Slic3r::ThumbnailData &top, Slic3r::ThumbnailData &pick) const;
    enum class PrintFileLayout
    {
        // One plate as plate 1 of the file, the way slice() has always written it.
        OnePlate,
        // The plates under their own numbers (Metadata/plate_N.gcode), as Bambu Studio exports the sliced plates of a
        // project: every plate of the project is listed, the given ones with their slice; no geometry.
        Plates,
        // The same with the objects of all plates, so that the file can be opened as a project again.
        PlatesWithModel,
    };
    // Writes a print file with the slices of the given plates (by plate; each a slice that succeeded). The callers
    // check that the slices are valid: slice() writes its file before the objects are back as they were before it
    // (see slice_plate()). `progress` gets 0..100. With `cancelable`, cancel() stops it between its steps (the G-code
    // of the plates is compressed in one step).
    void write_print_file(const std::string &output_path, const std::map<int, std::shared_ptr<PlateSlice>> &slices, PrintFileLayout layout,
                          const ProgressFn &progress, bool cancelable);

    // --- painting (engine_paint.cpp) ---
    std::unique_ptr<PaintSession, PaintSessionDeleter> paint;
    int                                                paint_revision      = 0;                  // display revisions, over all sessions
    size_t                                             paint_history_limit = size_t(64) << 20; // undo memory of a session (bytes)
    // Throws Error("paint_session") while a painting session is open: for calls that would take its object away.
    // A session whose object is gone already is closed instead.
    void refuse_while_painting();
    // Throws Error("paint_session") if a colour session is open and the project would get fewer filaments.
    void refuse_fewer_filaments(size_t count);
    // The open session, checked against the model and brought up to date with it; throws Error("paint_session") if
    // there is none or its object changed (then the session is closed).
    PaintSession &live_paint();
    // The project filaments become those of the old slots `source` (0-based), in that order: presets, colours, nozzles,
    // filament settings; what refers to filaments is remapped by the caller.
    void move_filament_slots(const std::vector<int> &source);
};

// A number as Bambu Studio writes it ("0.4"), whatever the locale of the process. False if the text does not start
// with one.
inline bool parse_number(const std::string &text, double &value)
{
    std::istringstream in(text);
    in.imbue(std::locale::classic());
    in >> value;
    return !in.fail();
}

// Tool paths for the layer preview from the moves that Bambu Studio's G-code processor found. `check_cancel` is
// called now and then and may throw.
void build_toolpaths(const std::vector<Slic3r::GCodeProcessorResult::MoveVertex> &moves, ToolpathData &out,
                     const std::function<void()> &check_cancel = nullptr);
// Reads a G-code file with Bambu Studio's G-code processor into tool paths and returns what the file tells about the
// print. Uses nothing of the engine but `cancel_requested` (Error "canceled").
json read_gcode_file(const std::string &path, ToolpathData &out, const std::atomic<bool> &cancel_requested, const ProgressFn &progress);
// The nozzle grouping of a slice as Bambu Studio's request for a nozzle mapping takes it (DevSliceContext): null if the
// G-code result has none.
json nozzle_grouping_json(const Slic3r::GCodeProcessorResult &result);

// helpers shared by the implementation files
std::array<uint8_t, 3> parse_color(const std::string &color);
std::string            normalize_color(const std::string &color);
json                   points_to_json(const Slic3r::Pointfs &pts);
// "Bambu PLA Basic @BBL H2D" -> "Bambu PLA Basic"
std::string            strip_vendor_suffix(const std::string &name);
// The printer profiles name the build plates that a model cannot use by their key or by their English name.
bool                   bed_type_supported(const Slic3r::VendorProfile::PrinterModel *model, const std::string &bed_type_key);
// The names of the two nozzles of a printer model (by its model id), as Engine::Impl::nozzle_names() gives them.
std::array<std::string, 2> nozzle_names_of(const std::string &model_id);
// Where Bambu Studio puts plate `plate` of a project with `plate_count` plates of the size `size` (mm): the plates lie
// side by side in rows, the first one at the origin (PartPlateList::compute_origin()).
Slic3r::Vec2d studio_plate_origin(int plate, int plate_count, const Slic3r::Vec2d &size);

} // namespace slicy
