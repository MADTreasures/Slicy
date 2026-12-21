// Engine: the plates of the project (which copy lies on which plate, adding, removing and filling plates).
#include "engine_impl.hpp"
#include "translations.hpp"

#include <algorithm>
#include <cmath>
#include <limits>
#include <map>

#include <boost/format.hpp>

namespace slicy {

using namespace Slic3r;

namespace {

json tower_json(const BedInfo &b, const WipeTowerBox &tower)
{
    json t;
    t["x"]      = b.bbox.min.x() + tower.x;
    t["y"]      = b.bbox.min.y() + tower.y;
    t["width"]  = tower.width;
    t["depth"]  = tower.depth;
    t["height"] = tower.height;
    t["brim"]   = tower.brim;
    return t;
}

void require_room_for_plate(int plate_count)
{
    if (plate_count >= MAX_PLATES)
        throw Error((boost::format(translate("A project can have at most %1% plates.")) % MAX_PLATES).str(), "too_many_plates");
}

// Puts copies beside the plate, where they are visibly not part of the print (as arrange_instances() does with what
// found no place).
void put_beside(const std::vector<ModelInstance *> &copies, const BedInfo &b)
{
    double beside = b.bbox.max.x() + 20.;
    for (ModelInstance *inst : copies) {
        ModelObject *obj = inst->get_object();
        obj->invalidate_bounding_box();
        const size_t        index = size_t(std::find(obj->instances.begin(), obj->instances.end(), inst) - obj->instances.begin());
        const BoundingBoxf3 box   = obj->instance_bounding_box(index);
        inst->set_offset(inst->get_offset() + Vec3d(beside - box.min.x(), b.center().y() - box.center().y(), 0.));
        obj->invalidate_bounding_box();
        beside += box.size().x() + 10.;
    }
}

} // namespace

// ---------------------------------------------------------------------------------------
// which copy lies on which plate
// ---------------------------------------------------------------------------------------

void Engine::Impl::require_plate(int plate) const
{
    if (plate < 0 || plate >= plate_count())
        throw Error("Invalid plate index");
}

int Engine::Impl::plate_of(const ModelInstance *instance) const
{
    const auto it = instance_plates.find(instance->id().id);
    return it == instance_plates.end() ? 0 : it->second;
}

void Engine::Impl::put_on_plate(const ModelInstance *instance, int plate)
{
    if (plate == 0)
        instance_plates.erase(instance->id().id);
    else
        instance_plates[instance->id().id] = plate;
}

bool Engine::Impl::lies_on(const ModelInstance *instance, int plate) const
{
    return plate == ALL_PLATES || plate_of(instance) == plate_or_current(plate);
}

std::vector<ModelInstance *> Engine::Impl::instances_on(int plate) const
{
    std::vector<ModelInstance *> out;
    for (ModelObject *obj : model.objects)
        for (ModelInstance *inst : obj->instances)
            if (lies_on(inst, plate))
                out.push_back(inst);
    return out;
}

std::vector<size_t> Engine::Impl::copies_on(const ModelObject &object, int plate) const
{
    std::vector<size_t> out;
    for (size_t i = 0; i < object.instances.size(); ++i)
        if (lies_on(object.instances[i], plate))
            out.push_back(i);
    return out;
}

std::vector<size_t> Engine::Impl::copies_on_current_plate(const ModelObject &object) const
{
    std::vector<size_t> out = copies_on(object, CURRENT_PLATE);
    if (out.empty())
        throw Error("The object has no copy on the current plate");
    return out;
}

void Engine::Impl::drop_copies_to_bed(ModelObject &object, int plate)
{
    const std::vector<size_t> copies = copies_on(object, plate);
    if (copies.empty())
        return;
    double min_z = std::numeric_limits<double>::max();
    for (size_t i : copies)
        min_z = std::min(min_z, object.get_instance_min_z(i));
    if (min_z != 0.)
        for (size_t i : copies)
            object.translate_instance(i, -min_z * Vec3d::UnitZ());
    object.invalidate_bounding_box();
}

void Engine::Impl::erase_plate(int plate)
{
    // The tool paths of the plate go with its slice.
    if (toolpaths_of && toolpaths_of == plates[size_t(plate)].slice) {
        toolpaths.clear();
        toolpaths_of.reset();
    }
    plates.erase(plates.begin() + plate);
    // Custom changes are indexed by plate number, unlike the copies keyed by instance id.
    auto &changes = model.plates_custom_gcodes;
    changes.erase(plate);
    for (auto it = changes.upper_bound(plate); it != changes.end();) {
        auto entry = changes.extract(it++);
        --entry.key();
        changes.insert(std::move(entry));
    }
    for (auto it = instance_plates.begin(); it != instance_plates.end();) {
        if (it->second == plate) {
            // (a copy that is gone)
            it = instance_plates.erase(it);
            continue;
        }
        if (it->second > plate)
            --it->second;
        ++it;
    }
    // Bambu Studio's rule: the current plate stays the same plate; if that is the one removed, the plate before it
    // (or the new first plate) becomes the current one.
    if (current_plate >= plate && !(current_plate == plate && plate == 0))
        --current_plate;
    current_plate = std::clamp(current_plate, 0, plate_count() - 1);
    // The slices of the other plates move with them: their G-code does not depend on the number of the plate. The
    // kept reasons why a later plate cannot be sliced go: they may name the plate by its old number ("Plate 3: ..."),
    // and checking the plate again is quick.
    for (size_t i = size_t(plate); i < plates.size(); ++i)
        if (plates[i].slice && !plates[i].slice->error_code.empty())
            plates[i].slice.reset();
}

void Engine::Impl::drop_layer_changes_of_empty_plates()
{
    auto &changes = model.plates_custom_gcodes;
    if (changes.empty())
        return;
    std::set<int> with_copies;
    for (const ModelObject *obj : model.objects)
        for (const ModelInstance *inst : obj->instances)
            with_copies.insert(plate_of(inst));
    for (auto it = changes.begin(); it != changes.end();)
        it = with_copies.count(it->first) == 0 ? changes.erase(it) : std::next(it);
}

// ---------------------------------------------------------------------------------------
// description
// ---------------------------------------------------------------------------------------

json Engine::Impl::plates_list() const
{
    const BedInfo                     b = bed();
    std::optional<DynamicPrintConfig> flat;
    json                              list = json::array();
    // (the part of the configuration, which takes a while, only if there is a result to check)
    std::optional<std::uint64_t> config_part;
    for (int i = 0; i < plate_count(); ++i) {
        size_t objects = 0, instances = 0;
        bool   all_inside = true;
        for (const ModelObject *obj : model.objects) {
            size_t here = 0;
            for (const ModelInstance *inst : obj->instances)
                if (lies_on(inst, i)) {
                    ++here;
                    all_inside = all_inside && inst->print_volume_state == ModelInstancePVS_Inside;
                }
            instances += here;
            objects += here > 0 ? 1 : 0;
        }
        json item;
        item["index"]      = i;
        item["name"]       = plates[size_t(i)].name;
        item["objects"]    = objects;
        item["instances"]  = instances;
        item["filaments"]  = used_filaments(i);
        item["all_inside"] = all_inside;
        if (const std::optional<WipeTowerBox> tower = wipe_tower_box(i, flat))
            item["wipe_tower"] = tower_json(b, *tower);
        else
            item["wipe_tower"] = nullptr;
        std::shared_ptr<PlateSlice> slice;
        if (plates[size_t(i)].slice) {
            if (!config_part)
                config_part = config_fingerprint();
            slice = slice_of(i, *config_part);
        }
        item["sliced"]  = slice != nullptr && slice->sliced();
        item["summary"] = slice != nullptr && slice->sliced() ? slice->summary : json();
        if (slice != nullptr && !slice->error_code.empty())
            item["slice_error"] = {{"code", slice->error_code}, {"message", slice->error_message}};
        else
            item["slice_error"] = nullptr;
        list.push_back(std::move(item));
    }
    return list;
}

namespace {

// FNV-1a, in steps
struct Fingerprint
{
    std::uint64_t hash = 14695981039346656037ull;

