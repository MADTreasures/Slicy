// slicy_cli: drives the Slicy engine from the command line.
//
// It exists to test the engine on a PC with exactly the calls that the Android app makes.
// The arguments are executed from left to right like a small script, for example:
//
//   slicy_cli --resources <dir> --data <dir> add cube.stl arrange slice out.gcode.3mf
#include "slicy_core.hpp"
#include "engine_testing.hpp"

#include <algorithm>
#include <array>
#include <cctype>
#include <chrono>
#include <cmath>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <fstream>
#include <iostream>
#include <map>
#include <mutex>
#include <sstream>
#include <string>
#include <thread>
#include <vector>

namespace {

void usage()
{
    std::puts(
        "usage: slicy_cli step-convert <input.step> <output.slicystep> [<options json>]\n"
        "usage: slicy_cli --resources <dir> --data <dir> [--lang <code>] [--log <0-5>] [--threads <n>] [--quiet] [--keep-going] <command>...\n"
        "\n"
        "commands (executed in order):\n"
        "  version                          engine version\n"
        "  catalog                          printers, presets, bed types (JSON)\n"
        "  models                           printer models of the profiles (JSON)\n"
        "  printer <preset>                 select the printer preset\n"
        "  process <preset>                 select the process preset\n"
        "  bed <key>                        select the bed type\n"
        "  nozzle <extruder> <type>         flow type of a hotend (Standard, High Flow ...)\n"
        "  nozzles <extruder> <count>       hotends that a nozzle rack has at hand\n"
        "  filaments <json>                 [{\"preset\":..,\"color\":..,\"extruder\":..}, ...]\n"
        "  describe <scope> <key,key,...>   setting definitions and values (JSON)\n"
        "  set <scope> <key> <value>        change a setting\n"
        "  reset <scope>                    discard changed settings\n"
        "  open <file>                      read a file, print its description\n"
        "  import [<options json>]          add the opened file to the current plate\n"
        "  add <file>                       open + import\n"
        "  clear                            remove everything, leave one empty plate\n"
        "  scene                            content of all plates (JSON)\n"
        "  mesh <object>                    statistics of the display mesh\n"
        "  remove <object>                  remove its copies on the current plate\n"
        "  count <object> <copies>          number of copies on the current plate\n"
        "  move <object> <instance> <x> <y> <z>\n"
        "  filament <object> <part|-1> <filament>\n"
        "  rotate <object> <axis 0-2> <degrees>\n"
        "                                   turn its copies on the current plate\n"
        "  orient <object>                  automatic orientation (of the object, all plates)\n"
        "  arrange                          distribute the objects on the current plate\n"
        "  plates                           plates of the project (JSON)\n"
        "  plate-add                        add a plate after the last one and make it the current one\n"
        "  plate-remove <plate>             remove a plate together with the copies on it\n"
        "  plate-rename <plate> <name>\n"
        "  plate-select <plate>             make a plate the current one\n"
        "  plate-move <object> <instance|-1> <plate|-1>\n"
        "                                   move a copy (-1: all copies) onto a plate (-1: a new one)\n"
        "  arrange-all                      distribute the objects of all plates over the plates\n"
        "  plates-outside                   move the copies beside the current plate onto new plates\n"
        "  thumbnail <plate> <w> <h> <view> picture of a plate (view 0: iso, 1: top): size, covered pixels\n"
        "  slice <out.gcode.3mf>            slice the current plate, write the print file, print the summary\n"
        "  slice-all                        slice every plate with objects whose result is not valid anymore\n"
        "  export-plates <out> [<json>]     print file with the slices of several plates ({\"plates\":[..],\"with_model\":..})\n"
        "  plate-toolpaths <plate>          make the tool paths those of the slice of a plate\n"
        "  toolpaths                        statistics of the preview data (plates: toolpaths_plate)\n"
        "  load-gcode <file>                read a G-code file, print its summary and the statistics of its tool paths\n"
        "  read-3mf <file>                  what Bambu Studio's reader finds in a print file (JSON)\n"
        "  cancel-after <percent>           cancel the next long call once it reaches the percentage\n"
        "  cancel-in <milliseconds>         cancel the next long call from another thread after the time\n"
        "\n"
        "painting (a ray is \"ox,oy,oz,dx,dy,dz\" in plate coordinates):\n"
        "  paint <object> <color|support|seam>  start a painting session, print its state\n"
        "  hover <copy> <ray>               what the ray meets (JSON)\n"
        "  stroke <copy> <tool> <radius> <state> <ray>...\n"
        "                                   one stroke: a paint call per ray, then the end of the stroke; tool:\n"
        "                                   circle, sphere, triangle, smart-fill, bucket-fill or height-range\n"
        "  paint-options <fill-angle> <overhang-angle> <height>\n"
        "                                   options of the next strokes (defaults 30 0 0.2)\n"
        "  height-range <copy> <bottom> <height> <state> [<overhang-angle>]  paint a band of plate heights\n"
        "  gaps <area>                      statistics of the areas that gap fill would fill\n"
        "  fill-gaps <area>                 gap fill\n"
        "  paint-undo, paint-redo, paint-clear\n"
        "  paint-apply, paint-cancel        end the session with / without its changes\n"
        "  paint-state                      session state (JSON)\n"
        "  paint-display [<since>]          statistics of the session's display data\n"
        "  object-paint <object> [<kind>]   statistics of the paint stored in an object\n"
        "  save-project <file.3mf>          write the plate as a Bambu Studio project (for tests)\n"
        "  paint-history-limit <bytes>      undo memory of the next painting sessions (for tests)\n"
        "  mirror-part <object> <part> <x|y|z>  mirror a part within its object (for tests)\n"
        "  drop-object <object>             delete an object even while painting (for tests)\n"
        "  part-matrix <object> <part>      matrix of a part within its object (for tests)\n"
        "  remove-filament <filament> <replacement|0>  delete a project filament, its colour paint goes to the replacement\n"
        "  reorder-filaments <f,f,...>      the current filaments in their new order\n"
        "  enable-enforcer-support          turn supports on for the support enforcers (manual type)\n"
        "  model-set <object> <part|-1> <key> <value>  a setting of an object or part (for tests)\n"
        "  range-set <object> <min> <max> <key> <value>  a setting of a height range (for tests)\n"
        "  model-config <object>            own settings of an object, its parts and height ranges (for tests)\n"
        "  filament-change <z> <filament> [color]  add a filament change (or a colour change) of the plate (for tests)\n"
        "  filament-changes                 the filament and colour changes of the plate (for tests)\n"
        "  add-volume <object> <file.stl> <negative|modifier|blocker|enforcer> <x> <y> <z>\n"
        "                                   add a volume to an object, centred at x y z of the object (for tests)\n");
}

struct Args
{
    std::vector<std::string> items;
    size_t                   pos = 0;

