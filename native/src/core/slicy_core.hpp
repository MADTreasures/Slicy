// Slicy core: a small, GUI-free facade over Bambu Studio's slicing engine (libslic3r).
//
// The Android app (through JNI) and the host test tool (slicy_cli) talk to the engine
// exclusively through this header. Structured data crosses the boundary as JSON strings,
// bulk data (meshes, tool paths) as flat float/byte buffers.
//
// All methods must be called from one thread at a time (the app uses a single engine
// thread). The only exception is Engine::cancel(), which may be called from any thread.
#pragma once

#include <cstdint>
#include <functional>
#include <memory>
#include <stdexcept>
#include <string>
#include <vector>

namespace slicy {

// Thrown for all errors that should be shown to the user.
//
// code() tells the caller what kind of problem it is, so that the app can show its own
// (translated) text for the common cases:
//   "error"         anything else; what() is the text to show
//   "canceled"      slice() was stopped by cancel()
//   "empty_plate"   there is nothing to slice
//   "outside_plate" an object is not completely on the plate
//   "validation"    the engine refuses the job; what() explains why (already translated)
//   "slicing"       the engine failed while slicing
//   "export"        the print file could not be written
//   "file"          a model file could not be read
//   "too_many_plates" the project would get more plates than Bambu Studio allows (36)
//   "last_plate"    the only plate of the project cannot be removed
//   "not_sliced"    a plate has no valid slice (export_plates(), load_plate_toolpaths())
//   "paint_session" refused because a painting session is open, or there is no (valid) session; see paint_begin()
//   "out_of_range"  set_setting() got a number that the setting does not take
class Error : public std::runtime_error
{
public:
    explicit Error(const std::string &what, std::string code = "error") : std::runtime_error(what), m_code(std::move(code)) {}
    const std::string &code() const { return m_code; }

private:
    std::string m_code;
};

struct InitOptions
{
    // Directory with the read-only resources shipped with the app: profiles/BBL.json, profiles/BBL/...
    std::string resources_dir;
    // Writable private directory (temporary G-code, configuration cache).
    std::string data_dir;
    // Language of setting names and engine messages ("de", "en", ...).
    std::string language = "en";
    // 0 fatal, 1 error, 2 warning, 3 info, 4 debug, 5 trace
    int log_level = 2;
    // Number of worker threads, 0 = one per CPU core.
    int threads = 0;
};

// Progress of a long running operation. percent is 0..100 or -1 for "unknown".
using ProgressFn = std::function<void(int percent, const std::string &message)>;

// Standalone STEP conversion. Run in a disposable process: malformed CAD files can
// crash OCCT. No Engine, presets or data directory required. One conversion at a time.
// FDs are borrowed, distinct regular files. Read from byte zero, replace the output.
// Only import the .slicystep result after success. Options (JSON, all optional):
// linear_deflection (mm, 0.003), angle_deflection (radians, 0.5), split_compound (false).
// Returns (JSON) what the user should know about the result: "open_shells", the parts that are surfaces which are
// not closed (sliced as solids, as Bambu Studio does after its warning), and "left_out", flat parts left out.
std::string step_convert(int input_fd, int output_fd, const std::string &options_json, const ProgressFn &progress = nullptr);
std::string step_convert(const std::string &input_path, const std::string &output_path,
                         const std::string &options_json, const ProgressFn &progress = nullptr);
void step_cancel(); // From any thread. Conversion reports "canceled", other failures "file".

// Geometry of one object for display, in object coordinates (before the instance
// transformation): indexed triangles. `parts` gives the index ranges of the individual
// model parts (or painted colour regions) together with the 1-based filament they are
// printed with. Normals are not stored; the viewer derives flat normals in the shader.
struct MeshPart
{
    int first_index = 0;
    int index_count = 0;
    int filament    = 1;
};
struct MeshData
{
    std::vector<float>    positions; // 3 floats per vertex
    std::vector<uint32_t> indices;   // 3 per triangle
    std::vector<MeshPart> parts;
};

// Tool paths of the sliced plate for the layer preview, stored as line strips.
//
// A vertex carries the attributes of the segment that ends at it. `indices` references the
// vertices as GL line strips, separated by the restart index 0xFFFFFFFF.
struct ToolpathData
{
    std::vector<float>    positions;       // 3 floats per vertex (mm, plate coordinates)
    std::vector<uint8_t>  roles;           // 1 byte per vertex, index into the role list of the slice result
    std::vector<uint8_t>  filaments;       // 1 byte per vertex, 0-based filament index
    std::vector<uint32_t> indices;         // line strips with primitive restart
    std::vector<int32_t>  layer_index_end; // per layer: one past its last entry in `indices`
    std::vector<float>    layer_z;         // per layer: print z

