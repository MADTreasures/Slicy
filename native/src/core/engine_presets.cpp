// Engine: start-up, preset selection and settings.
#include "engine_impl.hpp"
#include "logging.hpp"
#include "translations.hpp"

#include <algorithm>
#include <cmath>
#include <fstream>
#include <limits>

#include <boost/algorithm/string.hpp>
#include <boost/filesystem.hpp>
#include <boost/format.hpp>
#include <boost/log/trivial.hpp>

#include "libslic3r/FlushVolCalc.hpp"
#include "libslic3r/LocalesUtils.hpp"
#include "libslic3r/Slicing.hpp"
#include "libslic3r/Utils.hpp"
#include "libslic3r_version.h"

namespace slicy {

using namespace Slic3r;
namespace fs = boost::filesystem;

// ---------------------------------------------------------------------------------------
// helpers
// ---------------------------------------------------------------------------------------

std::array<uint8_t, 3> parse_color(const std::string &color)
{
    std::array<uint8_t, 3> rgb{{128, 128, 128}};
    if (color.size() >= 7 && color[0] == '#') {
        try {
            for (int i = 0; i < 3; ++i)
                rgb[i] = uint8_t(std::stoi(color.substr(1 + 2 * i, 2), nullptr, 16));
        } catch (...) {
            rgb = {{128, 128, 128}};
        }
    }
    return rgb;
}

std::string normalize_color(const std::string &color)
{
    std::string c = boost::trim_copy(color);
    if (!c.empty() && c[0] != '#')
        c = "#" + c;
    const bool valid = (c.size() == 7 || c.size() == 9) && std::all_of(c.begin() + 1, c.end(), [](unsigned char ch) { return std::isxdigit(ch) != 0; });
    if (!valid)
        return "#00AE42";
    boost::to_upper(c);
    return c;
}

json points_to_json(const Pointfs &pts)
{
    json arr = json::array();
    for (const Vec2d &pt : pts)
        arr.push_back({pt.x(), pt.y()});
    return arr;
}

std::string strip_vendor_suffix(const std::string &name)
{
    const size_t pos = name.find(" @");
    return pos == std::string::npos ? name : name.substr(0, pos);
}

bool bed_type_supported(const VendorProfile::PrinterModel *model, const std::string &bed_type_key)
{
    if (model == nullptr)
        return true;
    const std::vector<std::string> &excluded = model->not_support_bed_types;
    if (std::find(excluded.begin(), excluded.end(), bed_type_key) != excluded.end())
        return false;
    const ConfigOptionDef *def = print_config_def.get("curr_bed_type");
    if (def != nullptr)
        for (size_t i = 0; i < def->enum_values.size() && i < def->enum_labels.size(); ++i)
            if (def->enum_values[i] == bed_type_key)
                return std::find(excluded.begin(), excluded.end(), def->enum_labels[i]) == excluded.end();
    return true;
}

namespace {

// The printer that is selected until the app chooses one.
const char *const DEFAULT_PRINTER = "Bambu Lab H2D 0.4 nozzle";

// Distinct default colours for filaments that are added automatically.
const char *const PALETTE[] = {"#00AE42", "#F4EE2A", "#0A2CA5", "#C12E1F", "#FFFFFF", "#161616", "#FF6A13", "#8E9089",
                               "#5E43B7", "#00B1B7", "#E4BD68", "#F55A74", "#9D432C", "#BECF00", "#545454", "#A6A9AA"};

std::string option_type_name(ConfigOptionType type)
{
    switch (type) {
    case coFloat:
    case coFloats: return "float";
    case coInt:
    case coInts: return "int";
    case coBool:
    case coBools: return "bool";
    case coPercent:
    case coPercents: return "percent";
    case coFloatOrPercent:
    case coFloatsOrPercents: return "float_or_percent";
    case coEnum:
    case coEnums: return "enum";
    case coString:
    case coStrings: return "string";
    case coPoint:
    case coPoints: return "point";
    default: return "other";
    }
}

// Serialises the element `index` of a vector option (or the whole value of a scalar option).
std::string serialize_at(const ConfigOption &opt, int index)
{
    if (opt.is_scalar())
        return opt.serialize();
    const auto                    &vec    = static_cast<const ConfigOptionVectorBase &>(opt);
    const std::vector<std::string> values = vec.vserialize();
    if (values.empty())
        return std::string();
    const size_t i = (index >= 0 && size_t(index) < values.size()) ? size_t(index) : 0;
    return values[i];
}

// Parses `value` into a single-element copy of `like`.
std::unique_ptr<ConfigOption> parse_single(const ConfigOption &like, const std::string &key, const std::string &value)
{
    std::unique_ptr<ConfigOption> tmp(like.clone());
    bool                          ok = false;
    try {
        ok = tmp->deserialize(value, false);
    } catch (const std::exception &) {
        ok = false;
    }
    if (!ok)
        throw Error((boost::format(translate("Invalid value \"%1%\" for setting %2%")) % value % key).str());
    if (!tmp->is_scalar() && static_cast<const ConfigOptionVectorBase *>(tmp.get())->size() != 1)
        throw Error("Setting " + key + " expects a single value");
    return tmp;
}

// A limit of the definition of an option, if it has one (they default to the largest numbers).
bool has_limit(double limit, int unset)
{
    return std::abs(limit) < 1e9 && limit != unset;
}

// The smallest maximum volumetric speed of a filament: Bambu Studio sets a smaller one back to it
// (ConfigManipulation::check_filament_max_volumetric_speed()).
constexpr double MIN_VOLUMETRIC_SPEED = 0.5;

// Refuses a number that Bambu Studio does not take for a setting either:
// - one outside the limits of the definition. Bambu Studio's input fields hold a number to them: the text field
//   (Field::get_value_by_opt_type()) and the spinner for whole numbers. Not held to them, and not checked here, are
//   the flow ratio of a filament (allowed after a question), a whole number with a list of choices that also takes
//   typed input, and a length that may be a percentage.
// - a layer height or first layer height of zero and a maximum volumetric speed below 0.5 mm3/s, which Bambu Studio
//   takes back with a message (ConfigManipulation). With a layer height of zero slicing used up the memory.
void check_setting_range(const std::string &key, const std::string &value, const ConfigOption &parsed)
{
    double number  = 0.;
    bool   spinner = false;
    switch (parsed.type()) {
    case coFloat:
    case coPercent: number = parsed.getFloat(); break;
    case coInt:
        number  = parsed.getInt();
        spinner = true;
        break;
    case coFloats:
    case coPercents: {
        const auto &list = static_cast<const ConfigOptionVector<double> &>(parsed);
        if (list.values.empty() || list.is_nil(0))
            return;
        number = list.values.front();
        break;
    }
    case coInts: {
        const auto &list = static_cast<const ConfigOptionVector<int> &>(parsed);
        if (list.values.empty() || list.is_nil(0))
            return;
        number  = list.values.front();
        spinner = true;
        break;
    }
    default: return;
    }
    const ConfigOptionDef *def     = print_config_def.get(key);
    bool                   refused = false;
    if (def != nullptr && key != "filament_flow_ratio" && !(spinner && def->gui_type == ConfigOptionDef::GUIType::i_enum_open))
        refused = (has_limit(def->min, INT_MIN) && number < def->min) || (has_limit(def->max, INT_MAX) && number > def->max);
    if (key == "layer_height" || key == "initial_layer_print_height")
        refused = refused || number < EPSILON;
    if (key == "filament_max_volumetric_speed")
        refused = refused || number < MIN_VOLUMETRIC_SPEED;
    if (refused)
        throw Error("Value " + value + " is out of range for setting " + key, "out_of_range");
}

struct Scope
{
    enum Kind { Process, Printer, Filament } kind = Process;
    int filament = 0;
};

Scope parse_scope(const std::string &scope, size_t filament_count)
{
    Scope s;
    if (scope == "process") {
        s.kind = Scope::Process;
    } else if (scope == "printer") {
        s.kind = Scope::Printer;
    } else if (boost::starts_with(scope, "filament:")) {
        s.kind = Scope::Filament;
        try {
            s.filament = std::stoi(scope.substr(9));
        } catch (...) {
            throw Error("Invalid settings scope: " + scope);
        }
        if (s.filament < 0 || size_t(s.filament) >= filament_count)
            throw Error("Invalid filament index in scope: " + scope);
    } else {
        throw Error("Invalid settings scope: " + scope);
    }
    return s;
}

NozzleVolumeType nozzle_volume_type_of(const DynamicPrintConfig &project, int extruder /* 1-based */)
{
    auto *opt = dynamic_cast<const ConfigOptionEnumsGeneric *>(project.option("nozzle_volume_type"));
    if (opt != nullptr && extruder >= 1 && size_t(extruder) <= opt->values.size())
        return NozzleVolumeType(opt->values[extruder - 1]);
    return nvtStandard;
}

double first_nozzle_diameter(const DynamicPrintConfig &printer)
{
    const auto *opt = printer.option<ConfigOptionFloatsNullable>("nozzle_diameter");
    return (opt != nullptr && !opt->values.empty()) ? opt->values.front() : 0.4;
}

// Number of hotends that every extruder of a printer profile can hold ready (more than one: a nozzle rack).
std::vector<int> nozzle_slots_of(const DynamicPrintConfig &printer)
{
    const auto  *diameters = printer.option<ConfigOptionFloatsNullable>("nozzle_diameter");
    const auto  *slots     = printer.option<ConfigOptionIntsNullable>("extruder_max_nozzle_count");
    const size_t extruders = diameters != nullptr ? std::max<size_t>(1, diameters->values.size()) : 1;
    std::vector<int> out(extruders, 1);
    for (size_t e = 0; e < extruders; ++e)
        if (slots != nullptr && e < slots->values.size() && !slots->is_nil(e) && slots->values[e] > 0)
            out[e] = slots->values[e];
    return out;
}

// Process settings that are bound to the size of the nozzle. They are not taken along to another nozzle size.
bool bound_to_nozzle_size(const std::string &key)
{
    return key == "layer_height" || key == "initial_layer_print_height" || boost::ends_with(key, "line_width");
}

// Drops the settings of an object, part or height range that are bound to the size of the nozzle.
void drop_nozzle_bound(ModelConfig &config, const std::string &keep = std::string())
{
    for (const std::string &key : config.keys())
        if (key != keep && bound_to_nozzle_size(key))
            config.erase(key);
}

// The kinds of hotend ("Direct Drive Standard", ...) that a filament preset has settings for.
std::vector<std::string> extruder_variants_of(const Preset &filament)
{
    if (const auto *opt = filament.config.option<ConfigOptionStrings>("filament_extruder_variant"); opt != nullptr && !opt->values.empty())
        return opt->values;
    return {"Direct Drive Standard"};
}

std::string nozzle_kind_name(NozzleVolumeType type)
{
    const auto &names = ConfigOptionEnum<NozzleVolumeType>::get_enum_names();
    return int(type) >= 0 && size_t(type) < names.size() ? names[size_t(type)] : std::string("Standard");
}

// One hotend less in a rack: it goes from the kind that there are most of; of two kinds with as many, the
// standard one stays.
void remove_one_hotend(std::map<NozzleVolumeType, int> &counts)
{
    std::optional<NozzleVolumeType> pick;
    int                             most = 0;
    for (const auto &[type, count] : counts)
        if (count > most || (count == most && count > 0 && pick == nvtStandard)) {
            most = count;
            pick = type;
        }
    if (pick && --counts[*pick] <= 0)
        counts.erase(*pick);
}

// What makes a filament preset the same material on another printer.
struct FilamentIdentity
{
    std::string alias, type, vendor, id;
};

FilamentIdentity filament_identity(const PresetCollection &filaments, const std::string &name)
{
    FilamentIdentity out;
    const Preset    *preset = filaments.find_preset(name, false);
    if (preset == nullptr)
        return out;
    out.alias = preset->alias.empty() ? strip_vendor_suffix(preset->name) : preset->alias;
    out.id    = preset->filament_id;
    if (const auto *opt = preset->config.option<ConfigOptionStrings>("filament_type"); opt != nullptr && !opt->values.empty())
        out.type = opt->values.front();
    if (const auto *opt = preset->config.option<ConfigOptionStrings>("filament_vendor"); opt != nullptr && !opt->values.empty())
        out.vendor = opt->values.front();
    return out;
}

// The nozzle of the new printer that takes over the filaments of a nozzle of the previous printer: the main nozzle
// stays the main nozzle, a second nozzle stays the second one.
int carried_extruder(int old_extruder, int old_main, int old_count, int new_main, int new_count)
{
    if (new_count <= 1)
        return 1;
    if (old_count <= 1 || old_extruder == old_main)
        return new_main;
    const int same = std::clamp(old_extruder, 1, new_count);
    return same != new_main ? same : (new_main == 1 ? 2 : 1);
}

// "Bambu Lab H2D Pro" -> "H2", "Bambu Lab A1 mini" -> "A1": the generation that a model belongs to.
std::string series_of(const std::string &model_name)
{
    std::string name = model_name;
    if (boost::starts_with(name, "Bambu Lab "))
        name = name.substr(10);
    if (name.size() >= 2 && std::isupper(static_cast<unsigned char>(name[0])) && std::isdigit(static_cast<unsigned char>(name[1])))
        return name.substr(0, 2);
    return name.substr(0, name.find(' '));
}

ExtruderType extruder_type_of(const DynamicPrintConfig &printer, int extruder /* 1-based */)
{
    auto *opt = dynamic_cast<const ConfigOptionEnumsGeneric *>(printer.option("extruder_type"));
    if (opt != nullptr && extruder >= 1 && size_t(extruder) <= opt->values.size())
        return ExtruderType(opt->values[extruder - 1]);
    return etDirectDrive;
}

// Port of get_min_flush_volumes() from Bambu Studio's GUI: the purge volume that is always
// needed on a nozzle, per source filament.
std::vector<int> min_flush_volumes(const DynamicPrintConfig &full_config, size_t nozzle_id)
{
    std::vector<int> out;
    const auto      *nozzle_volume_opt = full_config.option<ConfigOptionFloatsNullable>("nozzle_volume");
    const int        nozzle_volume     = nozzle_volume_opt ? int(nozzle_volume_opt->get_at(nozzle_id)) : 0;

    const auto *level_opt     = full_config.option<ConfigOptionInt>("enable_long_retraction_when_cut");
    const int   machine_level = level_opt ? level_opt->value : 0;
    bool        machine_activated = false;
    if (const auto *o = full_config.option<ConfigOptionBoolsNullable>("long_retractions_when_cut"))
        machine_activated = nozzle_id < o->values.size() && o->values[nozzle_id] == 1;

    const std::vector<double> &diameters = full_config.option<ConfigOptionFloats>("filament_diameter")->values;
    const size_t               count     = diameters.size();
    std::vector<double>        filament_distance(count, 18.), printer_distance(count, 18.);
    std::vector<unsigned char> filament_flags(count, 0);
    if (const auto *o = full_config.option<ConfigOptionFloatsNullable>("filament_retraction_distances_when_cut"))
        filament_distance = o->values;
    if (const auto *o = full_config.option<ConfigOptionFloatsNullable>("retraction_distances_when_cut"))
        printer_distance = o->values;
    if (const auto *o = full_config.option<ConfigOptionBoolsNullable>("filament_long_retractions_when_cut"))
        filament_flags = o->values;

    auto value_or = [](const auto &values, size_t i, auto fallback) { return i < values.size() ? values[i] : fallback; };
    const double printer_retract = value_or(printer_distance, nozzle_id, 18.0);

    for (size_t idx = 0; idx < count; ++idx) {
        int extra_flush    = nozzle_volume;
        int retract_length = (machine_level && machine_activated) ? int(printer_retract) : 0;

        const unsigned char filament_activated = value_or(filament_flags, idx, static_cast<unsigned char>(0));
        const double        filament_retract   = value_or(filament_distance, idx, 18.0);
        if (filament_activated == 0)
            retract_length = 0;
        else if (filament_activated == 1 && machine_level == LongRectrationLevel::EnableFilament) {
            if (!std::isnan(filament_retract))
                retract_length = int(filament_retract);
            else
                retract_length = int(printer_retract);
        }
        const double d = diameters[idx];
        extra_flush -= int(PI * d * d / 4 * retract_length);
        out.emplace_back(extra_flush);
    }
    return out;
}

} // namespace

// ---------------------------------------------------------------------------------------
// life cycle
// ---------------------------------------------------------------------------------------

Engine::Engine() : p(new Impl()) {}
Engine::~Engine() = default;

const char *Engine::engine_version() { return SLIC3R_VERSION; }

bool Engine::initialized() const { return p->initialized; }

void Engine::Impl::require_init() const
{
    if (!initialized)
        throw Error("Engine is not initialized");
}

void Engine::set_language(const std::string &language)
{
    p->require_init();
    load_translations(p->resources_dir, language);
}

std::string Engine::localize(const std::string &text) const { return text.empty() ? text : translate(text); }

void Engine::initialize(const InitOptions &options)
{
    if (p->initialized)
        return;

    // absolute: the link below would otherwise be read relative to the place it lies in
    const fs::path resources = fs::absolute(fs::path(options.resources_dir));
    const fs::path data      = fs::absolute(fs::path(options.data_dir));
    if (!fs::exists(resources / "profiles" / "BBL.json"))
        throw Error("Printer profiles not found in " + resources.string());

    boost::system::error_code ec;
    fs::create_directories(data, ec);
    const fs::path tmp = data / "tmp";
    fs::remove_all(tmp, ec);
    fs::create_directories(tmp, ec);
    if (!fs::is_directory(tmp))
        throw Error("Cannot create working directory " + tmp.string());

    p->resources_dir = resources.string();
    p->data_dir      = data.string();
    p->tmp_dir       = tmp.string();

    set_resources_dir(p->resources_dir);
    set_var_dir((resources / "images").string());
    set_local_dir((resources / "i18n").string());
    set_sys_shapes_dir((resources / "shapes").string());
    set_data_dir(p->data_dir);
    set_temporary_dir(p->tmp_dir);
    install_log_sink();
    set_logging_level(unsigned(std::clamp(options.log_level, 0, 5)));
    load_translations(p->resources_dir, options.language);

    if (options.threads > 0)
        p->tbb_threads = std::make_unique<tbb::global_control>(tbb::global_control::max_allowed_parallelism, size_t(options.threads));
    // The slicer recurses deeply in a few places (tree supports, polygon offsetting).
    p->tbb_stack = std::make_unique<tbb::global_control>(tbb::global_control::thread_stack_size, size_t(8) * 1024 * 1024);

    // The engine looks for the system presets in <data_dir>/system. They are shipped read-only
    // with the app, so a link is enough.
    const fs::path system_dir = data / "system";
    if (fs::is_symlink(system_dir))
        fs::remove(system_dir, ec);
    else if (fs::exists(system_dir))
        fs::remove_all(system_dir, ec);
    fs::create_directory_symlink(resources / "profiles", system_dir, ec);
    if (ec) {
        // Storage that knows no links: a copy serves as well. Like the link, it is renewed at every start.
        boost::system::error_code copy_ec;
        fs::copy(resources / "profiles", system_dir, fs::copy_options::recursive, copy_ec);
        if (copy_ec)
            throw Error("Cannot provide the printer profiles in " + system_dir.string() + ": " + ec.message() + " / " + copy_ec.message());
    }

    try {
        p->bundle = std::make_unique<PresetBundle>();
        p->bundle->setup_directories();

        // Enable every printer model / nozzle variant that is shipped with the app.
        {
            PresetBundle probe;
            probe.load_system_models_from_json(ForwardCompatibilitySubstitutionRule::EnableSilent);
            for (const auto &vendor : probe.vendors)
                for (const auto &model : vendor.second.models)
                    for (const auto &variant : model.variants) {
                        p->app_config.set_variant(vendor.first, model.id, variant.name, true);
                        p->app_config.set_variant(vendor.first, model.name, variant.name, true);
                    }
        }

        // Bambu Studio's start-up code records its version here; the preset loader relies on it.
        p->app_config.set("version", SLIC3R_VERSION);

        PresetBundle::PresetPreferences preferences;
        preferences.printer_model_id = "Bambu Lab H2D";
        preferences.printer_variant  = "0.4";
        auto result = p->bundle->load_presets(p->app_config, ForwardCompatibilitySubstitutionRule::EnableSilent, preferences);
        if (!result.second.empty())
            BOOST_LOG_TRIVIAL(warning) << "Preset loading reported: " << result.second;
    } catch (const std::exception &e) {
        p->bundle.reset();
        throw Error(std::string("Loading the printer profiles failed: ") + e.what());
    }

    PresetBundle &bundle = *p->bundle;
    // The engine keeps the models of a vendor in no particular order; the list of the profiles has one.
    p->model_order.clear();
    for (const auto &vendor : bundle.vendors) {
        try {
            std::ifstream in((resources / "profiles" / (vendor.first + ".json")).string());
            const json    index = json::parse(in);
            for (const json &entry : index.at("machine_model_list"))
                p->model_order.push_back(entry.value("name", std::string()));
        } catch (const std::exception &e) {
            BOOST_LOG_TRIVIAL(warning) << "Cannot read the list of printer models of " << vendor.first << ": " << e.what();
        }
    }
    // What printers of each model call themselves, besides the id of the profiles (bundle-resources.py).
    p->model_ids.clear();
    p->serial_prefixes.clear();
    if (const fs::path ids = resources / "printer_ids.json"; fs::exists(ids)) {
        try {
            std::ifstream in(ids.string());
            const json    table = json::parse(in);
            for (const auto &[model, entry] : table.items()) {
                p->model_ids[model]       = entry.value("model_ids", std::vector<std::string>());
                p->serial_prefixes[model] = entry.value("serial_prefixes", std::vector<std::string>());
            }
        } catch (const std::exception &e) {
            BOOST_LOG_TRIVIAL(warning) << "Cannot read " << ids.string() << ": " << e.what();
        }
    }

    // All system filaments can be chosen, not only the handful Bambu Studio pre-selects.
    for (Preset &filament : bundle.filaments)
        if (filament.is_system) {
            filament.is_visible = true;
            p->app_config.set(AppConfig::SECTION_FILAMENTS, filament.name, "true");
        }

    std::string printer_name;
    for (const Preset &printer : bundle.printers)
        if (printer.is_system && printer.is_visible) {
            if (printer.name == DEFAULT_PRINTER) {
                printer_name = printer.name;
                break;
            }
            if (printer_name.empty())
                printer_name = printer.name;
        }
    if (printer_name.empty()) {
        p->bundle.reset();
        throw Error("No printer profiles available");
    }

    p->initialized = true;
    try {
        bundle.printers.select_preset_by_name(printer_name, true, true);
        p->after_printer_change();
        // Start with the process and filament that Bambu Studio suggests for the printer.
        const std::string default_process = p->printer_config().opt_string("default_print_profile");
        if (const Preset *preset = bundle.prints.find_preset(default_process, false); preset != nullptr && preset->is_compatible)
            bundle.prints.select_preset_by_name(default_process, true, true);
        bundle.set_num_filaments(1);
        bundle.set_filament_preset(0, p->default_filament_name());
        p->project_config().option<ConfigOptionStrings>("filament_colour")->values       = {PALETTE[0]};
        p->project_config().option<ConfigOptionStrings>("filament_multi_colour")->values = {PALETTE[0]};
        p->filament_overrides.assign(1, {});
        p->sync_filament_selection();
        // Single filament prints use the main nozzle unless the user chooses otherwise.
        int master = 1;
        if (const auto *opt = p->printer_config().option<ConfigOptionInt>("master_extruder_id"))
            master = std::clamp(opt->value, 1, std::max(1, p->extruder_count()));
        p->project_config().option<ConfigOptionInts>("filament_map")->values = {master};
        // The app always tells the slicer which nozzle prints which filament.
        p->project_config().option<ConfigOptionEnum<FilamentMapMode>>("filament_map_mode", true)->value = fmmManual;
        p->recalc_flush_volumes();
    } catch (const std::exception &e) {
        p->initialized = false;
        p->bundle.reset();
        throw Error(std::string("Preparing the printer profile failed: ") + e.what());
    }
}

// ---------------------------------------------------------------------------------------
// preset selection
// ---------------------------------------------------------------------------------------

std::vector<int> Engine::Impl::filament_map() const
{
    const size_t     n         = filament_count();
    const int        extruders = std::max(1, extruder_count());
    std::vector<int> maps      = project_config().option<ConfigOptionInts>("filament_map")->values;
    maps.resize(n, 1);
    for (int &m : maps)
        m = std::clamp(m, 1, extruders);
    return maps;
}

bool Engine::Impl::has_nozzle_rack() const
{
    const NozzleInventory &inventory = bundle->nozzle_inventory;
    for (int extruder = 0; extruder < inventory.extruder_count(); ++extruder)
        if (inventory.slots(extruder).size() > 1)
            return true;
    return false;
}

std::vector<int> Engine::Impl::filament_volume_types() const
{
    const NozzleInventory &inventory = bundle->nozzle_inventory;
    const std::vector<int> maps      = filament_map();
    std::vector<int>       out;
    out.reserve(maps.size());
    for (size_t i = 0; i < maps.size(); ++i) {
        NozzleVolumeType type = inventory.volume_type(maps[i] - 1);
        if (type == nvtHybrid) {
            // A rack with hotends of several kinds: one that the filament can go through (a 2.85 mm filament only
            // through the hotend made for it, and no other filament through that one), a standard one if possible,
            // else the kind that there is most of. The slicer holds the filament to that kind.
            const std::map<NozzleVolumeType, int> counts = inventory.counts(maps[i] - 1);
            const Preset *preset   = i < bundle->filament_presets.size() ? bundle->filaments.find_preset(bundle->filament_presets[i], false) : nullptr;
            const auto    variants = preset != nullptr ? extruder_variants_of(*preset) : std::vector<std::string>{"Direct Drive Standard"};
            const bool    complete = preset != nullptr && bundle->filaments.is_bbl_brand_filament(*preset);
            auto pick = [&](bool suitable_only) {
                std::optional<NozzleVolumeType> best;
                int                             most = 0;
                for (const auto &[kind, count] : counts) {
                    if (count <= 0 || kind == nvtHybrid || (suitable_only && !is_nozzle_printable_for_filament(kind, variants, complete)))
                        continue;
                    if (kind == nvtStandard)
                        return std::optional<NozzleVolumeType>(kind);
                    if (count > most) {
                        most = count;
                        best = kind;
                    }
                }
                return best;
            };
            // (with no suitable kind check_filament_nozzles() stops the slice)
            type = pick(true).value_or(pick(false).value_or(nvtStandard));
        }
        out.push_back(int(type));
    }
    return out;
}

void Engine::Impl::check_filament_nozzles(int plate) const
{
    const std::set<int> used = used_filaments(plate);
    if (used.empty())
        return;
    const std::vector<int> maps      = filament_map();
    const std::vector<int> kinds     = filament_volume_types();
    const int              extruders = extruder_count();
    auto fail = [](const std::string &nozzle, const std::string &filament) {
        std::string text = translate("The %s nozzle can not print %s.");
        try {
            text = (boost::format(text) % nozzle % filament).str();
        } catch (const std::exception &) {
            text = "The " + nozzle + " nozzle can not print " + filament + ".";
        }
        throw Error(text, "validation");
    };
    for (int id : used) {
        const size_t i = size_t(id) - 1;
        if (i >= bundle->filament_presets.size() || i >= maps.size() || i >= kinds.size())
            continue;
        const Preset *preset = bundle->filaments.find_preset(bundle->filament_presets[i], false);
        if (preset == nullptr)
            continue;
        const std::string name = preset->alias.empty() ? strip_vendor_suffix(preset->name) : preset->alias;
        // Some materials may only go through one nozzle of two (bit 0: first nozzle, bit 1: second one). The nozzle
        // is named as Bambu Studio names it for the printer.
        if (extruders > 1)
            if (const auto *opt = preset->config.option<ConfigOptionInts>("filament_printable"); opt != nullptr && !opt->values.empty() &&
                                                                                                    ((opt->values.front() >> (maps[i] - 1)) & 1) == 0)
                fail(translate(nozzle_names()[maps[i] == 1 ? 0 : 1]), name);
        // The material needs settings for the kind of hotend that prints it.
        const NozzleVolumeType kind = NozzleVolumeType(kinds[i]);
        if (!is_nozzle_printable_for_filament(kind, extruder_variants_of(*preset), bundle->filaments.is_bbl_brand_filament(*preset)))
            fail(translate(nozzle_kind_name(kind)), name);
    }
}

std::string Engine::Impl::default_filament_name() const
{
    // Preferred: the first default filament profile of the printer, if compatible.
    if (const auto *opt = printer_config().option<ConfigOptionStrings>("default_filament_profile"))
        for (const std::string &name : opt->values)
            if (const Preset *preset = bundle->filaments.find_preset(name, false); preset != nullptr && preset->is_compatible)
                return preset->name;
    for (const Preset &preset : bundle->filaments)
        if (preset.is_system && preset.is_compatible)
            return preset.name;
    return bundle->filaments.first_visible().name;
}

std::string Engine::Impl::default_filament_color(size_t index) const { return PALETTE[index % (sizeof(PALETTE) / sizeof(PALETTE[0]))]; }

void Engine::Impl::sync_filament_selection()
{
    // With a single filament the engine reads the filament settings from the "edited" preset
    // of the collection, so the collection has to follow the first project filament.
    if (!bundle->filament_presets.empty())
        bundle->filaments.select_preset_by_name(bundle->filament_presets.front(), true, true);
    const size_t n = filament_count();
    filament_overrides.resize(n);
    auto &maps = project_config().option<ConfigOptionInts>("filament_map")->values;
    maps.resize(n, 1);
    const int extruders = std::max(1, extruder_count());
    for (int &m : maps)
        m = std::clamp(m, 1, extruders);
}

void Engine::Impl::fit_nozzle_rack()
{
    if (!has_nozzle_rack())
        return;
    // The engine lets a rack keep the hotends that were put into it when the nozzle size of the printer changes,
    // and then finds none to print with; it also keeps one kind for a single nozzle of such a printer across all
    // sizes. Here a printer has one nozzle size at a time: a rack holds hotends of that size, as many and of the
    // kinds that the user chose, and a single nozzle has the kind that the user chose for this size, or else the
    // printer's default, as on printers without a rack.
    NozzleInventory  &inventory = bundle->nozzle_inventory;
    const std::string diameter  = format_diameter_to_str(string_to_double_decimal_point(printer_config().opt_string("printer_variant")));
    RackChoice       &choice    = rack_choices[printer_config().opt_string("printer_model")];
    for (int extruder = 0; extruder < inventory.extruder_count(); ++extruder) {
        const ExtruderSlots &current = inventory.slots(extruder);
        ExtruderSlots        slots;
        if (current.size() > 1) {
            if (auto kind = choice.rack_kind.find(extruder); kind != choice.rack_kind.end() && !nozzle_variant_exists(diameter, kind->second))
                kind->second = nvtStandard; // not made in this size: the rack holds standard hotends now, and keeps them
            std::map<NozzleVolumeType, int> counts = chosen_rack(extruder);
            // First every hotend into a slot that the printer profile has for its kind (the TPU285 hotend of the H3C
            // has its own place), then the others into the free slots from the front.
            const std::vector<NozzleVolumeType> defaults = default_slot_kinds(extruder);
            slots.resize(defaults.size());
            for (size_t slot = 0; slot < defaults.size(); ++slot)
                if (auto it = counts.find(defaults[slot]); it != counts.end() && it->second > 0) {
                    slots[slot] = {diameter, defaults[slot], NozzleSlotStatus::Normal};
                    --it->second;
                }
            size_t next = 0;
            for (auto &[kind, count] : counts)
                for (; count > 0; --count) {
                    while (next < slots.size() && !slots[next].empty())
                        ++next;
                    if (next == slots.size())
                        break;
                    slots[next] = {diameter, kind, NozzleSlotStatus::Normal};
                }
        } else {
            const auto       chosen = choice.single_kind.find({diameter, extruder});
            NozzleVolumeType kind   = chosen != choice.single_kind.end() ? chosen->second : get_default_nozzle_volume_type(printer_config(), extruder, 0);
            if (!nozzle_variant_exists(diameter, kind))
                kind = nvtStandard;
            slots.push_back({diameter, kind, NozzleSlotStatus::Normal});
        }
        // Only a change is written: what the profile gives by itself stays the profile's.
        bool same = slots.size() == current.size();
        for (size_t i = 0; same && i < slots.size(); ++i)
            same = slots[i].empty() ? current[i].empty() :
                                      !current[i].empty() && slots[i].diameter == current[i].diameter && slots[i].volume_type == current[i].volume_type;
        if (!same)
            inventory.user_set_slots(extruder, std::move(slots));
    }
}

std::vector<NozzleVolumeType> Engine::Impl::offered_nozzle_kinds(int extruder) const
{
    // The profile lists the kinds that it has parameters for, not the hotends that can be fitted: a 0.2 mm profile
    // has a high flow variant although no such nozzle is made. Bambu Studio's menus leave these combinations out
    // (nozzle_variant_exists()), and a slot that holds one is set to the standard kind without a word.
    std::vector<NozzleVolumeType> kinds;
    const auto                   *ids      = printer_config().option<ConfigOptionInts>("printer_extruder_id");
    const auto                   *variants = printer_config().option<ConfigOptionStrings>("printer_extruder_variant");
    if (ids == nullptr || variants == nullptr)
        return kinds;
    const std::string diameter = format_diameter_to_str(string_to_double_decimal_point(printer_config().opt_string("printer_variant")));
    for (size_t i = 0; i < ids->values.size() && i < variants->values.size(); ++i) {
        if (ids->values[i] != extruder)
            continue;
        const NozzleVolumeType kind = convert_to_nvt_type(variants->values[i]);
        if (nozzle_variant_exists(diameter, kind) && std::find(kinds.begin(), kinds.end(), kind) == kinds.end())
            kinds.push_back(kind);
    }
    return kinds;
}

std::vector<NozzleVolumeType> Engine::Impl::default_slot_kinds(int extruder) const
{
    std::vector<NozzleVolumeType> kinds;
    const size_t slots = std::max<size_t>(1, bundle->nozzle_inventory.slots(extruder).size());
    for (size_t slot = 0; slot < slots; ++slot)
        kinds.push_back(get_default_nozzle_volume_type(printer_config(), extruder, int(slot)));
    return kinds;
}

std::map<NozzleVolumeType, int> Engine::Impl::chosen_rack(int extruder) const
{
    const std::string                   diameter = format_diameter_to_str(string_to_double_decimal_point(printer_config().opt_string("printer_variant")));
    const std::vector<NozzleVolumeType> defaults = default_slot_kinds(extruder);
    const int                           slots    = int(defaults.size());
    auto made = [&diameter](NozzleVolumeType kind) { return nozzle_variant_exists(diameter, kind) ? kind : nvtStandard; };
    // the full rack: all of the kind that the user chose, or else as the printer comes
    std::map<NozzleVolumeType, int> full;
    int                             count  = slots;
    const auto                      choice = rack_choices.find(printer_config().opt_string("printer_model"));
    if (choice != rack_choices.end()) {
        if (const auto kind = choice->second.rack_kind.find(extruder); kind != choice->second.rack_kind.end())
            full[made(kind->second)] = slots;
        if (const auto number = choice->second.rack_count.find(extruder); number != choice->second.rack_count.end())
            count = std::clamp(number->second, 1, slots);
    }
    if (full.empty())
        for (NozzleVolumeType kind : defaults)
            ++full[made(kind)];
    // fewer hotends at hand: those of the kind that there are most of go first, so a single special one stays
    std::map<NozzleVolumeType, int> counts = full;
    for (int total = slots; total > count; --total)
        remove_one_hotend(counts);
    return counts;
}

void Engine::Impl::after_printer_change()
{
    bundle->update_compatible(PresetSelectCompatibleType::Always);
    bundle->on_extruders_count_changed(bundle->get_printer_extruder_count(), true);
    fit_nozzle_rack();
    sync_filament_selection();

    // Bed type: keep the current one if the printer supports it, otherwise use the printer's default.
    const Preset &printer = bundle->printers.get_edited_preset();
    if (const VendorProfile::PrinterModel *pm = PresetUtils::system_printer_model(printer)) {
        auto       *bed_opt = project_config().option<ConfigOptionEnum<BedType>>("curr_bed_type", true);
        std::string current = bed_opt->serialize();
        const bool  unsupported = !bed_type_supported(pm, current);
        if ((unsupported || bed_opt->value == btDefault) && !pm->default_bed_type.empty()) {
            try {
                bed_opt->deserialize(pm->default_bed_type, false);
            } catch (const std::exception &) {
            }
        }
    }
    if (filament_count() > 0)
        recalc_flush_volumes();
    fit_clumping_check();
    update_volume_state();
    place_wipe_tower();
}

bool Engine::Impl::has_clumping_area() const
{
    const auto *area = printer_config().option<ConfigOptionPoints>("wrapping_exclude_area");
    return area != nullptr && area->values.size() > 2;
}

bool Engine::Impl::fit_clumping_check()
{
    // Bambu Studio switches the clumping detection off on printers that do not support it (ConfigManipulation::
    // update_print_fff_config()); the slicer would act on it all the same (a prime tower with its own rules, no
    // printing by object). Those printers are the ones whose profiles have no area for it.
    if (has_clumping_area())
        return false;
    auto *opt = process_config().option<ConfigOptionBool>("enable_wrapping_detection");
    if (opt == nullptr || !opt->value)
        return false;
    opt->value = false;
    return true;
}

void Engine::Impl::ensure_filament_count(size_t count)
{
    const size_t old_count = filament_count();
    if (count <= old_count)
        return;
    bundle->set_num_filaments(unsigned(count));
    auto &colors       = project_config().option<ConfigOptionStrings>("filament_colour")->values;
    auto &multi_colors = project_config().option<ConfigOptionStrings>("filament_multi_colour")->values;
    auto &color_types  = project_config().option<ConfigOptionStrings>("filament_colour_type")->values;
    auto &maps         = project_config().option<ConfigOptionInts>("filament_map")->values;
    colors.resize(count);
    multi_colors.resize(count);
    color_types.resize(count, "1");
    maps.resize(count, 1);
    const int inherit_extruder = old_count > 0 ? maps[old_count - 1] : 1;
    for (size_t i = old_count; i < count; ++i) {
        colors[i]       = default_filament_color(i);
        multi_colors[i] = colors[i];
        color_types[i]  = "1";
        maps[i]         = inherit_extruder;
    }
    sync_filament_selection();
    recalc_flush_volumes();
    place_wipe_tower();
}

void Engine::Impl::recalc_flush_volumes()
{
    const size_t n = filament_count();
    if (n == 0)
        return;
    bundle->update_multi_material_filament_presets();
    const size_t nozzles = size_t(std::max(1, extruder_count()));
    auto        &matrix  = project_config().option<ConfigOptionFloats>("flush_volumes_matrix")->values;
    if (matrix.size() != n * n * nozzles)
        matrix.assign(n * n * nozzles, 0.);
    if (n < 2)
        return;

    const DynamicPrintConfig        full         = build_flat_config();
    const auto                     *dataset_opt  = full.option<ConfigOptionIntsNullable>("nozzle_flush_dataset");
    const std::vector<std::string> &filament_ids = full.option<ConfigOptionStrings>("filament_ids")->values;
    const std::vector<std::string> &colors       = project_config().option<ConfigOptionStrings>("filament_colour")->values;
    const auto                     *support_opt  = full.option<ConfigOptionBools>("filament_is_support");
    auto is_support = [support_opt](size_t i) { return support_opt != nullptr && i < support_opt->values.size() && support_opt->values[i] != 0; };
    auto filament_id = [&filament_ids](size_t i) { return i < filament_ids.size() ? filament_ids[i] : std::string(); };

    for (size_t nozzle = 0; nozzle < nozzles; ++nozzle) {
        const int              dataset   = (dataset_opt != nullptr && nozzle < dataset_opt->values.size()) ? dataset_opt->values[nozzle] : 0;
        const std::vector<int> min_flush = min_flush_volumes(full, nozzle);
        std::vector<double>    m(n * n, 0.);
        for (size_t from = 0; from < n; ++from)
            for (size_t to = 0; to < n; ++to) {
                if (from == to)
                    continue;
                int volume = 0;
                if (is_support(to)) {
                    volume = g_flush_volume_to_support;
                } else {
                    FlushVolCalculator calculator(from < min_flush.size() ? min_flush[from] : 0, g_max_flush_volume, dataset);
                    const auto         a = parse_color(from < colors.size() ? colors[from] : "");
                    const auto         b = parse_color(to < colors.size() ? colors[to] : "");
                    volume = calculator.calc_flush_vol(filament_id(from), filament_id(to), 255, a[0], a[1], a[2], 255, b[0], b[1], b[2]);
                    if (is_support(from))
                        volume = std::max(volume, g_min_flush_volume_from_support);
                }
                m[n * from + to] = volume;
            }
        set_flush_volumes_matrix(matrix, m, nozzle, nozzles);
    }
}

DynamicPrintConfig Engine::Impl::build_print_config() const
{
    DynamicPrintConfig config;
    if (extruder_count() > 1 || has_nozzle_rack()) {
        // Several nozzles: the slicer has to know which one prints which filament, and with which kind of hotend.
        const std::vector<int> maps    = filament_map();
        const std::vector<int> volumes = filament_volume_types();
        config = bundle->full_config(false, maps, volumes);
        // The app always tells the slicer which nozzle prints which filament. The hotends of a rack are
        // distributed by the slicer among the filaments of their extruder.
        config.option<ConfigOptionEnum<FilamentMapMode>>("filament_map_mode", true)->value = fmmManual;
    } else {
        config = bundle->full_config(false);
    }
    apply_filament_overrides(config);
    return config;
}

DynamicPrintConfig Engine::Impl::build_flat_config() const
{
    DynamicPrintConfig config;
    if (extruder_count() > 1 || has_nozzle_rack()) {
        const std::vector<int> maps    = filament_map();
        const std::vector<int> volumes = filament_volume_types();
        config = bundle->full_config(true, maps, volumes);
    } else {
        config = bundle->full_config(true);
    }
    apply_filament_overrides(config);
    return config;
}

void Engine::Impl::apply_filament_overrides(DynamicPrintConfig &config) const
{
    const size_t n = filament_count();
    std::vector<int> self_index;
    if (const auto *opt = config.option<ConfigOptionInts>("filament_self_index"))
        self_index = opt->values;

    for (size_t i = 0; i < filament_overrides.size() && i < n; ++i)
        for (const auto &[key, value] : filament_overrides[i]) {
            ConfigOption *opt = config.option(key);
            if (opt == nullptr)
                continue;
            if (opt->is_scalar()) {
                // Scalar filament options are shared by all filaments: only the first one decides.
                if (i == 0)
                    opt->deserialize(value, false);
                continue;
            }
            auto                         *vec = static_cast<ConfigOptionVectorBase *>(opt);
            std::unique_ptr<ConfigOption> tmp;
            try {
                tmp = parse_single(*opt, key, value);
            } catch (const Error &) {
                continue;
            }
            if (vec->size() == n) {
                vec->set_at(tmp.get(), i, 0);
            } else if (self_index.size() == vec->size()) {
                // one entry per nozzle variant of every filament
                for (size_t k = 0; k < self_index.size(); ++k)
                    if (self_index[k] == int(i) + 1)
                        vec->set_at(tmp.get(), k, 0);
            } else if (n == 1) {
                for (size_t k = 0; k < vec->size(); ++k)
                    vec->set_at(tmp.get(), k, 0);
            }
        }
}

void Engine::select_printer(const std::string &preset_name)
{
    p->require_init();
    PresetBundle &bundle = *p->bundle;
    const Preset *preset = bundle.printers.find_preset(preset_name, false);
    if (preset == nullptr || preset->is_default)
        throw Error("Unknown printer profile: " + preset_name);
    if (bundle.printers.get_selected_preset_name() == preset->name)
        return;
    p->change_printer(preset->name);
}

void Engine::Impl::change_printer(const std::string &preset_name)
{
    PresetBundle &bundle = *this->bundle;

    // What the project consists of on the printer that is left.
    const int              old_count  = std::max(1, extruder_count());
    const int              old_main   = main_extruder();
    const std::vector<int> old_maps   = filament_map();
    const double           old_nozzle = first_nozzle_diameter(printer_config());
    std::vector<FilamentIdentity> materials;
    for (const std::string &name : bundle.filament_presets)
        materials.push_back(filament_identity(bundle.filaments, name));
    const std::vector<std::map<std::string, std::string>> old_overrides = filament_overrides;
    std::vector<std::pair<std::string, std::string>>      process_changes;
    {
        const DynamicPrintConfig &edited = process_config();
        for (const std::string &key : edited.diff(bundle.prints.get_selected_preset().config))
            if (const ConfigOption *opt = edited.option(key))
                process_changes.emplace_back(key, serialize_at(*opt, 0));
    }

    // The engine takes the process preset of the same name or else of the same layer height, and resets the
    // settings of the printer itself: those belong to the machine that is left.
    bundle.printers.select_preset_by_name(preset_name, true, true);
    after_printer_change();

    // What was changed in the process stays changed, unless it depends on the size of the nozzle and that is
    // another one now. The same holds for what objects of a project file change for themselves.
    const bool same_nozzle = std::abs(first_nozzle_diameter(printer_config()) - old_nozzle) < 1e-6;
    if (!same_nozzle)
        drop_nozzle_bound_object_settings(model.objects);
    for (const auto &[key, value] : process_changes) {
        if (!same_nozzle && bound_to_nozzle_size(key)) {
            // (the value of the preset, also where the preset itself could stay)
            if (const ConfigOption *opt = bundle.prints.get_selected_preset().config.option(key))
                process_config().set_key_value(key, opt->clone());
            continue;
        }
        try {
            set_setting("process", key, value);
        } catch (const std::exception &e) {
            BOOST_LOG_TRIVIAL(warning) << "Process setting " << key << " not taken along: " << e.what();
        }
    }

    // Every filament becomes the same material of the new printer and stays with its nozzle as far as there is one.
    const int    new_count = std::max(1, extruder_count());
    const int    new_main  = main_extruder();
    const size_t n         = filament_count();
    auto        &maps      = project_config().option<ConfigOptionInts>("filament_map")->values;
    maps.resize(n, new_main);
    filament_overrides.assign(n, {});
    for (size_t i = 0; i < n; ++i) {
        const FilamentIdentity was = i < materials.size() ? materials[i] : FilamentIdentity();
        bundle.set_filament_preset(i, match_filament_preset(was.alias, was.type, was.vendor));
        maps[i] = carried_extruder(i < old_maps.size() ? old_maps[i] : old_main, old_main, old_count, new_main, new_count);
    }
    sync_filament_selection();
    // Changed filament settings belong to a material: they stay where the material stays.
    for (size_t i = 0; i < n && i < old_overrides.size() && i < materials.size(); ++i) {
        const FilamentIdentity now  = filament_identity(bundle.filaments, bundle.filament_presets[i]);
        const bool             same = materials[i].id.empty() ? (!now.alias.empty() && now.alias == materials[i].alias) : now.id == materials[i].id;
        if (!same)
            continue;
        for (const auto &[key, value] : old_overrides[i]) {
            try {
                set_filament_override(i, key, value);
            } catch (const std::exception &e) {
                BOOST_LOG_TRIVIAL(warning) << "Filament setting " << key << " not taken along: " << e.what();
            }
        }
    }
    clamp_object_filaments();
    recalc_flush_volumes();
    place_wipe_tower();
    refit_objects();
    invalidate_slice();
}

void Engine::Impl::drop_nozzle_bound_object_settings(const std::vector<ModelObject *> &objects)
{
    for (ModelObject *obj : objects) {
        drop_nozzle_bound(obj->config);
        for (ModelVolume *volume : obj->volumes)
            drop_nozzle_bound(volume->config);
        // A height range keeps its layer height, as in Bambu Studio: the slice prints it with one that the nozzles
        // can print (see fit_layer_ranges()), and with the old nozzle again as it was.
        for (auto &[range, config] : obj->layer_config_ranges)
            drop_nozzle_bound(config, "layer_height");
    }
}

bool Engine::Impl::fit_layer_ranges(const ModelObject &object, t_layer_config_ranges &ranges, std::vector<RangeChange> *changes) const
{
    const DynamicPrintConfig &printer = printer_config();
    if (ranges.empty() || printer.option("min_layer_height") == nullptr || printer.option("max_layer_height") == nullptr ||
        printer.option("nozzle_diameter") == nullptr)
        return false;
    const int                    extruders = std::max(1, extruder_count());
    const int                    n         = std::max(1, int(filament_count()));
    const std::vector<int>       maps      = filament_map();
    const GlobalFeatureFilaments features  = GlobalFeatureFilaments::from_config(process_config(), size_t(n));
    auto extruder_of = [&](int filament /* 1-based */) {
        const size_t i = size_t(std::clamp(filament, 1, n)) - 1;
        return std::clamp(i < maps.size() ? maps[i] : main_extruder(), 1, extruders);
    };
    std::set<int> object_extruders;
    for (const ModelVolume *volume : object.volumes)
        for (int id : volume->get_extruders(features))
            if (id > 0)
                object_extruders.insert(extruder_of(id));
    // What Bambu Studio gives a new range: the layer height of the object.
    const ConfigOption *object_height = object.config.option("layer_height");
    const double        own_height    = object_height != nullptr ? object_height->getFloat() : process_config().opt_float("layer_height");

    bool changed = false;
    for (auto &[range, config] : ranges) {
        const ConfigOption *height = config.option("layer_height");
        // The layer height that the nozzles of the range can print: as Bambu Studio limits it when a range is
        // edited, and as the slicer limits a variable layer height.
        std::set<int> used = object_extruders;
        if (const ConfigOption *opt = config.option("extruder"); opt != nullptr && opt->getInt() > 0)
            used.insert(extruder_of(opt->getInt()));
        if (used.empty())
            used.insert(main_extruder());
        double lo = 0., hi = std::numeric_limits<double>::max();
        for (int extruder : used) {
            lo = std::max(lo, Slicing::min_layer_height_from_nozzle(printer, extruder));
            hi = std::min(hi, Slicing::max_layer_height_from_nozzle(printer, extruder));
        }
        lo = std::min(lo, hi);
        // (a range without a layer height, which Bambu Studio never writes, would crash the slicer)
        const double from = height != nullptr ? height->getFloat() : own_height;
        const double to   = std::clamp(from, lo, hi);
        if (height != nullptr && !(std::abs(to - from) > 1e-6))
            continue;
        config.set("layer_height", to);
        changed = true;
        if (changes != nullptr && height != nullptr) {
            const auto it = std::find(model.objects.begin(), model.objects.end(), &object);
            changes->push_back({size_t(it - model.objects.begin()), object.name, range.first, range.second, from, to});
        }
    }
    return changed;
}

std::vector<RangeChange> Engine::Impl::range_changes() const
{
    std::vector<RangeChange> changes;
    for (const ModelObject *obj : model.objects) {
        if (obj->layer_config_ranges.empty())
            continue;
        t_layer_config_ranges ranges = obj->layer_config_ranges;
        fit_layer_ranges(*obj, ranges, &changes);
    }
    return changes;
}

void Engine::select_process(const std::string &preset_name)
{
    p->require_init();
    p->select_process(preset_name);
}

void Engine::Impl::select_process(const std::string &preset_name)
{
    const Preset *preset = bundle->prints.find_preset(preset_name, false);
    if (preset == nullptr || preset->is_default)
        throw Error("Unknown process profile: " + preset_name);
    if (!preset->is_compatible)
        throw Error("The process profile does not fit the selected printer: " + preset_name);
    bundle->prints.select_preset_by_name(preset_name, true, true);
    bundle->update_compatible(PresetSelectCompatibleType::Never);
    sync_filament_selection();
    place_wipe_tower();
}

void Engine::set_bed_type(const std::string &bed_type_key)
{
    p->require_init();
    const Preset &printer = p->bundle->printers.get_edited_preset();
    if (!bed_type_supported(PresetUtils::system_printer_model(printer), bed_type_key))
        throw Error("This build plate is not supported by the printer: " + bed_type_key);
    ConfigOptionEnum<BedType> value;
    bool                      ok = false;
    try {
        ok = value.deserialize(bed_type_key, false);
    } catch (const std::exception &) {
    }
    if (!ok || value.value == btDefault)
        throw Error("Unknown build plate type: " + bed_type_key);
    p->project_config().option<ConfigOptionEnum<BedType>>("curr_bed_type", true)->value = value.value;
}

void Engine::set_nozzle_volume_type(int extruder, const std::string &volume_type_key)
{
    p->require_init();
    if (extruder < 1 || extruder > p->extruder_count())
        throw Error("Invalid extruder");
    const t_config_enum_values &names = ConfigOptionEnum<NozzleVolumeType>::get_enum_values();
    auto                        it    = names.find(volume_type_key);
    if (it == names.end())
        throw Error("Unknown nozzle type: " + volume_type_key);
    const NozzleVolumeType type = NozzleVolumeType(it->second);
    NozzleInventory       &inventory = p->bundle->nozzle_inventory;
    const bool             rack      = inventory.slots(extruder - 1).size() > 1;
    // The hotend must be offered by the printer profile for this extruder and be made in the selected nozzle size.
    // "Hybrid" is the printer's own mix of kinds on a rack that comes with hotends of several kinds.
    bool offered = false;
    if (type == nvtHybrid) {
        const std::vector<NozzleVolumeType> defaults = p->default_slot_kinds(extruder - 1);
        offered = rack && std::set<NozzleVolumeType>(defaults.begin(), defaults.end()).size() > 1;
    } else {
        const std::vector<NozzleVolumeType> kinds = p->offered_nozzle_kinds(extruder);
        offered = std::find(kinds.begin(), kinds.end(), type) != kinds.end();
    }
    if (!offered)
        throw Error("The printer profile does not offer this nozzle type: " + volume_type_key);
    const std::string diameter = format_diameter_to_str(string_to_double_decimal_point(p->printer_config().opt_string("printer_variant")));
    const bool        has_rack = p->has_nozzle_rack();
    Impl::RackChoice &choice   = p->rack_choices[p->printer_config().opt_string("printer_model")];
    if (rack) {
        // All hotends of the rack become this kind, as many as there are; or the printer's own mix again.
        if (type == nvtHybrid)
            choice.rack_kind.erase(extruder - 1);
        else
            choice.rack_kind[extruder - 1] = type;
        p->fit_nozzle_rack();
    } else {
        // On a printer with a rack the engine would keep this kind for every nozzle size; it is remembered per size
        // here, as the engine does on printers without a rack.
        if (has_rack)
            choice.single_kind[{diameter, extruder - 1}] = type;
        inventory.user_set_volume_type(extruder - 1, type);
    }
    p->bundle->update_compatible(PresetSelectCompatibleType::Never);
    p->sync_filament_selection();
    p->recalc_flush_volumes();
}

void Engine::set_nozzle_count(int extruder, int count)
{
    p->require_init();
    if (extruder < 1 || extruder > p->extruder_count())
        throw Error("Invalid extruder");
    NozzleInventory &inventory = p->bundle->nozzle_inventory;
    const int        slots     = int(inventory.slots(extruder - 1).size());
    if (slots < 2)
        throw Error("This extruder has no nozzle rack");
    if (count < 1 || count > slots)
        throw Error("Invalid number of nozzles: " + std::to_string(count));
    // The rack keeps its mix of kinds (see chosen_rack()).
    Impl::RackChoice &choice = p->rack_choices[p->printer_config().opt_string("printer_model")];
    if (count == slots)
        choice.rack_count.erase(extruder - 1);
    else
        choice.rack_count[extruder - 1] = count;
    p->fit_nozzle_rack();
    p->bundle->update_compatible(PresetSelectCompatibleType::Never);
    p->sync_filament_selection();
    p->recalc_flush_volumes();
    p->place_wipe_tower();
}

void Engine::set_filaments(const std::string &filaments_json)
{
    p->require_init();
    json arr;
    try {
        arr = json::parse(filaments_json);
    } catch (const std::exception &e) {
        throw Error(std::string("Invalid filament list: ") + e.what());
    }
    p->set_filaments(arr);
}

void Engine::Impl::set_filaments(const json &arr)
{
    if (!arr.is_array() || arr.empty())
        throw Error("At least one filament is required");
    const size_t n = arr.size();
    if (n > size_t(EnforcerBlockerType::ExtruderMax))
        throw Error("Too many filaments");

    struct Entry
    {
        std::string preset, color;
        int         extruder;
    };
    std::vector<Entry> entries;
    const int          extruders = std::max(1, extruder_count());
    for (const json &item : arr) {
        if (!item.is_object())
            throw Error("Invalid filament list");
        Entry e;
        e.preset   = item.value("preset", std::string());
        e.color    = normalize_color(item.value("color", std::string("#00AE42")));
        e.extruder = std::clamp(item.value("extruder", main_extruder()), 1, extruders);
        const Preset *preset = bundle->filaments.find_preset(e.preset, false);
        if (preset == nullptr || preset->is_default)
            throw Error("Unknown filament profile: " + e.preset);
        if (!preset->is_compatible)
            throw Error("The filament profile does not fit the selected printer: " + e.preset);
        e.preset = preset->name;
        entries.push_back(std::move(e));
    }
    refuse_fewer_filaments(n);

    const std::vector<std::string> old_presets = bundle->filament_presets;
    bundle->set_num_filaments(unsigned(n));
    auto &colors       = project_config().option<ConfigOptionStrings>("filament_colour")->values;
    auto &multi_colors = project_config().option<ConfigOptionStrings>("filament_multi_colour")->values;
    auto &color_types  = project_config().option<ConfigOptionStrings>("filament_colour_type")->values;
    auto &maps         = project_config().option<ConfigOptionInts>("filament_map")->values;
    colors.resize(n);
    multi_colors.resize(n);
    color_types.resize(n);
    maps.resize(n);
    filament_overrides.resize(n);
    for (size_t i = 0; i < n; ++i) {
        bundle->set_filament_preset(i, entries[i].preset);
        colors[i]       = entries[i].color;
        multi_colors[i] = entries[i].color;
        color_types[i]  = "1";
        maps[i]         = entries[i].extruder;
        // Overrides belong to a material: drop them when the slot gets another profile.
        if (i >= old_presets.size() || old_presets[i] != entries[i].preset)
            filament_overrides[i].clear();
    }
    sync_filament_selection();
    clamp_object_filaments();
    recalc_flush_volumes();
    place_wipe_tower();
}

// ---------------------------------------------------------------------------------------
// catalogue
// ---------------------------------------------------------------------------------------

json Engine::Impl::printer_models() const
{
    // the presets of every model, smallest nozzle first
    auto nozzle_of = [](const Preset *preset) { return preset->config.opt_string("printer_variant"); };
    std::map<std::string, std::vector<const Preset *>> presets_of;
    for (const Preset &preset : bundle->printers)
        if (preset.is_system && preset.is_visible)
            presets_of[preset.config.opt_string("printer_model")].push_back(&preset);
    for (auto &entry : presets_of)
        std::stable_sort(entry.second.begin(), entry.second.end(), [&nozzle_of](const Preset *a, const Preset *b) {
            return string_to_double_decimal_point(nozzle_of(a)) < string_to_double_decimal_point(nozzle_of(b));
        });

    const ConfigOptionDef *bed_def = print_config_def.get("curr_bed_type");
    std::vector<std::pair<size_t, json>> models; // with their place in the list of the profiles
    for (const auto &vendor : bundle->vendors)
        for (const VendorProfile::PrinterModel &model : vendor.second.models) {
            const auto found = presets_of.find(model.id);
            if (found == presets_of.end() || found->second.empty())
                continue;
            const std::vector<const Preset *> &presets = found->second;
            // What does not depend on the nozzle is read from the preset of the 0.4 mm nozzle, the one that the
            // printers are delivered with.
            const Preset *reference = presets.front();
            for (const Preset *preset : presets)
                if (nozzle_of(preset) == "0.4")
                    reference = preset;
            const DynamicPrintConfig &config = reference->config;

            json item;
            item["name"]     = model.name.empty() ? model.id : model.name;
            item["model_id"] = model.model_id;
            // the ids under which a printer of the model can show up, the one of the profiles first
            json ids = json::array({model.model_id});
            if (const auto known = model_ids.find(model.id); known != model_ids.end())
                for (const std::string &id : known->second)
                    if (std::find(ids.begin(), ids.end(), id) == ids.end())
                        ids.push_back(id);
            item["model_ids"] = std::move(ids);
            const auto prefixes = serial_prefixes.find(model.id);
            item["serial_prefixes"] = prefixes != serial_prefixes.end() ? prefixes->second : std::vector<std::string>();
            item["series"]   = series_of(model.name.empty() ? model.id : model.name);
            json diameters = json::array(), list = json::array();
            for (const Preset *preset : presets) {
                diameters.push_back(nozzle_of(preset));
                list.push_back({{"nozzle", nozzle_of(preset)}, {"name", preset->name}});
            }
            item["nozzle_diameters"] = std::move(diameters);
            item["default_nozzle"]   = nozzle_of(reference);
            item["presets"]          = std::move(list);

            const std::vector<int> slots = nozzle_slots_of(config);
            item["nozzle_count"]         = slots.size();
            item["nozzle_slots"]         = slots;
            int main = 1;
            if (const auto *opt = config.option<ConfigOptionInt>("master_extruder_id"))
                main = std::clamp(opt->value, 1, int(slots.size()));
            item["main_extruder"] = main;
            // what Bambu Studio calls the nozzles of a printer with two (first nozzle first)
            const std::array<std::string, 2> names = nozzle_names_of(model.model_id);
            item["nozzle_names"] = slots.size() == 2 ? json::array({names[0], names[1]}) : json::array();

            json bed;
            if (const auto *area = config.option<ConfigOptionPoints>("printable_area"); area != nullptr && area->values.size() >= 3) {
                const BoundingBoxf box(area->values);
                bed["width"] = box.size().x();
                bed["depth"] = box.size().y();
                bed["min"]   = {box.min.x(), box.min.y()};
            }
            if (const auto *height = config.option<ConfigOptionFloat>("printable_height"))
                bed["height"] = height->value;
            item["bed"] = std::move(bed);
            if (const ConfigOption *opt = config.option("printer_structure"))
                item["structure"] = opt->serialize();

            json beds = json::array();
            if (bed_def != nullptr)
                for (const std::string &key : bed_def->enum_values)
                    if (bed_type_supported(&model, key))
                        beds.push_back(key);
            item["bed_types"]        = std::move(beds);
            item["default_bed_type"] = model.default_bed_type;
            const size_t place = size_t(std::find(model_order.begin(), model_order.end(), model.id) - model_order.begin());
            models.emplace_back(place, std::move(item));
        }
    std::stable_sort(models.begin(), models.end(), [](const auto &a, const auto &b) { return a.first < b.first; });
    json out = json::array();
    for (auto &entry : models)
        out.push_back(std::move(entry.second));
    return out;
}

std::string Engine::printer_models_json() const
{
    p->require_init();
    return p->printer_models().dump();
}

std::string Engine::catalog_json() const
{
    p->require_init();
    const PresetBundle &bundle = *p->bundle;
    json                out;

    const Preset     &printer        = bundle.printers.get_edited_preset();
    const std::string selected_model = printer.config.opt_string("printer_model");
    out["printer"]        = bundle.printers.get_selected_preset_name();
    out["printer_model"]  = selected_model;
    out["process"]        = bundle.prints.get_selected_preset_name();
    out["engine_version"] = SLIC3R_VERSION;
    out["printer_models"] = p->printer_models();

    // The presets of the selected model, one per nozzle size: the list that there was when the resources held a
    // single model, and the choice that an app offers as the nozzle size. The other models are in "printer_models".
    json printers = json::array();
    for (const Preset &preset : bundle.printers) {
        if (!preset.is_system || !preset.is_visible || preset.config.opt_string("printer_model") != selected_model)
            continue;
        json item;
        item["name"]   = preset.name;
        item["model"]  = preset.config.opt_string("printer_model");
        item["nozzle"] = preset.config.opt_string("printer_variant");
        printers.push_back(std::move(item));
    }
    out["printers"] = std::move(printers);

    const std::string default_process = printer.config.opt_string("default_print_profile");
    json              processes       = json::array();
    for (const Preset &preset : bundle.prints) {
        if (!preset.is_system || !preset.is_compatible)
            continue;
        json item;
        item["name"]         = preset.name;
        item["label"]        = strip_vendor_suffix(preset.name);
        item["layer_height"] = preset.config.opt_float("layer_height");
        item["default"]      = preset.name == default_process;
        processes.push_back(std::move(item));
    }
    std::stable_sort(processes.begin(), processes.end(), [](const json &a, const json &b) {
        return a["layer_height"].get<double>() < b["layer_height"].get<double>();
    });
    out["processes"] = std::move(processes);

    json filaments = json::array();
    for (const Preset &preset : bundle.filaments) {
        if (!preset.is_system || !preset.is_compatible)
            continue;
        json item;
        item["name"]  = preset.name;
        item["label"] = preset.alias.empty() ? strip_vendor_suffix(preset.name) : preset.alias;
        item["id"]    = preset.filament_id;
        if (const auto *opt = preset.config.option<ConfigOptionStrings>("filament_type"); opt != nullptr && !opt->values.empty())
            item["type"] = opt->values.front();
        if (const auto *opt = preset.config.option<ConfigOptionStrings>("filament_vendor"); opt != nullptr && !opt->values.empty())
            item["vendor"] = opt->values.front();
        if (const auto *opt = preset.config.option<ConfigOptionBools>("filament_is_support"); opt != nullptr && !opt->values.empty())
            item["support"] = opt->values.front() != 0;
        if (const auto *opt = preset.config.option<ConfigOptionInts>("nozzle_temperature_range_low"); opt != nullptr && !opt->values.empty())
            item["temp_min"] = opt->values.front();
        if (const auto *opt = preset.config.option<ConfigOptionInts>("nozzle_temperature_range_high"); opt != nullptr && !opt->values.empty())
            item["temp_max"] = opt->values.front();
        filaments.push_back(std::move(item));
    }
    std::stable_sort(filaments.begin(), filaments.end(), [](const json &a, const json &b) {
        const std::string va = a.value("vendor", std::string()), vb = b.value("vendor", std::string());
        const bool        ba = va == "Bambu Lab", bb = vb == "Bambu Lab";
        if (ba != bb)
            return ba;
        if (va != vb)
            return va < vb;
        return a["label"].get<std::string>() < b["label"].get<std::string>();
    });
    out["filaments"] = std::move(filaments);

    // build plates
    {
        const ConfigOptionDef                *def = print_config_def.get("curr_bed_type");
        const VendorProfile::PrinterModel    *pm  = PresetUtils::system_printer_model(printer);
        json                                  beds = json::array();
        if (def != nullptr)
            for (size_t i = 0; i < def->enum_values.size(); ++i) {
                const std::string &key = def->enum_values[i];
                if (!bed_type_supported(pm, key))
                    continue;
                json item;
                item["key"]   = key;
                item["label"] = translate(i < def->enum_labels.size() ? def->enum_labels[i] : key);
                beds.push_back(std::move(item));
            }
        out["bed_types"] = std::move(beds);
        if (const auto *opt = p->project_config().option<ConfigOptionEnum<BedType>>("curr_bed_type"))
            out["bed_type"] = opt->serialize();
        if (pm != nullptr)
            out["printer_model_id"] = pm->model_id;
    }

    // extruders and their hotends
    {
        const int   count    = p->extruder_count();
        const auto *diam     = printer.config.option<ConfigOptionFloatsNullable>("nozzle_diameter");
        const auto &names    = ConfigOptionEnum<NozzleVolumeType>::get_enum_names();
        json        extruders = json::array();
        for (int e = 1; e <= count; ++e) {
            json item;
            item["index"] = e;
            if (diam != nullptr && size_t(e) <= diam->values.size())
                item["nozzle_diameter"] = diam->values[e - 1];
            json types = json::array();
            for (NozzleVolumeType kind : p->offered_nozzle_kinds(e))
                if (int(kind) >= 0 && size_t(kind) < names.size())
                    types.push_back(names[int(kind)]);
            if (types.empty())
                types.push_back(names[int(nvtStandard)]);
            const NozzleInventory &inventory = bundle.nozzle_inventory;
            if (inventory.slots(e - 1).size() > 1) {
                // a rack that comes with hotends of several kinds: its own mix can be chosen again
                const std::vector<NozzleVolumeType> defaults = p->default_slot_kinds(e - 1);
                if (std::set<NozzleVolumeType>(defaults.begin(), defaults.end()).size() > 1)
                    types.push_back(names[int(nvtHybrid)]);
            }
            item["nozzle_types"] = std::move(types);
            const int current = int(nozzle_volume_type_of(p->project_config(), e));
            item["nozzle_type"] = (current >= 0 && size_t(current) < names.size()) ? names[current] : names[int(nvtStandard)];
            // hotends that the extruder can hold ready (more than one: a nozzle rack) and that it has at hand
            item["nozzle_slots"] = std::max<size_t>(1, inventory.slots(e - 1).size());
            item["nozzle_count"] = std::max(1, inventory.count(e - 1));
            json kinds = json::object();
            for (const auto &[kind, number] : inventory.counts(e - 1))
                if (number > 0)
                    kinds[nozzle_kind_name(kind)] = number;
            item["nozzle_kinds"] = std::move(kinds);
            extruders.push_back(std::move(item));
        }
        out["extruders"] = std::move(extruders);
        if (const auto *opt = printer.config.option<ConfigOptionInt>("master_extruder_id"))
            out["main_extruder"] = opt->value;
        else
            out["main_extruder"] = 1;
    }

    // project filaments
    {
        const std::vector<int>          maps   = p->filament_map();
        const std::vector<std::string> &colors = p->project_config().option<ConfigOptionStrings>("filament_colour")->values;
        json                            list   = json::array();
        for (size_t i = 0; i < bundle.filament_presets.size(); ++i) {
            json item;
            item["preset"]   = bundle.filament_presets[i];
            item["color"]    = i < colors.size() ? colors[i] : std::string("#00AE42");
            item["extruder"] = i < maps.size() ? maps[i] : 1;
            if (const Preset *preset = bundle.filaments.find_preset(bundle.filament_presets[i], false)) {
                item["label"] = preset->alias.empty() ? strip_vendor_suffix(preset->name) : preset->alias;
                if (const auto *opt = preset->config.option<ConfigOptionStrings>("filament_type"); opt != nullptr && !opt->values.empty())
                    item["type"] = opt->values.front();
                item["id"] = preset->filament_id;
            }
            item["modified"] = i < p->filament_overrides.size() && !p->filament_overrides[i].empty();
            list.push_back(std::move(item));
        }
        out["project_filaments"] = std::move(list);
    }
    out["process_modified"] = bundle.prints.current_is_dirty();
    return out.dump();
}

// ---------------------------------------------------------------------------------------
// settings
// ---------------------------------------------------------------------------------------

namespace {

// Index of the value that applies to the given extruder in a per-variant option vector.
int variant_index(const DynamicPrintConfig &holder, const std::string &id_key, const std::string &variant_key, int extruder_or_zero,
                  ExtruderType extruder_type, NozzleVolumeType volume_type)
{
    return holder.get_index_for_extruder(extruder_or_zero, id_key, extruder_type, volume_type, variant_key);
}

// Index of the value that the settings show of an option of `holder`: for an option with a value per nozzle variant
// the one of the nozzle `extruder` (1-based) with its kind of hotend.
int shown_index(Scope::Kind kind, const DynamicPrintConfig &holder, const std::string &key, const ConfigOption &opt, int extruder,
                ExtruderType extruder_type, NozzleVolumeType volume_type, int extruder_count)
{
    if (opt.is_scalar())
        return 0;
    const size_t size = static_cast<const ConfigOptionVectorBase &>(opt).size();
    if (size <= 1)
        return 0;
    int idx = -1;
    switch (kind) {
    case Scope::Process:
        if (print_options_with_variant.count(key))
            idx = variant_index(holder, "print_extruder_id", "print_extruder_variant", extruder, extruder_type, volume_type);
        break;
    case Scope::Printer:
        if (printer_options_with_variant_1.count(key))
            idx = variant_index(holder, "printer_extruder_id", "printer_extruder_variant", extruder, extruder_type, volume_type);
        else if (printer_options_with_variant_2.count(key))
            idx = variant_index(holder, "printer_extruder_id", "printer_extruder_variant", extruder, extruder_type, volume_type) * 2;
        else if (size == size_t(std::max(1, extruder_count)))
            idx = extruder - 1;
        break;
    case Scope::Filament:
        if (filament_options_with_variant.count(key))
            idx = variant_index(holder, "", "filament_extruder_variant", 0, extruder_type, volume_type);
        break;
    }
    return (idx >= 0 && size_t(idx) < size) ? idx : 0;
}

} // namespace

std::string Engine::describe_settings(const std::string &scope_name, const std::vector<std::string> &keys) const
{
    p->require_init();
    const PresetBundle &bundle = *p->bundle;
    const Scope         scope  = parse_scope(scope_name, p->filament_count());

    const DynamicPrintConfig *current  = nullptr; // values as they are used now
    const DynamicPrintConfig *pristine = nullptr; // values of the unmodified system preset
    const std::map<std::string, std::string> *overrides = nullptr;
    int                                       extruder  = 1; // 1-based extruder that the values are shown for
    const std::vector<int>                    maps      = p->filament_map();

    switch (scope.kind) {
    case Scope::Process:
        current  = &p->process_config();
        pristine = &bundle.prints.get_selected_preset().config;
        extruder = maps.empty() ? 1 : maps.front();
        break;
    case Scope::Printer:
        current  = &p->printer_config();
        pristine = &bundle.printers.get_selected_preset().config;
        extruder = maps.empty() ? 1 : maps.front();
        break;
    case Scope::Filament: {
        const Preset *preset = const_cast<PresetBundle &>(bundle).filaments.find_preset(bundle.filament_presets[scope.filament], false, true);
        if (preset == nullptr)
            throw Error("Filament profile not found");
        current   = &preset->config;
        pristine  = &preset->config;
        overrides = &p->filament_overrides[scope.filament];
        extruder  = size_t(scope.filament) < maps.size() ? maps[scope.filament] : 1;
        break;
    }
    }

    const ExtruderType     extruder_type = extruder_type_of(p->printer_config(), extruder);
    const NozzleVolumeType volume_type   = nozzle_volume_type_of(p->project_config(), extruder);

    auto index_for = [&](const DynamicPrintConfig &holder, const std::string &key, const ConfigOption &opt) -> int {
        return shown_index(scope.kind, holder, key, opt, extruder, extruder_type, volume_type, p->extruder_count());
    };

    json out = json::array();
    for (const std::string &key : keys) {
        const ConfigOptionDef *def = print_config_def.get(key);
        const ConfigOption    *opt = current->option(key);
        if (def == nullptr || opt == nullptr)
            continue;
        json item;
        item["key"]      = key;
        item["label"]    = translate(def->full_label.empty() ? def->label : def->full_label);
        item["tooltip"]  = translate(def->tooltip);
        item["category"] = translate(def->category);
        item["unit"]     = translate(def->sidetext);
        item["type"]     = option_type_name(def->type);
        item["nullable"] = def->nullable;
        // limits are only reported when the engine defines them
        if (key == "filament_max_volumetric_speed")
            item["min"] = MIN_VOLUMETRIC_SPEED; // what set_setting() takes, see check_setting_range()
        else if (has_limit(def->min, INT_MIN))
            item["min"] = def->min;
        if (has_limit(def->max, INT_MAX))
            item["max"] = def->max;
        if (!def->enum_values.empty()) {
            json values = json::array(), labels = json::array();
            for (size_t i = 0; i < def->enum_values.size(); ++i) {
                values.push_back(def->enum_values[i]);
                labels.push_back(translate(i < def->enum_labels.size() ? def->enum_labels[i] : def->enum_values[i]));
            }
            item["enum_values"] = std::move(values);
            item["enum_labels"] = std::move(labels);
        }
        std::string value         = serialize_at(*opt, index_for(*current, key, *opt));
        std::string default_value = value;
        if (const ConfigOption *base = pristine->option(key))
            default_value = serialize_at(*base, index_for(*pristine, key, *base));
        if (overrides != nullptr) {
            auto it = overrides->find(key);
            if (it != overrides->end())
                value = it->second;
        }
        item["value"]    = value;
        item["default"]  = default_value;
        item["modified"] = value != default_value;
        out.push_back(std::move(item));
    }
    return out.dump();
}

void Engine::set_setting(const std::string &scope_name, const std::string &key, const std::string &value)
{
    p->require_init();
    p->set_setting(scope_name, key, value);
}

void Engine::Impl::set_setting(const std::string &scope_name, const std::string &key, const std::string &value)
{
    PresetBundle &bundle = *this->bundle;
    const Scope   scope  = parse_scope(scope_name, filament_count());
    if (print_config_def.get(key) == nullptr)
        throw Error("Unknown setting: " + key);

    if (scope.kind == Scope::Filament) {
        set_filament_override(size_t(scope.filament), key, value);
        if (key == "filament_is_support" || key == "filament_diameter")
            recalc_flush_volumes();
        return;
    }

    DynamicPrintConfig &config = scope.kind == Scope::Process ? process_config() : printer_config();
    ConfigOption       *opt    = config.option(key);
    if (opt == nullptr)
        throw Error(std::string(scope.kind == Scope::Process ? "Not a process setting: " : "Not a printer setting: ") + key);
    std::unique_ptr<ConfigOption> parsed = parse_single(*opt, key, value);
    // The value that describe_settings() shows as the default: that of the profile, for an option with a value per
    // nozzle variant the one of the variant shown. A setting is reset by setting it, so it is always taken.
    const std::vector<int>    maps     = filament_map();
    const int                 extruder = maps.empty() ? 1 : maps.front();
    const DynamicPrintConfig &pristine = (scope.kind == Scope::Process ? bundle.prints.get_selected_preset() : bundle.printers.get_selected_preset()).config;
    const ConfigOption       *base     = pristine.option(key);
    bool                      restore  = false;
    if (base != nullptr && base->type() == opt->type()) {
        const int shown = shown_index(scope.kind, pristine, key, *base, extruder, extruder_type_of(printer_config(), extruder),
                                      nozzle_volume_type_of(project_config(), extruder), extruder_count());
        restore = serialize_at(*parsed, 0) == serialize_at(*base, shown);
    }
    if (!restore)
        check_setting_range(key, value, *parsed);
    if (opt->is_scalar()) {
        opt->set(parsed.get());
    } else if (restore) {
        // Written to all variants, the value of the one shown would give a standard hotend the speeds of a high
        // flow one: every variant gets back the value that the profile has for it.
        opt->set(base);
    } else {
        // The value applies to every nozzle variant of the profile.
        auto *vec = static_cast<ConfigOptionVectorBase *>(opt);
        for (size_t i = 0; i < vec->size(); ++i)
            vec->set_at(parsed.get(), i, 0);
    }
    // (the clumping detection stays off on a printer without it, as in Bambu Studio)
    const bool clumping_off = (key == "enable_wrapping_detection" || key == "wrapping_exclude_area") && fit_clumping_check();
    if (scope.kind == Scope::Process || clumping_off)
        place_wipe_tower();
}

void Engine::Impl::set_filament_override(size_t filament, const std::string &key, const std::string &value)
{
    if (filament >= filament_count() || filament >= filament_overrides.size())
        throw Error("Invalid filament");
    const Preset       *preset = bundle->filaments.find_preset(bundle->filament_presets[filament], false, true);
    const ConfigOption *opt    = preset != nullptr ? preset->config.option(key) : nullptr;
    if (opt == nullptr)
        throw Error("Not a filament setting: " + key);
    const std::unique_ptr<ConfigOption> parsed = parse_single(*opt, key, value); // validates
    // An override equal to the preset value is no override.
    const std::vector<int> maps     = filament_map();
    const int              extruder = filament < maps.size() ? maps[filament] : 1;
    int                    idx      = 0;
    if (!opt->is_scalar() && filament_options_with_variant.count(key))
        idx = std::max(0, preset->config.get_index_for_extruder(0, "", extruder_type_of(printer_config(), extruder),
                                                                nozzle_volume_type_of(project_config(), extruder), "filament_extruder_variant"));
    if (serialize_at(*opt, idx) == value) {
        filament_overrides[filament].erase(key);
    } else {
        check_setting_range(key, value, *parsed);
        filament_overrides[filament][key] = value;
    }
}

void Engine::reset_settings(const std::string &scope_name)
{
    p->require_init();
    const Scope scope = parse_scope(scope_name, p->filament_count());
    switch (scope.kind) {
    case Scope::Process:
        p->bundle->prints.discard_current_changes();
        p->place_wipe_tower();
        break;
    case Scope::Printer:
        p->bundle->printers.discard_current_changes();
        p->after_printer_change();
        break;
    case Scope::Filament:
        p->filament_overrides[scope.filament].clear();
        p->recalc_flush_volumes();
        break;
    }
}

} // namespace slicy