    bool        has() const { return pos < items.size(); }
    std::string next(const char *what)
    {
        if (!has())
            throw slicy::Error(std::string("missing argument: ") + what);
        return items[pos++];
    }
    int    next_int(const char *what) { return std::atoi(next(what).c_str()); }
    double next_double(const char *what) { return std::atof(next(what).c_str()); }
};

std::vector<std::string> split(const std::string &text, char sep)
{
    std::vector<std::string> out;
    std::stringstream        stream(text);
    std::string              item;
    while (std::getline(stream, item, sep))
        if (!item.empty())
            out.push_back(item);
    return out;
}

// Reads the "offset"/"rotation"/"scale" arrays of an instance out of the scene JSON without a JSON
// library: the tool only needs them to keep the values it does not change.
bool find_array3(const std::string &json, size_t from, const char *key, double out[3])
{
    const std::string needle = std::string("\"") + key + "\":[";
    const size_t      at     = json.find(needle, from);
    if (at == std::string::npos)
        return false;
    return std::sscanf(json.c_str() + at + needle.size(), "%lf,%lf,%lf", &out[0], &out[1], &out[2]) == 3;
}

// Statistics of tool paths as JSON (without the closing brace, so that callers can add to it).
void print_toolpath_stats(const slicy::ToolpathData &tp)
{
    size_t strips = 0;
    for (uint32_t index : tp.indices)
        if (index == 0xFFFFFFFFu)
            ++strips;
    double min_v[3] = {1e30, 1e30, 1e30}, max_v[3] = {-1e30, -1e30, -1e30};
    for (size_t i = 0; i + 2 < tp.positions.size(); i += 3)
        for (int k = 0; k < 3; ++k) {
            min_v[k] = std::min(min_v[k], double(tp.positions[i + k]));
            max_v[k] = std::max(max_v[k], double(tp.positions[i + k]));
        }
    std::printf("{\"vertices\":%zu,\"indices\":%zu,\"strips\":%zu,\"layers\":%zu,\"first_z\":%.3f,\"last_z\":%.3f,"
                "\"min\":[%.3f,%.3f,%.3f],\"max\":[%.3f,%.3f,%.3f],\"bytes\":%zu,\"roles\":[",
                tp.positions.size() / 3, tp.indices.size(), strips, tp.layer_z.size(), tp.layer_z.empty() ? 0. : double(tp.layer_z.front()),
                tp.layer_z.empty() ? 0. : double(tp.layer_z.back()), min_v[0], min_v[1], min_v[2], max_v[0], max_v[1], max_v[2],
                tp.positions.size() * 4 + tp.roles.size() + tp.filaments.size() + tp.indices.size() * 4);
    // the extent of every kind of extrusion (the ids are those of "roles" in the slice summary)
    std::map<int, std::pair<std::array<double, 3>, std::array<double, 3>>> extents;
    for (size_t v = 0; v < tp.roles.size() && 3 * v + 2 < tp.positions.size(); ++v) {
        auto it = extents.find(tp.roles[v]);
        if (it == extents.end())
            it = extents.emplace(int(tp.roles[v]), std::make_pair(std::array<double, 3>{{1e30, 1e30, 1e30}}, std::array<double, 3>{{-1e30, -1e30, -1e30}})).first;
        for (size_t k = 0; k < 3; ++k) {
            it->second.first[k]  = std::min(it->second.first[k], double(tp.positions[3 * v + k]));
            it->second.second[k] = std::max(it->second.second[k], double(tp.positions[3 * v + k]));
        }
    }
    bool first_role = true;
    for (const auto &[role, extent] : extents) {
        std::printf("%s{\"id\":%d,\"min\":[%.3f,%.3f,%.3f],\"max\":[%.3f,%.3f,%.3f]}", first_role ? "" : ",", role, extent.first[0],
                    extent.first[1], extent.first[2], extent.second[0], extent.second[1], extent.second[2]);
        first_role = false;
    }
    std::printf("]");
}

// --- painting ---------------------------------------------------------------------------

bool parse_ray(const std::string &text, double out[6])
{
    char tail = 0;
    return std::sscanf(text.c_str(), "%lf,%lf,%lf,%lf,%lf,%lf%c", &out[0], &out[1], &out[2], &out[3], &out[4], &out[5], &tail) == 6;
}

int paint_kind(const std::string &name)
{
    if (name == "color" || name == "0")
        return 0;
    if (name == "support" || name == "1")
        return 1;
    if (name == "seam" || name == "2")
        return 2;
    throw slicy::Error("unknown paint kind: " + name, "usage");
}

void print_hit(const slicy::PaintHit &hit, bool changed)
{
    std::printf("{\"hit\":%s,\"part\":%d,\"facet\":%d,\"state\":%d,\"point\":[%.4f,%.4f,%.4f],\"normal\":[%.4f,%.4f,%.4f],"
                "\"object_point\":[%.4f,%.4f,%.4f],\"changed\":%s,\"revision\":%d}\n",
                hit.hit ? "true" : "false", hit.part, hit.facet, hit.state, hit.point[0], hit.point[1], hit.point[2], hit.normal[0],
                hit.normal[1], hit.normal[2], hit.object_point[0], hit.object_point[1], hit.object_point[2], changed ? "true" : "false",
                hit.revision);
}

// Options of the next strokes (paint-options).
slicy::PaintOptions stroke_options;

int paint_tool(const std::string &name)
{
    static const char *const names[] = {"circle", "sphere", "triangle", "smart-fill", "bucket-fill", "height-range"};
    for (int i = 0; i < int(sizeof(names) / sizeof(names[0])); ++i)
        if (name == names[i])
            return i;
    throw slicy::Error("unknown tool: " + name, "usage");
}

// Triangles and area per (kind, state) of display data.
void print_paint(const slicy::PaintData &data)
{
    std::map<std::pair<int, int>, std::pair<size_t, double>> sums;
    for (size_t r = 0; r + 4 < data.ranges.size(); r += 5) {
        auto &sum = sums[{data.ranges[r + 1], data.ranges[r + 2]}];
        for (int i = data.ranges[r + 3]; i + 2 < data.ranges[r + 3] + data.ranges[r + 4]; i += 3) {
            const float *a = &data.positions[size_t(data.indices[size_t(i)]) * 3];
            const float *b = &data.positions[size_t(data.indices[size_t(i) + 1]) * 3];
            const float *c = &data.positions[size_t(data.indices[size_t(i) + 2]) * 3];
            const double u[3] = {double(b[0]) - a[0], double(b[1]) - a[1], double(b[2]) - a[2]};
            const double v[3] = {double(c[0]) - a[0], double(c[1]) - a[1], double(c[2]) - a[2]};
            const double n[3] = {u[1] * v[2] - u[2] * v[1], u[2] * v[0] - u[0] * v[2], u[0] * v[1] - u[1] * v[0]};
            sum.first += 1;
            sum.second += 0.5 * std::sqrt(n[0] * n[0] + n[1] * n[1] + n[2] * n[2]);
        }
    }
    std::printf("{\"revision\":%d,\"full\":%s,\"chunks\":%zu,\"vertices\":%zu,\"triangles\":%zu,\"paint\":[", data.revision,
                data.full ? "true" : "false", data.chunks.size() / 3, data.positions.size() / 3, data.indices.size() / 3);
    bool first = true;
    for (const auto &[key, sum] : sums) {
        std::printf("%s{\"kind\":%d,\"state\":%d,\"triangles\":%zu,\"area\":%.4f}", first ? "" : ",", key.first, key.second, sum.first, sum.second);
        first = false;
    }
    std::printf("]}\n");
}

// Runs a painting command; false if cmd is none.
bool paint_command(const std::string &cmd, Args &args, slicy::Engine &engine)
{
    if (cmd == "paint") {
        const int object = args.next_int("object");
        std::printf("%s\n", engine.paint_begin(object, paint_kind(args.next("kind"))).c_str());
    } else if (cmd == "hover") {
        const int copy = args.next_int("copy");
        double    ray[6];
        if (!parse_ray(args.next("ray"), ray))
            throw slicy::Error("invalid ray", "usage");
        const slicy::PaintHit hit = engine.paint_hover(copy, ray);
        print_hit(hit, false);
    } else if (cmd == "stroke") {
        const int    copy   = args.next_int("copy");
        const int    tool   = paint_tool(args.next("tool"));
        const double radius = args.next_double("radius");
        const int    state  = args.next_int("state");
        double       ray[6];
        if (!args.has() || !parse_ray(args.items[args.pos], ray))
            throw slicy::Error("missing argument: ray", "usage");
        slicy::PaintHit hit;
        bool            changed = false, start = true;
        while (args.has() && parse_ray(args.items[args.pos], ray)) {
            ++args.pos;
            hit     = engine.paint_stroke(copy, std::vector<double>(ray, ray + 6), tool, radius, state, start, stroke_options);
            changed = changed || hit.changed;
            start   = false;
        }
        const bool step = engine.paint_stroke_end();
        print_hit(hit, changed);
        std::fprintf(stderr, "[stroke %s]\n", step ? "added an undo step" : "changed nothing");
    } else if (cmd == "paint-options") {
        stroke_options.fill_angle     = args.next_double("fill angle");
        stroke_options.overhang_angle = args.next_double("overhang angle");
        stroke_options.height         = args.next_double("height");
    } else if (cmd == "height-range") {
        const int    copy   = args.next_int("copy");
        const double bottom = args.next_double("bottom");
        const double height = args.next_double("height");
        const int    state  = args.next_int("state");
        double       angle  = 0.;
        if (args.has() && !args.items[args.pos].empty() && (std::isdigit(static_cast<unsigned char>(args.items[args.pos][0])) != 0))
            angle = args.next_double("overhang angle");
        std::printf("{\"changed\":%s}\n", engine.paint_height_range(copy, bottom, height, state, angle) ? "true" : "false");
    } else if (cmd == "gaps") {
        print_paint(engine.paint_gaps(args.next_double("area")));
    } else if (cmd == "fill-gaps") {
        std::printf("{\"changed\":%s}\n", engine.paint_fill_gaps(args.next_double("area")) ? "true" : "false");
    } else if (cmd == "remove-filament") {
        const int filament = args.next_int("filament");
        engine.remove_filament(filament, args.next_int("replacement"));
    } else if (cmd == "reorder-filaments") {
        std::vector<int> order;
        for (const std::string &item : split(args.next("order"), ','))
            order.push_back(std::atoi(item.c_str()));
        engine.reorder_filaments(order);
    } else if (cmd == "enable-enforcer-support") {
        std::printf("{\"changed\":%s}\n", engine.enable_support_for_enforcers() ? "true" : "false");
    } else if (cmd == "paint-undo") {
        std::printf("{\"undone\":%s}\n", engine.paint_undo() ? "true" : "false");
    } else if (cmd == "paint-redo") {
        std::printf("{\"redone\":%s}\n", engine.paint_redo() ? "true" : "false");
    } else if (cmd == "paint-clear") {
        std::printf("{\"cleared\":%s}\n", engine.paint_clear() ? "true" : "false");
    } else if (cmd == "paint-apply") {
        std::printf("{\"changed\":%s}\n", engine.paint_end(true) ? "true" : "false");
    } else if (cmd == "paint-cancel") {
        engine.paint_end(false);
    } else if (cmd == "paint-state") {
        std::printf("%s\n", engine.paint_state_json().c_str());
    } else if (cmd == "paint-display") {
        int since = 0;
        if (args.has() && !args.items[args.pos].empty() && (std::isdigit(static_cast<unsigned char>(args.items[args.pos][0])) != 0))
            since = args.next_int("since");
        print_paint(engine.paint_display(since));
    } else if (cmd == "object-paint") {
        const int object = args.next_int("object");
        int       kind   = -1;
        if (args.has() && (args.items[args.pos] == "color" || args.items[args.pos] == "support" || args.items[args.pos] == "seam"))
            kind = paint_kind(args.next("kind"));
        print_paint(engine.object_paint(object, kind));
    } else if (cmd == "save-project") {
        slicy::EngineTesting::save_project(engine, args.next("file"));
    } else if (cmd == "paint-history-limit") {
        slicy::EngineTesting::set_paint_history_limit(engine, size_t(std::max(0., args.next_double("bytes"))));
    } else if (cmd == "mirror-part") {
        const int         object = args.next_int("object");
        const int         part   = args.next_int("part");
        const std::string axis   = args.next("axis");
        slicy::EngineTesting::mirror_part(engine, object, part, axis == "x" ? 0 : axis == "y" ? 1 : axis == "z" ? 2 : -1);
    } else if (cmd == "drop-object") {
        slicy::EngineTesting::drop_object(engine, args.next_int("object"));
    } else if (cmd == "model-set") {
        const int         object = args.next_int("object");
        const int         part   = args.next_int("part");
        const std::string key    = args.next("key");
        slicy::EngineTesting::set_model_config(engine, object, part, key, args.next("value"));
    } else if (cmd == "range-set") {
        const int         object = args.next_int("object");
        const double      min_z  = args.next_double("min");
        const double      max_z  = args.next_double("max");
        const std::string key    = args.next("key");
        slicy::EngineTesting::set_range_config(engine, object, min_z, max_z, key, args.next("value"));
    } else if (cmd == "model-config") {
        std::printf("%s\n", slicy::EngineTesting::model_config_json(engine, args.next_int("object")).c_str());
    } else if (cmd == "filament-change") {
        const double z        = args.next_double("z");
        const int    filament = args.next_int("filament");
        bool         color    = false;
        if (args.has() && args.items[args.pos] == "color") {
            ++args.pos;
            color = true;
        }
        slicy::EngineTesting::add_filament_change(engine, z, filament, color);
    } else if (cmd == "filament-changes") {
        std::printf("%s\n", slicy::EngineTesting::filament_changes_json(engine).c_str());
    } else if (cmd == "add-volume") {
        const int         object = args.next_int("object");
        const std::string stl    = args.next("file");
        const std::string type   = args.next("type");
        const int         kind   = type == "negative" ? 1 : type == "modifier" ? 2 : type == "blocker" ? 3 : type == "enforcer" ? 4 : -1;
        if (kind < 0)
            throw slicy::Error("unknown volume type: " + type, "usage");
        double offset[3];
        for (double &v : offset)
            v = args.next_double("coordinate");
        slicy::EngineTesting::add_volume(engine, object, stl, kind, offset);
    } else if (cmd == "part-matrix") {
        const int object = args.next_int("object");
        std::printf("%s\n", slicy::EngineTesting::part_matrix_json(engine, object, args.next_int("part")).c_str());
    } else
        return false;
    return true;
}

} // namespace