    void clear() { *this = ToolpathData(); }
};

// Where a ray meets the painted object (Engine::paint_hover(), Engine::paint_stroke()).
struct PaintHit
{
    bool   hit             = false;
    int    part            = -1;           // model part (index of "parts" in the scene description)
    int    facet           = -1;           // triangle of the part's mesh
    int    state           = 0;            // paint state at the point, of the session's kind
    double point[3]        = {0., 0., 0.}; // plate coordinates (mm)
    double normal[3]       = {0., 0., 0.}; // plate coordinates, unit length, pointing out of the part
    double object_point[3] = {0., 0., 0.}; // object coordinates (those of object_mesh())
    bool   changed         = false;        // paint_stroke(): the painting changed
    int    revision        = 0;            // display revision after the call (see paint_display())
};

// Painted triangles for display, in object coordinates (as object_mesh()): one indexed triangle set per
// (chunk, kind, state). Unpainted surface is not part of it.
struct PaintData
{
    int                   revision = 0;    // the `since` of the next paint_display()
    bool                  full     = true; // replaces everything; else only the chunks listed
    std::vector<int>      chunks;          // 3 per chunk: chunk id, first vertex, vertex count
    std::vector<float>    positions;       // 3 floats per vertex
    std::vector<uint32_t> indices;         // 3 per triangle, into positions
    std::vector<int>      ranges;          // 5 per range: chunk id, kind, state, first index, index count
};

// Options of the fill and range tools of Engine::paint_stroke(), with the defaults of Bambu Studio's paint tools.
struct PaintOptions
{
    // Smart fill and bucket fill cross an edge only between facets whose normals differ by at most this angle
    // (degrees, 0 .. 90). Bucket fill below 0: no edge detection, the fill takes all touching paint of its state.
    double fill_angle = 30.;
    // "On overhangs only": paint only facets that face down and are tilted less than this angle from horizontal
    // (degrees, 0 .. 90, as the support threshold angle); 0 paints everywhere. Every stroke tool honours it.
    double overhang_angle = 0.;
    // Height range: height of the band in mm (0.1 .. 8).
    double height = 0.2;
};

class Engine
{
public:
    Engine();
    ~Engine();
    Engine(const Engine &)            = delete;
    Engine &operator=(const Engine &) = delete;

    // Loads the system presets. Must be called once before anything else.
    void initialize(const InitOptions &options);
    bool initialized() const;
    // Changes the language of setting names and engine messages.
    void set_language(const std::string &language);
    // Text of the engine's own user interface catalogue in the current language (e.g. the title of a
    // group of settings). Returns the text itself if there is no translation.
    std::string localize(const std::string &text) const;