    void add_bytes(const void *data, size_t size)
    {
        const auto *bytes = static_cast<const unsigned char *>(data);
        for (size_t i = 0; i < size; ++i) {
            hash ^= bytes[i];
            hash *= 1099511628211ull;
        }
    }
    template<class T> void add(const T &value) { add_bytes(&value, sizeof(value)); }
    void add_text(const std::string &text)
    {
        add(text.size());
        add_bytes(text.data(), text.size());
    }
};

} // namespace

std::uint64_t Engine::Impl::config_fingerprint() const
{
    // The configuration, without the positions of the prime towers of the plates: each plate adds its own.
    Fingerprint        fp;
    DynamicPrintConfig config = build_print_config();
    config.erase("wipe_tower_x");
    config.erase("wipe_tower_y");
    for (const std::string &key : config.keys()) {
        fp.add_text(key);
        fp.add_text(config.opt_serialize(key));
    }
    return fp.hash;
}

std::uint64_t Engine::Impl::slice_fingerprint(int plate) const { return slice_fingerprint(plate, config_fingerprint()); }

std::uint64_t Engine::Impl::slice_fingerprint(int plate, std::uint64_t config_part) const
{
    // FNV-1a over everything that the slice of the plate is made from, continued from that of the configuration
    Fingerprint fp;
    fp.hash         = config_part;
    auto add        = [&fp](const auto &value) { fp.add(value); };
    auto add_matrix = [&add](const Transform3d &m) {
        for (int r = 0; r < 4; ++r)
            for (int c = 0; c < 4; ++c)
                add(m(r, c));
    };

    // The position of the prime tower of this plate.
    for (const char *key : {"wipe_tower_x", "wipe_tower_y"})
        if (const auto *opt = project_config().option<ConfigOptionFloats>(key); opt != nullptr && size_t(plate) < opt->values.size())
            add(opt->values[size_t(plate)]);

    // Objects and copies by their ids, which stay the same while others are removed; their order on the plate stays
    // in the order in which they are added.
    for (const ModelObject *obj : model.objects) {
        if (std::none_of(obj->instances.begin(), obj->instances.end(), [this, plate](const ModelInstance *inst) { return lies_on(inst, plate); }))
            continue;
        add(obj->id().id);
        add(obj->printable);
        add(static_cast<const ModelConfig &>(obj->config).timestamp());
        add(obj->layer_height_profile.timestamp());
        for (const auto &[range, range_config] : obj->layer_config_ranges) {
            add(range.first);
            add(range.second);
            add(range_config.timestamp());
        }
        for (const ModelVolume *volume : obj->volumes) {
            add(volume->id().id);
            add(int(volume->type()));
            add_matrix(volume->get_matrix());
            add(static_cast<const ModelConfig &>(volume->config).timestamp());
            add(volume->supported_facets.timestamp());
            add(volume->seam_facets.timestamp());
            add(volume->mmu_segmentation_facets.timestamp());
            add(volume->fuzzy_skin_facets.timestamp());
            add(volume->mesh_ptr());
        }
        for (const ModelInstance *inst : obj->instances) {
            if (!lies_on(inst, plate))
                continue;
            add(inst->id().id);
            add_matrix(inst->get_matrix());
            add(inst->printable);
            add(int(inst->print_volume_state));
        }
    }
    // what is planned at the layers of the plate: pauses, changes of the filament
    if (const auto it = model.plates_custom_gcodes.find(plate_or_current(plate)); it != model.plates_custom_gcodes.end() && !it->second.gcodes.empty()) {
        add(int(it->second.mode));
        for (const CustomGCode::Item &item : it->second.gcodes) {
            add(item.print_z);
            add(int(item.type));
            add(item.extruder);
            fp.add_text(item.color);
            fp.add_text(item.extra);
        }
    }
    return fp.hash;
}

std::array<std::string, 2> nozzle_names_of(const std::string &model_id)
{
    // Bambu Studio's description of the X2D (resources/printers/N6.json) calls its nozzles main and auxiliary nozzle;
    // the other printers with two nozzles have a left and a right one.
    if (model_id == "N6")
        return {{"main", "auxiliary"}};
    return {{"left", "right"}};
}

std::array<std::string, 2> Engine::Impl::nozzle_names() const
{
    return nozzle_names_of(bundle->printers.get_edited_preset().get_printer_type(bundle.get()));
}


// ---------------------------------------------------------------------------------------
// plates
// ---------------------------------------------------------------------------------------

std::string Engine::plates_json() const
{
    p->require_init();
    json out;
    out["current_plate"] = p->current_plate;
    out["max_plates"]    = MAX_PLATES;
    out["plates"]        = p->plates_list();
    out["toolpaths_plate"] = p->toolpaths_plate();
    return out.dump();
}

int Engine::add_plate()
{
    p->require_init();
    require_room_for_plate(p->plate_count());
    p->plates.emplace_back();
    p->current_plate = p->plate_count() - 1;
    p->place_wipe_tower();
    return p->current_plate;
}

void Engine::remove_plate(int plate)
{
    p->require_init();
    p->refuse_while_painting();
    p->require_plate(plate);
    if (p->plate_count() <= 1)
        throw Error(translate("The last plate cannot be removed."), "last_plate");
    Model &model = p->model;
    for (size_t o = model.objects.size(); o-- > 0;) {
        ModelObject *obj = model.objects[o];
        for (size_t i = obj->instances.size(); i-- > 0;)
            if (p->lies_on(obj->instances[i], plate))
                obj->delete_instance(i);
        if (obj->instances.empty())
            model.delete_object(o);
    }
    p->erase_plate(plate);
    p->update_volume_state();
    p->place_wipe_tower();
}

void Engine::rename_plate(int plate, const std::string &name)
{
    p->require_init();
    p->require_plate(plate);
    p->plates[size_t(plate)].name = name;
}

void Engine::select_plate(int plate)
{
    p->require_init();
    p->require_plate(plate);
    p->current_plate = plate;
}

int Engine::move_to_plate(int object_index, int instance_index, int plate)
{
    p->require_init();
    p->refuse_while_painting();
    ModelObject *obj = p->object_at(object_index);
    if (instance_index >= 0 && size_t(instance_index) >= obj->instances.size())
        throw Error("Invalid instance index");
    if (plate >= 0)
        p->require_plate(plate);
    else
        require_room_for_plate(p->plate_count());

    std::vector<ModelInstance *> moving;
    if (instance_index >= 0)
        moving.push_back(obj->instances[size_t(instance_index)]);
    else
        moving = obj->instances;
    if (plate < 0) {
        p->plates.emplace_back();
        plate = p->plate_count() - 1;
    }
    // Copies that are on that plate already stay where they are.
    std::set<const ModelInstance *> added;
    for (ModelInstance *inst : moving)
        if (p->plate_of(inst) != plate) {
            p->put_on_plate(inst, plate);
            added.insert(inst);
        }
    if (!added.empty())
        p->place_new_instances(added, obj, plate);
    p->drop_layer_changes_of_empty_plates();
    p->update_volume_state();
    p->place_wipe_tower();
    return plate;
}

bool Engine::arrange_all()
{
    p->require_init();
    p->refuse_while_painting();
    std::vector<ModelInstance *> copies;
    std::vector<int>             was_on;
    for (ModelObject *obj : p->model.objects)
        for (ModelInstance *inst : obj->instances) {
            copies.push_back(inst);
            was_on.push_back(p->plate_of(inst));
        }
    if (copies.empty())
        return true;

    const std::vector<int> bins = p->pack_into_plates(copies, MAX_PLATES, 0);
    int                    needed = 1;
    for (int bin : bins)
        needed = std::max(needed, bin + 1);
    while (p->plate_count() < needed)
        p->plates.emplace_back();

    // What fits on no plate stays on its plate, beside it.
    bool                                     all_fit = true;
    std::map<int, std::vector<ModelInstance *>> unplaced;
    for (size_t i = 0; i < copies.size(); ++i) {
        if (bins[i] >= 0) {
            p->put_on_plate(copies[i], bins[i]);
        } else if (bins[i] != Engine::Impl::NO_FOOTPRINT) {
            all_fit = false;
            unplaced[was_on[i]].push_back(copies[i]);
        }
    }
    const BedInfo b = p->bed();
    for (const auto &entry : unplaced)
        put_beside(entry.second, b);

    // As Bambu Studio does, plates that are empty now are removed, except the first one.
    for (int plate = p->plate_count() - 1; plate > 0; --plate)
        if (p->instances_on(plate).empty())
            p->erase_plate(plate);
    p->drop_layer_changes_of_empty_plates();
    p->update_volume_state();
    p->place_wipe_tower();
    return all_fit;
}

int Engine::move_outside_to_new_plates()
{
    p->require_init();
    p->refuse_while_painting();
    std::vector<ModelInstance *> outside;
    for (ModelInstance *inst : p->instances_on(p->current_plate))
        if (inst->print_volume_state == ModelInstancePVS_Fully_Outside)
            outside.push_back(inst);
    if (outside.empty())
        return 0;
    require_room_for_plate(p->plate_count());

    // (new plates: the prime tower that these copies need, where the printer puts it)
    const int              first = p->plate_count();
    const std::vector<int> bins  = p->pack_into_plates(outside, MAX_PLATES - first, first);
    // one new plate for every bin that got something, in the order of the bins
    std::map<int, int> plate_of_bin;
    for (int bin : bins)
        if (bin >= 0)
            plate_of_bin.emplace(bin, 0);
    for (auto &entry : plate_of_bin) {
        p->plates.emplace_back();
        entry.second = p->plate_count() - 1;
    }
    for (size_t i = 0; i < outside.size(); ++i)
        if (bins[i] >= 0)
            p->put_on_plate(outside[i], plate_of_bin[bins[i]]);
    p->drop_layer_changes_of_empty_plates();
    p->update_volume_state();
    p->place_wipe_tower();
    return int(plate_of_bin.size());
}

std::vector<uint8_t> Engine::plate_thumbnail(int plate, int width, int height, int view) const
{
    p->require_init();
    p->require_plate(plate);
    if (width < 1 || height < 1 || width > 2048 || height > 2048)
        throw Error("Invalid picture size");
    if (view != 0 && view != 1)
        throw Error("Invalid view");
    return p->plate_picture(plate, width, height, view);
}

} // namespace slicy