int main(int argc, char **argv)
{
    if (argc > 1 && std::strcmp(argv[1], "step-convert") == 0) {
        if (argc != 4 && argc != 5) {
            usage();
            return 2;
        }
        try {
            const std::string found = slicy::step_convert(argv[2], argv[3], argc == 5 ? argv[4] : "{}", [](int percent, const std::string &) {
                std::fprintf(stderr, "[%d%%]\n", percent);
            });
            std::printf("%s\n", found.c_str());
            return 0;
        } catch (const slicy::Error &e) {
            std::fprintf(stderr, "error [%s]: %s\n", e.code().c_str(), e.what());
            return 1;
        }
    }
    slicy::InitOptions options;
    bool               quiet        = false;
    bool               keep_going   = false; // report errors of single commands and carry on (for tests)
    int                cancel_after = -1;
    Args               args;
    for (int i = 1; i < argc; ++i) {
        const std::string arg = argv[i];
        auto              value = [&](const char *name) -> std::string {
            if (i + 1 >= argc) {
                std::fprintf(stderr, "missing value for %s\n", name);
                std::exit(2);
            }
            return argv[++i];
        };
        if (arg == "--resources")
            options.resources_dir = value("--resources");
        else if (arg == "--data")
            options.data_dir = value("--data");
        else if (arg == "--lang")
            options.language = value("--lang");
        else if (arg == "--log")
            options.log_level = std::atoi(value("--log").c_str());
        else if (arg == "--threads")
            options.threads = std::atoi(value("--threads").c_str());
        else if (arg == "--quiet")
            quiet = true;
        else if (arg == "--keep-going")
            keep_going = true;
        else if (arg == "--help" || arg == "-h") {
            usage();
            return 0;
        } else
            args.items.push_back(arg);
    }
    if (args.items.empty()) {
        usage();
        return 2;
    }

    slicy::Engine engine;
    try {
        if (args.items.size() == 1 && args.items[0] == "version") {
            std::printf("%s\n", slicy::Engine::engine_version());
            return 0;
        }
        if (options.resources_dir.empty() || options.data_dir.empty())
            throw slicy::Error("--resources and --data are required");

        const auto t0 = std::chrono::steady_clock::now();
        engine.initialize(options);
        if (!quiet)
            std::fprintf(stderr, "[init %.2fs]\n", std::chrono::duration<double>(std::chrono::steady_clock::now() - t0).count());

        int  last_percent = -2;
        // when cancel() was called during the running command (to measure how long it takes to stop)
        std::chrono::steady_clock::time_point canceled_at{};
        std::mutex                            canceled_mutex;
        int                                   cancel_in_ms = -1;
        auto progress     = [&](int percent, const std::string &message) {
            if (cancel_after >= 0 && percent >= cancel_after) {
                cancel_after = -1;
                std::fprintf(stderr, "[cancel requested at %d%%]\n", percent);
                {
                    std::lock_guard<std::mutex> lock(canceled_mutex);
                    canceled_at = std::chrono::steady_clock::now();
                }
                engine.cancel();
            }
            if (quiet || percent == last_percent)
                return;
            last_percent = percent;
            std::fprintf(stderr, "[%3d%%] %s\n", percent, message.c_str());
        };

        while (args.has()) {
            const std::string cmd   = args.next("command");
            const auto        start = std::chrono::steady_clock::now();
            // cancel-in: another thread cancels the command after the given time
            std::thread canceller;
            if (cancel_in_ms >= 0 && cmd != "cancel-in" && cmd != "cancel-after") {
                const int delay = cancel_in_ms;
                cancel_in_ms    = -1;
                canceller       = std::thread([&engine, &canceled_at, &canceled_mutex, delay]() {
                    std::this_thread::sleep_for(std::chrono::milliseconds(delay));
                    {
                        std::lock_guard<std::mutex> lock(canceled_mutex);
                        canceled_at = std::chrono::steady_clock::now();
                    }
                    engine.cancel();
                });
            }
            struct Join
            {
                std::thread &thread;
                ~Join()
                {
                    if (thread.joinable())
                        thread.join();
                }
            } join{canceller};
            try {
            if (cmd == "version") {
                std::printf("%s\n", slicy::Engine::engine_version());
            } else if (cmd == "localize") {
                std::printf("%s\n", engine.localize(args.next("text")).c_str());
            } else if (cmd == "catalog") {
                std::printf("%s\n", engine.catalog_json().c_str());
            } else if (cmd == "models") {
                std::printf("%s\n", engine.printer_models_json().c_str());
            } else if (cmd == "printer") {
                engine.select_printer(args.next("preset"));
            } else if (cmd == "process") {
                engine.select_process(args.next("preset"));
            } else if (cmd == "bed") {
                engine.set_bed_type(args.next("bed type"));
            } else if (cmd == "nozzle") {
                const int extruder = args.next_int("extruder");
                engine.set_nozzle_volume_type(extruder, args.next("type"));
            } else if (cmd == "nozzles") {
                const int extruder = args.next_int("extruder");
                engine.set_nozzle_count(extruder, args.next_int("count"));
            } else if (cmd == "filaments") {
                engine.set_filaments(args.next("json"));
            } else if (cmd == "describe") {
                const std::string scope = args.next("scope");
                std::printf("%s\n", engine.describe_settings(scope, split(args.next("keys"), ',')).c_str());
            } else if (cmd == "set") {
                const std::string scope = args.next("scope");
                const std::string key   = args.next("key");
                engine.set_setting(scope, key, args.next("value"));
            } else if (cmd == "reset") {
                engine.reset_settings(args.next("scope"));
            } else if (cmd == "open") {
                std::printf("%s\n", engine.open_file(args.next("file"), progress).c_str());
            } else if (cmd == "import") {
                std::string opts = "{}";
                if (args.has() && !args.items[args.pos].empty() && args.items[args.pos][0] == '{')
                    opts = args.next("options");
                std::printf("%s\n", engine.import_pending(opts).c_str());
            } else if (cmd == "add") {
                const std::string scene = engine.add_model_file(args.next("file"), progress);
                if (!quiet)
                    std::printf("%s\n", scene.c_str());
            } else if (cmd == "clear") {
                engine.clear_scene();
            } else if (cmd == "scene") {
                std::printf("%s\n", engine.scene_json().c_str());
            } else if (cmd == "mesh") {
                const slicy::MeshData mesh = engine.object_mesh(args.next_int("object"));
                std::printf("{\"vertices\":%zu,\"triangles\":%zu,\"parts\":[", mesh.positions.size() / 3, mesh.indices.size() / 3);
                for (size_t i = 0; i < mesh.parts.size(); ++i)
                    std::printf("%s{\"first\":%d,\"count\":%d,\"filament\":%d}", i ? "," : "", mesh.parts[i].first_index, mesh.parts[i].index_count,
                                mesh.parts[i].filament);
                std::printf("]}\n");
            } else if (cmd == "remove") {
                engine.remove_object(args.next_int("object"));
            } else if (cmd == "count") {
                const int object = args.next_int("object");
                std::printf("{\"copies\":%d}\n", engine.set_instance_count(object, args.next_int("copies")));
            } else if (cmd == "move") {
                const int object   = args.next_int("object");
                const int instance = args.next_int("instance");
                double    offset[3], rotation[3] = {0, 0, 0}, scale[3] = {1, 1, 1};
                for (double &v : offset)
                    v = args.next_double("coordinate");
                // keep rotation and scale of the instance
                const std::string scene = engine.scene_json();
                size_t            at    = 0;
                for (int o = 0; o <= object && at != std::string::npos; ++o)
                    at = scene.find("\"instances\":[", at + 1);
                for (int i = 0; i < instance && at != std::string::npos; ++i)
                    at = scene.find("\"offset\":[", at + 1) + 1;
                if (at != std::string::npos) {
                    find_array3(scene, at, "rotation", rotation);
                    find_array3(scene, at, "scale", scale);
                }
                engine.set_instance_transform(object, instance, offset, rotation, scale);
            } else if (cmd == "filament") {
                const int object = args.next_int("object");
                const int part   = args.next_int("part");
                engine.set_object_filament(object, part, args.next_int("filament"));
            } else if (cmd == "rotate") {
                const int object = args.next_int("object");
                const int axis   = args.next_int("axis");
                engine.rotate_object(object, axis, args.next_double("degrees") * M_PI / 180.);
            } else if (cmd == "orient") {
                engine.auto_orient(args.next_int("object"));
            } else if (cmd == "arrange") {
                const bool fits = engine.arrange();
                std::printf("{\"arranged\":%s}\n", fits ? "true" : "false");
            } else if (cmd == "plates") {
                std::printf("%s\n", engine.plates_json().c_str());
            } else if (cmd == "plate-add") {
                std::printf("{\"plate\":%d}\n", engine.add_plate());
            } else if (cmd == "plate-remove") {
                engine.remove_plate(args.next_int("plate"));
            } else if (cmd == "plate-rename") {
                const int plate = args.next_int("plate");
                engine.rename_plate(plate, args.next("name"));
            } else if (cmd == "plate-select") {
                engine.select_plate(args.next_int("plate"));
            } else if (cmd == "plate-move") {
                const int object   = args.next_int("object");
                const int instance = args.next_int("instance");
                std::printf("{\"plate\":%d}\n", engine.move_to_plate(object, instance, args.next_int("plate")));
            } else if (cmd == "arrange-all") {
                const bool fits = engine.arrange_all();
                std::printf("{\"arranged\":%s}\n", fits ? "true" : "false");
            } else if (cmd == "plates-outside") {
                std::printf("{\"new_plates\":%d}\n", engine.move_outside_to_new_plates());
            } else if (cmd == "thumbnail") {
                const int plate  = args.next_int("plate");
                const int width  = args.next_int("width");
                const int height = args.next_int("height");
                const int view   = args.next_int("view");
                const std::vector<uint8_t> rgba = engine.plate_thumbnail(plate, width, height, view);
                size_t covered = 0;
                for (size_t i = 3; i < rgba.size(); i += 4)
                    if (rgba[i] != 0)
                        ++covered;
                std::printf("{\"width\":%d,\"height\":%d,\"bytes\":%zu,\"covered\":%zu}\n", width, height, rgba.size(), covered);
            } else if (cmd == "cancel-after") {
                cancel_after = args.next_int("percent");
            } else if (cmd == "cancel-in") {
                cancel_in_ms = args.next_int("milliseconds");
            } else if (cmd == "slice") {
                last_percent = -2;
                std::printf("%s\n", engine.slice(args.next("output file"), progress).c_str());
            } else if (cmd == "slice-all") {
                last_percent = -2;
                std::printf("%s\n", engine.slice_all(progress).c_str());
            } else if (cmd == "export-plates") {
                last_percent = -2;
                const std::string output = args.next("output file");
                std::string       opts   = "{}";
                if (args.has() && !args.items[args.pos].empty() && args.items[args.pos][0] == '{')
                    opts = args.next("options");
                std::printf("%s\n", engine.export_plates(output, opts, progress).c_str());
            } else if (cmd == "plate-toolpaths") {
                last_percent = -2;
                engine.load_plate_toolpaths(args.next_int("plate"), progress);
            } else if (cmd == "load-gcode") {
                last_percent = -2;
                slicy::ToolpathData tp;
                const std::string   summary = engine.load_gcode(args.next("file"), tp, progress);
                std::printf("%s\n", summary.c_str());
                print_toolpath_stats(tp);
                std::printf("}\n");
            } else if (cmd == "read-3mf") {
                std::printf("%s\n", engine.read_print_file(args.next("file")).c_str());
            } else if (cmd == "toolpaths") {
                print_toolpath_stats(engine.toolpaths());
                std::printf("}\n");
            } else if (paint_command(cmd, args, engine)) {
            } else {
                throw slicy::Error("unknown command: " + cmd, "usage");
            }
            } catch (const slicy::Error &e) {
                if (join.thread.joinable())
                    join.thread.join();
                {
                    std::lock_guard<std::mutex> lock(canceled_mutex);
                    if (canceled_at != std::chrono::steady_clock::time_point{}) {
                        std::fprintf(stderr, "[stopped %.3fs after cancel()]\n",
                                     std::chrono::duration<double>(std::chrono::steady_clock::now() - canceled_at).count());
                        canceled_at = {};
                    }
                }
                if (!keep_going || e.code() == "usage")
                    throw;
                std::fprintf(stderr, "error [%s]: %s\n", e.code().c_str(), e.what());
                std::printf("{\"error\":\"%s\"}\n", e.code().c_str());
            }
            if (join.thread.joinable())
                join.thread.join();
            {
                std::lock_guard<std::mutex> lock(canceled_mutex);
                if (canceled_at != std::chrono::steady_clock::time_point{}) {
                    std::fprintf(stderr, "[finished %.3fs after cancel()]\n",
                                 std::chrono::duration<double>(std::chrono::steady_clock::now() - canceled_at).count());
                    canceled_at = {};
                }
            }
            if (!quiet)
                std::fprintf(stderr, "[%s %.2fs]\n", cmd.c_str(), std::chrono::duration<double>(std::chrono::steady_clock::now() - start).count());
        }
    } catch (const slicy::Error &e) {
        std::fprintf(stderr, "error [%s]: %s\n", e.code().c_str(), e.what());
        return 1;
    } catch (const std::exception &e) {
        std::fprintf(stderr, "unexpected error: %s\n", e.what());
        return 3;
    }
    return 0;
}