    // --- presets -------------------------------------------------------------------------
    // Printers, compatible process and filament presets, bed types, nozzles and the current selection.
    // "printers" holds the presets of the selected printer model, one per nozzle size; "printer_models" lists every
    // printer model of the profiles with its presets (see printer_models_json()). Per extruder: "nozzle_type" (the
    // kind of its hotends, "Hybrid" for a rack with several kinds), "nozzle_types" (the kinds that
    // set_nozzle_volume_type() accepts), "nozzle_slots", "nozzle_count" and "nozzle_kinds" ({"Standard": 8, "TPU285": 1}).
    std::string catalog_json() const;
    // JSON array with one entry per printer model of the profiles, in the order of the profiles:
    // {"name": "Bambu Lab A1 mini", "model_id": "N1" (the id of the profiles), "series": "A1",
    //  "model_ids": ["N1", ...] (every id that Bambu Studio's printer descriptions give for the model: the type that
    //  the X1 models report, later revisions such as "O1D-V2", earlier ids such as "O1C" of the H2C),
    //  "serial_prefixes": ["030"] (the first three characters of the serial numbers),
    //  "nozzle_diameters": ["0.2", "0.4", ...], "default_nozzle": "0.4" (the size that the printers are delivered with),
    //  "presets": [{"nozzle": "0.4", "name": "Bambu Lab A1 mini 0.4 nozzle"}, ...],
    //  "nozzle_count": 1 | 2 (nozzles that filaments are assigned to),
    //  "nozzle_slots": [1] | [1, 6] | [9] (hotends that each of them can hold ready: more than one is a nozzle rack),
    //  "main_extruder": 1 | 2, "bed": {"width": 180, "depth": 180, "height": 180, "min": [0, 0]},
    //  "structure": "corexy" | "i3", "bed_types": [keys], "default_bed_type": key,
    //  "nozzle_names": ["left", "right"] | ["main", "auxiliary"] | [] (what Bambu Studio calls the two nozzles of a
    //  model with two, first nozzle first; the engine's messages name them so)}
    std::string printer_models_json() const;
    // Selects another printer preset. The project is taken along: the process preset of the same name (or else of the
    // same layer height), for every filament the preset of the same material, the changed settings that still apply,
    // the colours and the objects. Filaments of the main nozzle stay on the main nozzle. With another nozzle size the
    // settings that depend on it (layer heights, line widths) are dropped from the process and from objects and
    // parts; height ranges of objects keep their own layer height, as in Bambu Studio (see the scene's
    // "range_changes" for what the slice makes of it). Objects that are not on their plate anymore, or not where
    // their nozzles reach, are put back onto it, plate by plate (the layout of the plate is centred, with a prime
    // tower that the author of a project placed, or, if that is not enough, arranged anew); what fits nowhere lies
    // beside the plate, an object that is only too tall stays where it is. The result of the last slice is dropped.
    void select_printer(const std::string &preset_name);
    void select_process(const std::string &preset_name);
    void set_bed_type(const std::string &bed_type_key);
    // Flow type of the hotend mounted on an extruder (1 = left, 2 = right), one of the catalog's "nozzle_types":
    // "Standard", "High Flow", ... These are the kinds that the printer profile has and that are made in the selected
    // nozzle size (a 0.2 mm nozzle comes as "Standard" only); any other is refused. On an extruder with a nozzle rack
    // all hotends of the rack are of this type;
    // "Hybrid" gives such a rack the mix of kinds that the printer comes with again. A single nozzle keeps its type
    // per nozzle size while the engine runs.
    void set_nozzle_volume_type(int extruder, const std::string &volume_type_key);
    // Number of hotends that an extruder with a nozzle rack has at hand (1 .. its number of slots). The slicer
    // spreads the filaments of that extruder over them. Without a call the rack counts as full. The rack keeps its
    // mix of kinds: fewer hotends are taken from the kind that there are most of, more come back as the full rack
    // has them; the current number changes nothing. The engine remembers number and kinds per printer model while
    // it runs; with another nozzle size of that model the hotends are of that size. A kind that is not made in that
    // size becomes standard: one chosen with set_nozzle_volume_type() stays so, the printer's own mix comes back at
    // a size where it is made.
    // Where the rack belongs to the only extruder (H3C, P3C) the number does not change the result: the slicer does
    // not limit the hotends of such a rack.
    void set_nozzle_count(int extruder, int count);
    // JSON array of {"preset": name, "color": "#RRGGBB", "extruder": 1|2}. The array defines the
    // project filaments (filament 1 is the first entry). "extruder" selects the nozzle that prints
    // the filament on dual nozzle printers (1 = left, 2 = right).
    void set_filaments(const std::string &filaments_json);

    // --- settings ------------------------------------------------------------------------
    // Describes the given option keys (definition, current value, preset default).
    // scope: "process", "printer" or "filament:<index>" (0-based filament index). Of an option with a value per kind
    // of nozzle (standard, high flow ...) it shows the value of the nozzle that prints the first filament (for a
    // filament: its own nozzle).
    std::string describe_settings(const std::string &scope, const std::vector<std::string> &keys) const;
    // Sets an option. The value uses the engine's text serialisation of a single value
    // (the same strings that appear in Bambu Studio's JSON presets, e.g. "0.2", "1", "15%", "grid").
    // It applies to every kind of nozzle of the profile. Setting the "default" that describe_settings() shows resets
    // the option: every kind of nozzle gets back the value that the profile has for it.
    // A number that Bambu Studio does not take either is refused (error "out_of_range", nothing changed): one outside
    // "min" .. "max" of describe_settings(), a layer height or first layer height of zero. As in Bambu Studio, the
    // flow ratio of a filament and a whole number with a list of choices are not held to these limits. The value of
    // the profile itself is always taken.
    // As in Bambu Studio, the clumping detection (process option "enable_wrapping_detection") stays off on a printer
    // without it (whose profile has no "wrapping_exclude_area"); selecting such a printer switches it off.
    void set_setting(const std::string &scope, const std::string &key, const std::string &value);
    // Discards all changes of the scope and returns to the selected system preset.
    void reset_settings(const std::string &scope);

