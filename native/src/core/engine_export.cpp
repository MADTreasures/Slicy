// Engine: print files (.gcode.3mf) with the slices of one or several plates, and what Bambu Studio's reader sees in
// such a file.
#include "engine_impl.hpp"
#include "translations.hpp"

#include <algorithm>
#include <cctype>
#include <cstdio>
#include <deque>
#include <map>

#include <boost/filesystem.hpp>
#include <boost/format.hpp>
#include <boost/nowide/fstream.hpp>

#include <openssl/md5.h>

#include "libslic3r/GCode/ThumbnailData.hpp"
#include "libslic3r/ProjectTask.hpp"
#include "libslic3r/Semver.hpp"
#include "libslic3r/Utils.hpp"
#include "libslic3r/miniz_extension.hpp"

namespace slicy {

using namespace Slic3r;
namespace fs = boost::filesystem;

namespace {

// A print file of one plate holds the prime tower of that plate only, the way the engine has always written it.
void use_tower_of_plate(DynamicPrintConfig &config, int plate)
{
    for (const char *key : {"wipe_tower_x", "wipe_tower_y"})
        if (auto *opt = config.option<ConfigOptionFloats>(key); opt != nullptr && !opt->values.empty())
            opt->values = {opt->values[std::min(size_t(std::max(plate, 0)), opt->values.size() - 1)]};
}

std::string plate_text(const std::string &text, int plate_number)
{
    try {
        return (boost::format(text) % plate_number).str();
    } catch (const std::exception &) {
        return text + " " + std::to_string(plate_number);
    }
}

// The message names the plate already: the slicer starts some of its messages with the plate ("Plate 2: ...", in the
// language of the app, see Print::validate()).
bool names_plate(const std::string &message, int plate_number)
{
    const size_t colon = message.find(':');
    if (colon == std::string::npos || colon > 64)
        return false;
    std::string head = message.substr(0, colon);
    if (head.find('\n') != std::string::npos)
        return false;
    while (!head.empty() && head.back() == ' ')
        head.pop_back();
    const std::string number = std::to_string(plate_number);
    return head.size() > number.size() && head.compare(head.size() - number.size(), number.size(), number) == 0 &&
           !std::isdigit(static_cast<unsigned char>(head[head.size() - number.size() - 1]));
}

// The message of an error of a plate, with the plate in front unless it names it already.
std::string plate_message(int plate, const std::string &message)
{
    if (names_plate(message, plate + 1))
        return message;
    return plate_text(translate("Plate %d"), plate + 1) + ": " + message;
}

// MD5 of an entry of a zip archive, in capitals as Bambu Studio writes it.
std::string entry_md5(mz_zip_archive &archive, int index)
{
    MD5_CTX ctx;
    MD5_Init(&ctx);
    const bool ok = mz_zip_reader_extract_to_callback(
        &archive, mz_uint(index),
        [](void *opaque, mz_uint64, const void *data, size_t size) -> size_t {
            MD5_Update(static_cast<MD5_CTX *>(opaque), data, size);
            return size;
        },
        &ctx, 0);
    if (!ok)
        return std::string();
    unsigned char digest[16];
    MD5_Final(digest, &ctx);
    char text[33];
    for (int i = 0; i < 16; ++i)
        std::snprintf(text + 2 * i, 3, "%02X", unsigned(digest[i]));
    return std::string(text, 32);
}

std::string entry_text(mz_zip_archive &archive, const std::string &name)
{
    const int index = mz_zip_reader_locate_file(&archive, name.c_str(), nullptr, 0);
    if (index < 0)
        return std::string();
    size_t size = 0;
    void  *data = mz_zip_reader_extract_to_heap(&archive, mz_uint(index), &size, 0);
    if (data == nullptr)
        return std::string();
    std::string text(static_cast<const char *>(data), size);
    mz_free(data);
    return text;
}

json nozzle_info_json(const MultiNozzleUtils::NozzleInfo &nozzle)
{
    return {{"diameter", nozzle.diameter}, {"volume_type", int(nozzle.volume_type)}, {"extruder_id", nozzle.extruder_id}, {"group_id", nozzle.group_id}};
}

} // namespace

void Engine::Impl::write_print_file(const std::string &output_path, const std::map<int, std::shared_ptr<PlateSlice>> &slices,
                                    PrintFileLayout layout, const ProgressFn &progress, bool cancelable)
{
    auto check_canceled = [this, cancelable]() {
        if (cancelable)
            this->check_canceled("Export was canceled.");
    };
    if (slices.empty())
        throw Error("No plate to write.", "not_sliced");
    const bool one_plate = layout == PrintFileLayout::OnePlate;
    if (one_plate && slices.size() != 1)
        throw Error("A print file of one plate holds one plate.");

    // --- the slices ---
    for (const auto &[plate, slice] : slices) {
        require_plate(plate);
        if (!slice || !slice->sliced() || !slice->record)
            throw Error(plate_text(translate("Plate %d") , plate + 1) + ": " + translate("not sliced."), "not_sliced");
        boost::system::error_code ec;
        if (!fs::exists(slice->gcode_path, ec))
            throw Error(plate_text(translate("Plate %d"), plate + 1) + ": " + translate("The G-code of the slice is gone."), "export");
    }

    // --- configuration that is stored in the file ---
    DynamicPrintConfig cfg = print_file_config();
    if (one_plate)
        use_tower_of_plate(cfg, slices.begin()->first);
    std::vector<std::string> colors;
    if (const auto *opt = cfg.option<ConfigOptionStrings>("filament_colour"))
        colors = opt->values;
    const std::string printer_model_id = bundle->printers.get_edited_preset().get_printer_type(bundle.get());
    std::string       nozzle_diameters;
    if (const auto *opt = dynamic_cast<const ConfigOptionFloatsNullable *>(cfg.option("nozzle_diameter")))
        nozzle_diameters = opt->serialize();
    const std::vector<int> maps = filament_map();

    // --- the plates as the file lists them ---
    // Bambu Studio lists every plate of the project, with the slice of those that it writes (store_to_3mf_structure());
    // a file of one plate lists that plate as plate 1.
    const int entries = one_plate ? 1 : plate_count();
    PlateDataPtrs list;
    struct Release
    {
        PlateDataPtrs &list;
        ~Release() { release_PlateData_list(list); }
    } release{list};
    std::deque<ThumbnailData>   pictures; // (stable addresses)
    std::deque<PlateBBoxData>   boxes;
    std::vector<ThumbnailData *> iso, no_light, top, pick;
    std::vector<PlateBBoxData *> id_bboxes;
    int first_written = -1;
    const std::string stage = translate("Exporting 3mf file");
    int done = 0;

    for (int k = 0; k < entries; ++k) {
        const int  plate = one_plate ? slices.begin()->first : k;
        const auto slice = slices.find(plate);
        PlateData *data  = slice != slices.end() ? new PlateData(*slice->second->record) : new PlateData();
        list.push_back(data);
        data->plate_index   = k;
        data->plate_name    = plates[size_t(plate)].name;
        data->locked        = false;
        data->filament_maps = maps;
        if (extruder_count() > 1 || has_nozzle_rack()) {
            // The nozzle of every filament is fixed by the app (see build_print_config()).
            data->config.set_key_value("filament_map_mode", new ConfigOptionEnum<FilamentMapMode>(fmmManual));
            data->config.set_key_value("filament_map", new ConfigOptionInts(maps));
        }
        for (size_t o = 0; o < model.objects.size(); ++o)
            for (size_t i = 0; i < model.objects[o]->instances.size(); ++i) {
                const ModelInstance *instance = model.objects[o]->instances[i];
                // A file with the objects names all copies of the plate, as Bambu Studio does; one without them the
                // printed ones, as the engine has always written it.
                if (lies_on(instance, plate) && (layout == PrintFileLayout::PlatesWithModel || instance->is_printable()))
                    data->objects_and_instances.emplace_back(int(o), int(i));
            }

        pictures.emplace_back();
        ThumbnailData &picture_iso = pictures.back();
        pictures.emplace_back();
        ThumbnailData &picture_no_light = pictures.back();
        pictures.emplace_back();
        ThumbnailData &picture_top = pictures.back();
        pictures.emplace_back();
        ThumbnailData &picture_pick = pictures.back();
        boxes.emplace_back();
        PlateBBoxData &box = boxes.back();

        if (slice != slices.end()) {
            check_canceled();
            if (progress)
                progress(done * 80 / int(slices.size()), stage);
            if (first_written < 0)
                first_written = k;
            data->gcode_file       = slice->second->gcode_path;
            data->printer_model_id = printer_model_id;
            data->nozzle_diameters = nozzle_diameters;

            print_file_pictures(plate, colors, picture_iso, picture_no_light, picture_top, picture_pick);
            data->plate_thumbnail.load_from(picture_iso);
            data->no_light_thumbnail_file = "valid_no_light";
            data->top_file                = "valid_top";
            data->pick_file               = "valid_pick";

            box = slice->second->first_layer;
            for (BBoxData &item : box.bbox_objs)
                if (item.name == "wipe_tower")
                    item.id = 1000 + k; // plate index + 1000, as Bambu Studio numbers it
            for (const FilamentInfo &info : data->slice_filaments_info) {
                box.filament_ids.push_back(info.id);
                box.filament_colors.push_back(info.color);
            }
            if (box.is_valid())
                data->pattern_bbox_file = "valid_pattern_bbox";
            ++done;
        }
        iso.push_back(&picture_iso);
        no_light.push_back(&picture_no_light);
        top.push_back(&picture_top);
        pick.push_back(&picture_pick);
        id_bboxes.push_back(&box);
    }

    // --- the objects in the coordinates of Bambu Studio's plates (only when they are written) ---
    // Bambu Studio lays out the plates of a project side by side; a copy is where it lies on its plate there.
    struct WorldPlaces
    {
        std::vector<std::pair<ModelInstance *, Vec3d>> moved;
        Model                                          &model;
        ~WorldPlaces()
        {
            for (auto &[instance, offset] : moved)
                instance->set_offset(offset);
            for (ModelObject *object : model.objects)
                object->invalidate_bounding_box();
        }
    } world{{}, model};
    if (layout == PrintFileLayout::PlatesWithModel) {
        const Vec2d size = bed().bbox.size();
        for (ModelObject *object : model.objects) {
            for (ModelInstance *instance : object->instances) {
                const Vec2d origin = studio_plate_origin(plate_of(instance), plate_count(), size);
                world.moved.emplace_back(instance, instance->get_offset());
                instance->set_offset(instance->get_offset() + Vec3d(origin.x(), origin.y(), 0.));
            }
            object->invalidate_bounding_box();
        }
    }

    // --- write the container ---
    check_canceled();
    if (progress)
        progress(80, stage);
    const std::string         tmp_path = output_path + ".part";
    boost::system::error_code ec;
    fs::remove(tmp_path, ec);

    // The writer reports its steps; the G-code of the plates is compressed in one of them (one task per plate, the
    // largest part of the time), which nothing can stop or measure: progress says when it starts and when it is done.
    bool gcode_step = false;
    int  last_step  = 80;
    auto writer_step = [&](int step, bool &cancel) {
        cancel = cancelable && cancel_requested.load();
        int percent = 82;
        if (step == EXPORT_STAGE_ADD_GCODE) {
            gcode_step = true;
            percent    = 85;
        } else if (gcode_step) {
            percent = 95;
        }
        if (progress && percent > last_step) {
            last_step = percent;
            progress(percent, stage);
        }
    };

    StoreParams params;
    params.path                    = tmp_path.c_str();
    params.model                   = &model;
    params.plate_data_list         = list;
    params.export_plate_idx        = one_plate ? 0 : first_written;
    params.config                  = &cfg;
    params.thumbnail_data          = iso;
    params.no_light_thumbnail_data = no_light;
    params.top_thumbnail_data      = top;
    params.pick_thumbnail_data     = pick;
    params.id_bboxes               = id_bboxes;
    params.proFn                   = [&writer_step](int step, int, int, bool &cancel) { writer_step(step, cancel); };
    switch (layout) {
    case PrintFileLayout::OnePlate:
        // as Bambu Studio writes the file that it sends to a printer
        params.strategy = SaveStrategy::Silence | SaveStrategy::SkipModel | SaveStrategy::WithGcode | SaveStrategy::SkipAuxiliary | SaveStrategy::Zip64;
        break;
    case PrintFileLayout::Plates:
        // The same: the file of the only plate of a project is the one that slice() writes. (Bambu Studio's menu
        // "Export all sliced file" adds SplitModel, which without objects only declares a namespace in 3dmodel.model.)
        params.strategy = SaveStrategy::Silence | SaveStrategy::SkipModel | SaveStrategy::WithGcode | SaveStrategy::SkipAuxiliary | SaveStrategy::Zip64;
        break;
    case PrintFileLayout::PlatesWithModel:
        // as Bambu Studio writes a print file together with the objects
        params.strategy = SaveStrategy::Silence | SaveStrategy::SplitModel | SaveStrategy::ShareMesh | SaveStrategy::WithGcode | SaveStrategy::SkipAuxiliary |
                          SaveStrategy::Zip64;
        break;
    }

    bool stored = false;
    try {
        // The file of one plate lists it as plate 1, and what is planned at its layers with it. The other layouts
        // list every plate by its number.
        std::optional<OnePlateLayerChanges> only;
        if (one_plate)
            only.emplace(model, slices.begin()->first);
        stored = store_bbs_3mf(params);
    } catch (const std::exception &e) {
        fs::remove(tmp_path, ec);
        throw Error(translate("The print file could not be written") + ": " + e.what(), "export");
    }
    // (the plate list belongs to `list`, which releases it)
    params.plate_data_list.clear();
    if (!stored) {
        fs::remove(tmp_path, ec);
        check_canceled();
        throw Error(translate("The print file could not be written") + ".", "export");
    }
    boost::system::error_code rename_ec;
    fs::rename(tmp_path, output_path, rename_ec);
    if (rename_ec) {
        // (the reason is that of the rename, not that of removing what is left)
        fs::remove(tmp_path, ec);
        throw Error(translate("The print file could not be written") + ": " + rename_ec.message(), "export");
    }
    if (progress)
        progress(100, stage);
}

std::string Engine::export_plates(const std::string &output_path, const std::string &options_json, const ProgressFn &progress)
{
    p->require_init();
    p->refuse_while_painting();
    Impl &d = *p;
    // (from the start: a cancel() during the checks below stops the export as well)
    Impl::CancelableCall call(d);
    json  options;
    try {
        options = options_json.empty() ? json::object() : json::parse(options_json);
    } catch (const std::exception &) {
        throw Error("Invalid export options");
    }
    if (!options.is_object())
        throw Error("Invalid export options");

    const std::uint64_t                        config_part = d.config_fingerprint();
    std::vector<int>                           plates;
    std::map<int, std::shared_ptr<PlateSlice>> slices;
    if (options.contains("plates") && !options["plates"].is_null()) {
        if (!options["plates"].is_array())
            throw Error("Invalid export options");
        for (const json &value : options["plates"]) {
            if (!value.is_number_integer())
                throw Error("Invalid export options");
            const int plate = value.get<int>();
            d.require_plate(plate);
            plates.push_back(plate);
        }
        std::sort(plates.begin(), plates.end());
        plates.erase(std::unique(plates.begin(), plates.end()), plates.end());
        if (plates.empty())
            throw Error("No plate to export.", "not_sliced");
        for (int plate : plates) {
            const std::shared_ptr<PlateSlice> slice = d.slice_of(plate, config_part);
            // (a plate whose slice failed says why)
            if (slice && !slice->error_code.empty())
                throw Error(plate_message(plate, slice->error_message), slice->error_code);
            if (!slice || !slice->sliced())
                throw Error(plate_text(translate("Plate %d"), plate + 1) + ": " + translate("not sliced."), "not_sliced");
            if (!slice->printable()) {
                std::string why;
                if (const auto errors = slice->summary.find("errors"); errors != slice->summary.end() && errors->is_array() && !errors->empty())
                    why = errors->front().get<std::string>();
                throw Error(why.empty() ? plate_text(translate("Plate %d"), plate + 1) : plate_message(plate, why), "validation");
            }
            slices[plate] = slice;
        }
    } else {
        // all plates whose slice is valid and printable
        for (int plate = 0; plate < d.plate_count(); ++plate)
            if (const std::shared_ptr<PlateSlice> slice = d.slice_of(plate, config_part); slice && slice->printable()) {
                plates.push_back(plate);
                slices[plate] = slice;
            }
        if (plates.empty())
            throw Error(translate("No plate has been sliced."), "not_sliced");
    }
    const bool with_model = options.value("with_model", false);

    d.write_print_file(output_path, slices, with_model ? Impl::PrintFileLayout::PlatesWithModel : Impl::PrintFileLayout::Plates, progress, true);

    json out;
    out["output"] = output_path;
    boost::system::error_code ec;
    const auto                size = fs::file_size(output_path, ec);
    out["size"]                    = ec ? 0 : uint64_t(size);
    out["plates"]                  = plates;
    out["with_model"]              = with_model;
    return out.dump();
}

std::string Engine::read_print_file(const std::string &path) const
{
    p->require_init();
    boost::nowide::ifstream in(path, std::ios::binary);
    if (!in)
        throw Error("The file cannot be read.", "file");

    // Bambu Studio's reader of print files (what it uses for a file that a printer sends back for printing).
    DynamicPrintConfig config;
    Model              model;
    PlateDataPtrs      plates;
    Semver             version;
    struct Release
    {
        PlateDataPtrs &list;
        ~Release() { release_PlateData_list(list); }
    } release{plates};
    bool loaded = false;
    try {
        loaded = load_gcode_3mf_from_stream(in, &config, &model, &plates, &version);
    } catch (const std::exception &e) {
        throw Error(std::string("This is not a print file: ") + e.what(), "file");
    }
    if (!loaded)
        throw Error("This is not a print file.", "file");

    // The entries of the archive, to see whether the G-code of every plate is there and unchanged.
    mz_zip_archive archive;
    mz_zip_zero_struct(&archive);
    if (!open_zip_reader(&archive, path))
        throw Error("This is not a print file.", "file");
    struct Close
    {
        mz_zip_archive &archive;
        ~Close() { close_zip_reader(&archive); }
    } close{archive};

    json out;
    out["printer_model"]    = config.has("printer_model") ? config.opt_string("printer_model") : std::string();
    out["printer_settings"] = config.has("printer_settings_id") ? config.opt_string("printer_settings_id") : std::string();
    json list               = json::array();
    for (const PlateData *plate : plates) {
        json item;
        item["plate"] = plate->plate_index + 1;
        item["gcode"] = plate->gcode_file;
        bool        has_gcode = false;
        json        md5_matches;
        if (!plate->gcode_file.empty()) {
            const int index = mz_zip_reader_locate_file(&archive, plate->gcode_file.c_str(), nullptr, 0);
            has_gcode       = index >= 0;
            const std::string recorded = entry_text(archive, plate->gcode_file + ".md5");
            if (has_gcode && !recorded.empty())
                md5_matches = entry_md5(archive, index) == recorded;
        }
        item["has_gcode"]   = has_gcode;
        item["md5_matches"] = md5_matches;
        item["prediction_s"] = plate->gcode_prediction.empty() ? json() : json(std::atoi(plate->gcode_prediction.c_str()));
        double weight        = 0.;
        item["weight_g"]     = parse_number(plate->gcode_weight, weight) ? json(weight) : json();
        item["printer_model_id"] = plate->printer_model_id;
        json filaments           = json::array();
        for (const FilamentInfo &info : plate->slice_filaments_info)
            filaments.push_back({{"index", info.id}, {"type", info.type}, {"color", info.color}, {"used_g", info.used_g}, {"used_m", info.used_m},
                                 {"group_id", info.group_id}, {"nozzle_diameter", info.nozzle_diameter}});
        item["filaments"] = std::move(filaments);
        json nozzles      = json::array();
        for (const MultiNozzleUtils::NozzleInfo &nozzle : plate->nozzles_info)
            nozzles.push_back(nozzle_info_json(nozzle));
        item["nozzles"]                  = std::move(nozzles);
        item["filament_change_sequence"] = plate->filament_change_sequence;
        item["thumbnail"]                = plate->thumbnail_file;
        list.push_back(std::move(item));
    }
    out["plates"] = std::move(list);
    return out.dump();
}

} // namespace slicy
