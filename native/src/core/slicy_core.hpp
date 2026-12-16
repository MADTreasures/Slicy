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
//   "paint_session" refused because a painting session is open, or there is no (valid) session; see paint_begin()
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
    //  "structure": "corexy" | "i3", "bed_types": [keys], "default_bed_type": key}
    std::string printer_models_json() const;
    // Selects another printer preset. The project is taken along: the process preset of the same name (or else of the
    // same layer height), for every filament the preset of the same material, the changed settings that still apply,
    // the colours and the objects. Filaments of the main nozzle stay on the main nozzle. With another nozzle size the
    // settings that depend on it (layer heights, line widths) are dropped from the process and from objects, parts
    // and height ranges. Objects that are not on the new plate anymore, or not where their nozzles reach, are put
    // back onto it (the layout is centred or, if that is not enough, arranged anew); what fits nowhere lies beside
    // the plate, an object that is only too tall stays where it is. The result of the last slice is dropped.
    void select_printer(const std::string &preset_name);
    void select_process(const std::string &preset_name);
    void set_bed_type(const std::string &bed_type_key);
    // Flow type of the hotend mounted on an extruder (1 = left, 2 = right), one of the catalog's "nozzle_types":
    // "Standard", "High Flow", ... On an extruder with a nozzle rack all hotends of the rack are of this type;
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
    // scope: "process", "printer" or "filament:<index>" (0-based filament index).
    std::string describe_settings(const std::string &scope, const std::vector<std::string> &keys) const;
    // Sets an option. The value uses the engine's text serialisation of a single value
    // (the same strings that appear in Bambu Studio's JSON presets, e.g. "0.2", "1", "15%", "grid").
    void set_setting(const std::string &scope, const std::string &key, const std::string &value);
    // Discards all changes of the scope and returns to the selected system preset.
    void reset_settings(const std::string &scope);

    // --- scene ---------------------------------------------------------------------------
    // Reads an STL / 3MF / OBJ file and keeps it as the pending import. Returns a description:
    // {"project": bool, "objects": 5, "plates": [{"index": 1, "name": "", "objects": 3}],
    //  "filaments": [{"color": "#RRGGBB", "type": "PLA", "preset": "..."}],
    //  "settings": [{"key": "...", "label": "...", "value": "..."}], "unit_hint": "" | "m" | "in"}
    std::string open_file(const std::string &path, const ProgressFn &progress = nullptr);
    // Adds the pending import to the plate and returns the scene. Options (JSON object, all optional):
    //   "plate":         0 = all objects, n > 0 = only the objects of that plate of a multi plate project
    //   "scale":         uniform scale factor for plain geometry files (unit conversion)
    //   "use_filaments": take over the filament list (colours, materials) of a project file (default true)
    //   "use_settings":  take over the model related process settings of a project file (default true)
    // Filaments and settings are only taken over when the plate is empty. The objects of a project keep their layout
    // where it suits the selected printer (on the plate, where their nozzles reach, clear of the places the printer
    // needs for itself), otherwise they are arranged anew. Objects of a project for another nozzle size lose their own
    // layer heights and line widths.
    std::string import_pending(const std::string &options_json = "{}");
    void        discard_pending();
    // open_file() + import_pending()
    std::string add_model_file(const std::string &path, const ProgressFn &progress = nullptr);
    void        clear_scene();
    // Objects on the plate with their transformations and sizes, plus bed information.
    std::string scene_json() const;
    MeshData    object_mesh(int object_index) const;
    void        remove_object(int object_index);
    // Sets the number of copies of the object. New copies are put beside the objects that are on the plate; copies
    // that find no place are dropped. Returns the resulting number of copies.
    int set_instance_count(int object_index, int count);
    // offset in mm, rotation in radians (XYZ euler angles), scale factors.
    void set_instance_transform(int object_index, int instance_index, const double offset[3], const double rotation[3],
                                const double scale[3]);
    // Assigns a filament (1-based) to the whole object (part_index < 0) or to a single part.
    void set_object_filament(int object_index, int part_index, int filament);
    // Rotates all copies of the object around a plate axis (0 = X, 1 = Y, 2 = Z) and puts it back onto the bed.
    void rotate_object(int object_index, int axis, double angle_rad);
    // Puts the object back onto the bed after it has been rotated or scaled.
    void drop_to_bed(int object_index);
    // Lays the object onto the face that is best suited for printing.
    void auto_orient(int object_index);
    // Distributes all objects over the plate. Returns false if they do not all fit.
    bool arrange();

    // --- slicing -------------------------------------------------------------------------
    // Slices the plate and writes a printer-ready .gcode.3mf to output_path.
    // Returns a JSON summary (time, filament usage, warnings, errors ...). "printable" is false
    // if the result must not be sent to the printer ("errors" says why). "warning_details" holds the
    // warnings again as {"text", "key", "code"} with the slicer's key and the error code of the print
    // file where there is one. Throws slicy::Error on failure; its code() is "canceled" if cancel()
    // was called, "validation" for what Bambu Studio refuses as well (e.g. a filament that no hotend
    // of its nozzle can print).
    std::string slice(const std::string &output_path, const ProgressFn &progress);
    // May be called from any thread while slice() is running.
    void cancel();
    // Tool paths of the last successful slice.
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
    // "history_bytes", "radius_min", "radius_max"}, or null without a session.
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

private:
    struct Impl;
    std::unique_ptr<Impl> p;
    friend struct EngineTesting;
};

} // namespace slicy