    // --- scene ---------------------------------------------------------------------------
    // Reads STL / 3MF / OBJ or a converted .slicystep file and keeps it as the pending import.
    // Direct .step / .stp is for trusted host test fixtures only. Returns a description:
    // {"project": bool, "objects": 5, "plates": [{"index": 1, "name": "", "objects": 3, "settings": [...],
    //  "layer_changes": 2, "layer_skipped": 0}], "keeps_plates": bool,
    //  "filaments": [{"color": "#RRGGBB", "type": "PLA", "preset": "..."}],
    //  "settings": [{"key": "...", "label": "...", "value": "..."}], "unit_hint": "" | "m" | "in"}
    // The plates of a project count from 1. Their "settings" are the settings that the plate of the file has for
    // itself (bed type, print sequence, ...), in the form of "settings": the engine has them for the whole project
    // only and does not take them over. "layer_changes" counts the pauses and changes of the filament that the file
    // plans at layers of the plate (Bambu Studio's layer slider); import_pending() says when they go along.
    // "layer_skipped" counts what it never takes over of that kind: G-code that the file inserts at a layer (like
    // every G-code text of a project file) and changes without a usable filament. "keeps_plates" says whether
    // "keep_plates" can keep the plates of the file (it knows their size).
    std::string open_file(const std::string &path, const ProgressFn &progress = nullptr);
    // Adds the pending import to the current plate and returns the scene. Options (JSON object, all optional):
    //   "plate":         0 = all objects, n > 0 = only the objects of that plate of a multi plate project
    //   "keep_plates":   with "plate" 0: the plates of a project become plates of the scene, with their names and
    //                    the objects where the author put them (default false: everything onto the current plate)
    //   "scale":         uniform scale factor for plain geometry files (unit conversion)
    //   "use_filaments": take over the filament list (colours, materials) of a project file (default true)
    //   "use_settings":  take over the model related process settings of a project file (default true)
    // Filaments and settings are only taken over when the scene is empty. The objects of a project keep their layout
    // where it suits the selected printer (on the plate, where their nozzles reach, clear of the places the printer
    // needs for itself), otherwise they are arranged anew. Objects of a project for another nozzle size lose their own
    // layer heights and line widths; their height ranges keep theirs (see select_printer()).
    // With "keep_plates" the plates of the file replace the plates of an empty scene; otherwise they are added after
    // the last plate (error, and nothing imported, if that would make more than 36 plates). The first of them becomes
    // the current plate. On a plate of the same size as in the file every plate keeps the place of its prime tower
    // (wipe_tower_x / wipe_tower_y of the file); otherwise, and without "keep_plates", the tower stands where the
    // printer puts it. A file without plates of its own (plain geometry, a 3MF of another program) goes onto the
    // current plate as without the option.
    // The pauses and filament changes at layers of a plate of the file ("layer_changes" of open_file()) go along
    // where it is clear what they belong to: with "keep_plates" each plate keeps its own; otherwise those of the
    // only plate that is imported (the only one of the file, or the one named by "plate") go to the current plate if
    // that is empty. They are left out when several plates go onto one plate or the plate holds objects already.
    // The filaments that the changes name are filaments of the import like those of its objects. A plate keeps them
    // while it has copies; slice() applies them as the slicer does (a change of the filament only where the copies
    // of the plate print with one filament of several), and the print file lists them.
    std::string import_pending(const std::string &options_json = "{}");
    void        discard_pending();
    // open_file() + import_pending()
    std::string add_model_file(const std::string &path, const ProgressFn &progress = nullptr);
    // Removes all objects of all plates and leaves one empty plate.
    void        clear_scene();
    // Objects with their transformations and sizes, plus bed information. Objects of all plates are listed; every
    // copy names its plate ("plate"), every object the plates it has copies on ("plates"), and the coordinates of a
    // copy are those on its plate. The "size" of an object is that of its first copy on the current plate (that of its
    // first copy if it has none there). "all_inside", "filaments_used" and "wipe_tower" are those of the current plate,
    // "plates" and "current_plate" are those of plates_json(). "range_changes" lists the height ranges of all objects
    // whose own layer height ("from") the nozzles that print them cannot print, with the one that the slice prints
    // instead ("to", the nearest that they can print; the object keeps its own, for another nozzle):
    // [{"object": index, "name", "min_z", "max_z", "from", "to"}]. (A range without a layer height of its own, which
    // Bambu Studio does not write, is printed with that of its object and not listed.)
    std::string scene_json() const;
    MeshData    object_mesh(int object_index) const;
    // Removes the copies of the object on the current plate; the object itself is removed with its last copy (the
    // indices of the objects after it shift down then). Error if it has no copy on the current plate.
    void        remove_object(int object_index);
    // Sets the number of copies of the object on the current plate (the object may have copies on other plates as
    // well). New copies are put beside the objects that are on the plate; copies that find no place are dropped.
    // Returns the resulting number of copies on the current plate.
    int set_instance_count(int object_index, int count);
    // offset in mm, rotation in radians (XYZ euler angles), scale factors.
    void set_instance_transform(int object_index, int instance_index, const double offset[3], const double rotation[3],
                                const double scale[3]);
    // Assigns a filament (1-based) to the whole object (part_index < 0) or to a single part. This belongs to the
    // object, so its copies on all plates print with it.
    void set_object_filament(int object_index, int part_index, int filament);
    // Rotates the copies of the object on the current plate around a plate axis (0 = X, 1 = Y, 2 = Z) and puts them
    // back onto the bed. Its copies on other plates stay as they are. Error if it has no copy on the current plate.
    void rotate_object(int object_index, int axis, double angle_rad);
    // Puts the copies of the object on the current plate back onto the bed after they have been rotated or scaled.
    // Error if it has no copy on the current plate.
    void drop_to_bed(int object_index);
    // Lays the object onto the face that is best suited for printing. This turns the object itself (as Bambu Studio
    // turns every copy of the object), so its copies on all plates; they keep their places.
    void auto_orient(int object_index);
    // Distributes the objects of the current plate over it. Returns false if they do not all fit.
    bool arrange();

    // --- plates --------------------------------------------------------------------------
    // Plates count from 0 here (the plates of a project file in open_file() / import_pending() count from 1).
    // Every copy of an object lies on one plate; the functions above act on the current plate, except where they say
    // otherwise (what belongs to an object itself: its filament and its orientation).
    // {"current_plate": 0, "max_plates": 36, "toolpaths_plate": -1, "plates": [{"index": 0, "name": "", "objects": 2,
    //  "instances": 3, "filaments": [1, 2], "all_inside": true, "wipe_tower": {...} | null, "sliced": false,
    //  "summary": null, "slice_error": null}]}
    // "objects" counts the objects with a copy on the plate, "instances" the copies.
    // Every plate keeps the result of its last slice (slice(), slice_all()) for as long as nothing that the slice
    // depends on changes: the copies on the plate (which ones, where, their objects with parts, settings, painting),
    // the place of the plate's prime tower and the configuration (printer, process, filaments, settings). A change of
    // one plate leaves the results of the other plates valid; a change of the configuration or another printer
    // drops them all. Removing a plate takes its result along (and its tool paths, if toolpaths() holds them); the
    // plates after it keep the results of their slices (a kept reason why one cannot be sliced goes: it may name the
    // plate by its old number). A slice whose G-code file has gone is not valid anymore.
    // "sliced": the plate has a valid result of a slice that succeeded; "summary" is that summary as slice() returns
    // it, without "output" and "size" (null otherwise). "slice_error": {"code", "message"} if the last slice of the
    // plate failed for a reason that stays while the plate does not change ("validation", "outside_plate",
    // "empty_plate"), else null: other failures (e.g. "slicing" when the G-code cannot be written, "canceled",
    // "memory") are reported by the call only, and the plate is sliced again.
    // "toolpaths_plate": the plate whose tool paths toolpaths() holds, -1 if none.
    std::string plates_json() const;
    // Adds an empty plate after the last one and makes it the current plate. Returns its index.
    int add_plate();
    // Removes a plate together with the copies on it; an object without copies left is removed. The plates after it
    // move up. The last plate cannot be removed. The current plate stays the same plate; if that is the removed one,
    // the plate before it (or the new first plate) becomes the current one.
    void remove_plate(int plate);
    void rename_plate(int plate, const std::string &name);
    void select_plate(int plate);
    // Moves a copy (instance_index >= 0) or all copies of an object (instance_index < 0) onto another plate
    // (plate < 0: onto a new plate after the last one). There they get a free place like copies that are added;
    // what fits nowhere lies beside that plate. The current plate stays the same. Returns the plate.
    int move_to_plate(int object_index, int instance_index, int plate);
    // Distributes the objects of all plates over the plates like Bambu Studio's "arrange all plates": the first plate
    // is filled first, what does not fit goes on to the next plates, with new plates as needed (up to 36). Every plate
    // keeps room for the prime tower that all objects together need, in the place that the plate has for it. Plates that
    // are empty afterwards are removed, except the first one (the current plate then follows the rule of
    // remove_plate(); otherwise it keeps its index). What fits on no plate lies beside its plate.
    // Returns false if something fits on no plate.
    bool arrange_all();
    // Moves the copies that lie completely beside the current plate (those that found no place there, e.g. on an
    // import) onto new plates after the last one, arranged as by arrange_all() (with room for the prime tower that
    // these copies need together, if they need one). The current plate stays the same. Returns the number of new
    // plates.
    int move_outside_to_new_plates();
    // A picture of the plate with the copies on it in the colours of their filaments: RGBA, 8 bit per channel, top
    // row first. view 0: from the front at an angle, zoomed to the objects; 1: from above, the whole plate.
    std::vector<uint8_t> plate_thumbnail(int plate, int width, int height, int view) const;

    // --- slicing -------------------------------------------------------------------------
    // Slices the current plate and writes a printer-ready .gcode.3mf to output_path: the plate is plate 1 of that
    // file (Metadata/plate_1.gcode), whichever plate of the project it is. An empty output_path writes no file.
    // Returns a JSON summary (time, filament usage, warnings, errors ...; "pauses": pauses at a layer that the
    // G-code holds, "filament_changes": changes of the filament). "printable" is false
    // if the result must not be sent to the printer ("errors" says why). "warning_details" holds the
    // warnings again as {"text", "key", "code"} with the slicer's key and the error code of the print
    // file where there is one. "nozzle_grouping" (null where the slicer makes none) is what Bambu Studio asks a
    // printer to map the filaments of a printer with several hotends with (DevSliceContext::CreateFromNormal()):
    // {"used_logic_nozzles": [{"diameter": "0.4", "volume_type": 0 (NozzleVolumeType: 0 Standard, 1 High Flow,
    //  2 Hybrid, 3 TPU High Flow, ...), "extruder_id": 0 (0 left / first, 1 right), "group_id": 0}],
    //  "nozzles_by_filament": {"0": [nozzle, ...]} (by 0-based filament), "filament_change_sequence": [0, 1, 0]
    //  (0-based filaments in the order the G-code loads them), "support_dynamic_nozzle_map": bool}.
    // The result stays with the plate (see plates_json()), the tool paths in toolpaths().
    // Throws slicy::Error on failure; its code() is "canceled" if cancel()
    // was called, "validation" for what Bambu Studio refuses as well (e.g. a filament that no hotend
    // of its nozzle can print). Once the slice is done, writing the file cannot be canceled (as in version 1.0.0); if
    // the file cannot be written (code "export"), the slice stays with the plate all the same ("sliced", no
    // "slice_error"), and export_plates() can write it.
    std::string slice(const std::string &output_path, const ProgressFn &progress);
    // Slices every plate with copies on it whose result is not valid anymore, one after the other. As in Bambu
    // Studio, a plate whose slice is still valid is not sliced again. A kept reason why a plate cannot be sliced
    // ("slice_error" of plates_json()) is reported again without slicing it (Bambu Studio checks such a plate again,
    // with the same result). A plate that cannot be sliced does not stop the others. `progress` gets the progress of all plates together (0..100) and a text
    // "Slicing Plate 2 (1/3): <stage>". The tool paths that stay in memory are those of the current plate if it was
    // sliced in this call. Returns {"plates": [{"plate": 0-based, "summary": {...} | null, "error": {"code",
    // "message"} | null}], "printable": [0-based plates that can be printed]} for the plates with copies.
    // Errors: "empty_plate" if no plate has copies; "canceled" (the plates done so far keep their results);
    // "memory".
    std::string slice_all(const ProgressFn &progress);
    // Writes one .gcode.3mf with the slices of several plates, each under its own number (Metadata/plate_N.gcode with
    // plate N = index + 1), the way Bambu Studio exports the sliced plates of a project: every plate of the project
    // is listed, slice information, G-code, MD5 and pictures are there for the written plates. A printer prints
    // plate N of such a file when it is asked for Metadata/plate_N.gcode. For the only plate of a project the file
    // is the one that slice() writes. Options (JSON object, all optional):
    //   "plates":     0-based plates to write; each must have a valid printable slice: "not_sliced" if it has no
    //                 valid result, the code of the failed slice ("validation", ...) if its last slice failed,
    //                 "validation" if the result must not be printed. Default: every plate with a valid printable
    //                 slice.
    //   "with_model": also write the objects of all plates, so that the file can be opened as a project again
    //                 (import_pending() with "keep_plates" restores plates and places). Default false.
    // Returns {"output": path, "size": bytes, "plates": [0-based], "with_model": bool}. `progress` gets 0..80 while
    // the pictures are made, 85 when the G-code of the plates is compressed (one step, one task per plate, without
    // progress) and 95 after it. cancel() takes effect between the steps (error "canceled"): a cancel during the
    // compression takes effect when it is done (it takes about 4 s for a plate with 107 MB of G-code on a PC, about
    // 0.04 s per MB).
    std::string export_plates(const std::string &output_path, const std::string &options_json, const ProgressFn &progress);
    // Makes toolpaths() hold the tool paths of the slice of a plate. Those of only one plate are kept in memory: the
    // G-code of the plate is read again (as load_gcode() reads a file) unless they are there already; the tool paths
    // of another plate are dropped first. Error "not_sliced" if the plate has no valid result of a successful slice.
    void load_plate_toolpaths(int plate, const ProgressFn &progress);
    // Reads a plain G-code file with Bambu Studio's G-code processor into `out`, in the same form as the tool paths
    // of a slice. Nothing of the project is used or changed (objects, plates, results of slices, pending import,
    // toolpaths()). Returns {"layers", "height" (mm), "time_s", "prepare_time_s" (estimate of the processor),
    // "filaments": [{"index": 0-based, "used_m", "used_g", "type", "color"}], "length_m", "weight_g",
    // "producer", "printer_model", "printer", "nozzle_diameter": [mm] (from the header of the file, empty if it
    // does not say), "complete": false if a file of Bambu Studio has been cut off (null for other files),
    // "bbox": {"min": [x, y, z], "max": [...]} of the extrusions (mm), "roles": [{"id", "name", "time_s"}]}.
    // Errors: "file" (not a G-code file, no extrusions, cannot be read), "canceled", "memory".
    // The processor reads a file of another program twice: first in a quick pass to find out which program wrote it
    // (to its end if none it knows), which reports no progress and cannot be canceled (about 0.09 s for 107 MB on a
    // PC), then for the moves (progress up to 85, cancel every 10,000 lines). Memory: about 15 bytes per byte of
    // G-code at the peak on a PC.
    std::string load_gcode(const std::string &path, ToolpathData &out, const ProgressFn &progress);
    // What Bambu Studio's reader of print files (load_gcode_3mf_from_stream()) finds in a .gcode.3mf:
    // {"printer_model", "printer_settings", "plates": [{"plate": 1-based, "gcode": "Metadata/plate_1.gcode" | "",
    //  "has_gcode": the entry is in the file, "md5_matches": bool | null (no checksum entry), "prediction_s",
    //  "weight_g", "printer_model_id", "filaments": [{"index": 0-based, "type", "color", "used_g", "used_m",
    //  "group_id": [...], "nozzle_diameter"}], "nozzles": [{"diameter", "volume_type", "extruder_id", "group_id"}],
    //  "filament_change_sequence": [0-based], "thumbnail"}]}. Error "file" if it is not a print file.
    std::string read_print_file(const std::string &path) const;
    // May be called from any thread while slice(), slice_all(), export_plates(), load_plate_toolpaths() or
    // load_gcode() is running.
    void cancel();
    // Tool paths of one plate (plates_json() "toolpaths_plate"): of the last slice() or of the plate that
    // load_plate_toolpaths() was given.
    const ToolpathData &toolpaths() const;
    // Drops the tool path data to free memory.
    void release_toolpaths();

    // Version of the underlying Bambu Studio engine.
    static const char *engine_version();

    // --- painting ------------------------------------------------------------------------
    // Paints the model parts of an object the way Bambu Studio's paint tools do. Kinds: 0 colour, 1 support,
    // 2 seam. States: 0 = no paint (erase); colour: the filament, 1 .. number of filaments; support and seam:
    // 1 = enforcer, 2 = blocker. Tools: 0 circle (as seen from the camera), 1 sphere, 2 triangle (one triangle
    // of the mesh). Rays: origin xyz, direction xyz in plate coordinates (mm), from the camera into the scene.
    // Display data and hits show colour states above the number of filaments as the last filament, as
    // object_mesh() does.
    //
    // A session paints one kind on one object. Only one session can be open. No other call ends it;
    // clear_scene(), remove_object() and slice() are refused while it is open, set_filaments() in a colour session
    // if it would remove filaments (all with code "paint_session"). Everything else stays possible. If the object or
    // a part of it is gone or has another mesh, the session is closed: the next painting call (paint_state_json()
    // included) fails with "paint_session", scene() names no session anymore.
    //
    // Starts a session and returns its state (see paint_state_json()). The paint already on the object is loaded.
    std::string paint_begin(int object_index, int kind);
    // Ends the session. apply: writes the paint into the object (the slice result is dropped if anything changed);
    // else the object stays as it was. Returns true if the object changed. Without a session: false.
    bool paint_end(bool apply);
    // The point of the copy that the ray meets first (front faces of model parts only); changes nothing.
    PaintHit paint_hover(int instance_index, const double ray[6]);
    // Paints along a stroke: rays holds one or more samples (6 values each). The samples of one stroke are
    // connected with those of the previous calls until paint_stroke_end(), as the desktop connects mouse moves.
    // start: the first call of a gesture (finger down); it ends a stroke that is still open, so that a lost
    // paint_stroke_end() cannot connect two gestures. radius in mm, 0.05 .. 8 (ignored by the triangle tool).
    // Returns the hit of the last sample.
    PaintHit paint_stroke(int instance_index, const std::vector<double> &rays, int tool, double radius, int state, bool start);
    // Ends the stroke (finger up): what it changed becomes one undo step. Returns true if it changed anything.
    bool paint_stroke_end();
    // Undo / redo of whole strokes and clears within the session (at most 100 steps and 64 MB; older steps are
    // dropped, the newest step is always kept). Return false if there is nothing to do.
    bool paint_undo();
    bool paint_redo();
    // Removes all paint of the session's kind from the object (one undo step). Returns false if there was none.
    bool paint_clear();
    // {"object", "kind", "kind_index", "max_state", "parts": [{"index", "name", "triangles", "first_chunk",
    // "chunks"}], "chunks", "revision", "can_undo", "can_redo", "undo_steps", "redo_steps", "modified", "stroke",
    // "history_bytes", "radius_min", "radius_max", "tools", "gap_fill", "overhang_angle", "angle_max", "height_min",
    // "height_max", "gap_area_max"}, or null without a session. "tools": the stroke tools that Bambu Studio offers
    // for the kind (colour 0 1 2 5 4, support 0 1 3, seam 0 1; the engine takes every tool for every kind),
    // "gap_fill": it offers gap fill; "overhang_angle": its default angle for "on overhangs only" (support: the
    // object's support threshold angle if its supports are on with an automatic type, else 0).
    std::string paint_state_json();
    // Painted triangles of the session. since is the revision of the display data that the caller has
    // (PaintData::revision): 0 (or a revision of an earlier session) gives everything, which the first call after
    // paint_begin() must ask for; else only the chunks that changed after that revision (none if nothing did). A
    // chunk is a fixed group of triangles of one part, so a stroke only resends the chunks it touched. Everything is
    // sent anew (full) when the parts were turned or moved within the object (auto_orient()) or the number of
    // filaments changed; that takes a new revision as well, so a revision above `since` (PaintHit, paint_state_json())
    // always means new data.
    PaintData paint_display(int since);
    // Painted triangles of an object as stored in it (not the open session): kind 0 .. 2, or -1 for all three.
    // One chunk per painted part; chunk ids are part indexes.
    PaintData object_paint(int object_index, int kind) const;

    // --- fill and range tools, filament and support rules of painting -------------------
    // paint_stroke() with options, and the fill and range tools besides the brushes: 3 smart fill (the surface
    // around the touched facet up to edges sharper than options.fill_angle, whatever its paint), 4 bucket fill (the
    // touching paint of the touched state, up to such edges unless options.fill_angle < 0), 5 height range (the band
    // from the plate z of the touched point up options.height mm, on all parts of the object, seen with the copy's
    // matrix). Fill tools paint the region under every sample (the desktop paints the region under the pointer at
    // every mouse event); samples of a height range stroke paint the band from their lowest to their highest point.
    // radius is ignored by all but circle and sphere. options.overhang_angle applies to every tool. A stroke is one
    // undo step, as with the brushes. The paint_stroke() above is this one with default options and tools 0 .. 2.
    PaintHit paint_stroke(int instance_index, const std::vector<double> &rays, int tool, double radius, int state, bool start,
                          const PaintOptions &options);
    // The height range with a typed bottom (the desktop's "Bottom" field): paints bottom .. bottom + height (plate z,
    // mm; height 0.1 .. 8) on all parts, seen with the copy's matrix. One undo step; ends an open stroke first.
    // Returns true if the paint changed.
    bool paint_height_range(int instance_index, double bottom, double height, int state, double overhang_angle);
    // Gap fill as the desktop does it: every connected area of one state (painted or not) whose area is below `area`
    // (mm² in the coordinates of the part's mesh, as the desktop measures it; 0 .. 5) and that touches other states
    // takes the lowest of those states. paint_gaps() shows what paint_fill_gaps() would do: the triangles of those
    // areas, one chunk per part (id: part index), one range per new state (0: the paint is removed). It changes
    // nothing. paint_fill_gaps() does it on all parts as one undo step (ends an open stroke first) and returns true
    // if the paint changed.
    PaintData paint_gaps(double area);
    bool      paint_fill_gaps(double area);
    // Removes a project filament (1-based) the way Bambu Studio's filament list deletes one: colour paint of it goes
    // to `replacement` (1-based in the current numbering, 0: the paint is removed), higher filaments move down by one
    // everywhere. Object and part filaments of it become the replacement (else filament 1), those of height ranges
    // the replacement (else the object's); feature filaments (wall, infill, support ...) of objects, parts and height
    // ranges that name it fall back to the default, those of the process settings become the replacement (else the
    // default). Its filament settings go with it, those of the others move along. Refused in a colour session (code
    // "paint_session"); at least one filament stays.
    void remove_filament(int filament, int replacement);
    // Reorders the project filaments: order[i] is the current filament (1-based) that becomes filament i + 1; order
    // names every filament exactly once (remove_filament() removes one). Colour paint, object, part and height range
    // filaments, feature filaments of objects, parts, height ranges and the process, filament changes of the plate
    // and the filament settings follow their filament, as Bambu Studio's filament remapping does it; colour paint of
    // a state beyond the filaments is removed. Refused in a colour session (code "paint_session").
    void reorder_filaments(const std::vector<int> &order);
    // The fix that the app offers when an object has support enforcers but its supports are off
    // (scene "support_enforcers": "supports_off"): turns supports on with the manual type of the current support style,
    // normal(manual) or tree(manual), so that only the enforcers get support. Objects that had supports off before
    // keep getting none where they have no enforcers. Returns true if a setting changed.
    bool enable_support_for_enforcers();

private:
    struct Impl;
    std::unique_ptr<Impl> p;
    friend struct EngineTesting;
};

} // namespace slicy
