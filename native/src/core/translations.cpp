#include "translations.hpp"

#include <cstdint>
#include <cstring>
#include <fstream>
#include <memory>
#include <mutex>
#include <string_view>
#include <unordered_map>
#include <utility>
#include <vector>

#include "libslic3r/I18N.hpp"

namespace slicy {

namespace {

struct Catalog
{
    std::vector<char>                                       data;
    std::unordered_map<std::string_view, std::string_view>  messages;
};

// The engine may translate from worker threads while slicing; the catalogue is replaced
// only from the engine thread while no slice is running, a shared_ptr keeps readers safe.
std::mutex               s_mutex;
std::shared_ptr<Catalog> s_catalog;

std::shared_ptr<Catalog> current()
{
    std::lock_guard<std::mutex> lock(s_mutex);
    return s_catalog;
}

uint32_t read_u32(const std::vector<char> &d, size_t pos, bool swap)
{
    uint32_t v;
    std::memcpy(&v, d.data() + pos, 4);
    if (swap)
        v = (v >> 24) | ((v >> 8) & 0x0000FF00u) | ((v << 8) & 0x00FF0000u) | (v << 24);
    return v;
}

std::shared_ptr<Catalog> parse_mo(std::vector<char> &&bytes)
{
    auto cat = std::make_shared<Catalog>();
    cat->data = std::move(bytes);
    const std::vector<char> &d = cat->data;
    if (d.size() < 28)
        return nullptr;
    const uint32_t magic = read_u32(d, 0, false);
    bool           swap;
    if (magic == 0x950412deu)
        swap = false;
    else if (magic == 0xde120495u)
        swap = true;
    else
        return nullptr;
    const uint32_t count      = read_u32(d, 8, swap);
    const uint32_t orig_table = read_u32(d, 12, swap);
    const uint32_t tran_table = read_u32(d, 16, swap);
    if (uint64_t(orig_table) + uint64_t(count) * 8 > d.size() || uint64_t(tran_table) + uint64_t(count) * 8 > d.size())
        return nullptr;
    cat->messages.reserve(count);
    for (uint32_t i = 0; i < count; ++i) {
        const uint32_t olen = read_u32(d, orig_table + i * 8, swap);
        const uint32_t ooff = read_u32(d, orig_table + i * 8 + 4, swap);
        const uint32_t tlen = read_u32(d, tran_table + i * 8, swap);
        const uint32_t toff = read_u32(d, tran_table + i * 8 + 4, swap);
        if (uint64_t(ooff) + olen > d.size() || uint64_t(toff) + tlen > d.size())
            return nullptr;
        if (olen == 0 || tlen == 0)
            continue; // header entry or untranslated message
        // Plural forms are stored as "singular\0plural": only the singular form is used as key / value.
        std::string_view key(d.data() + ooff, strnlen(d.data() + ooff, olen));
        std::string_view val(d.data() + toff, strnlen(d.data() + toff, tlen));
        // Messages with a context are stored as "context\4message": the engine never passes contexts.
        cat->messages.emplace(key, val);
    }
    return cat;
}

// The engine's own messages, which Bambu Studio's catalogue does not have. They are few, and the app that shows
// them has German and English: the German ones are added to the German catalogue.
const std::pair<const char *, const char *> kOwnGerman[] = {
    {"Plate %d", "Platte %d"},
    {"The plate is empty.", "Die Druckplatte ist leer."},
    {"Out of memory", "Nicht genug Arbeitsspeicher"},
    {"The print file could not be written", "Die Druckdatei konnte nicht geschrieben werden"},
    {"not sliced.", "nicht gesliced."},
    {"The G-code of the slice is gone.", "Der G-Code ist nicht mehr vorhanden."},
    {"No plate has been sliced.", "Es wurde noch keine Platte gesliced."},
    {"A project can have at most %1% plates.", "Ein Projekt kann höchstens %1% Platten haben."},
    {"The last plate cannot be removed.", "Die letzte Platte kann nicht entfernt werden."},
    {"Invalid value \"%1%\" for setting %2%", "Ungültiger Wert „%1%“ für die Einstellung %2%"},
};

std::string translate_cstr(const char *message)
{
    if (message == nullptr)
        return std::string();
    if (std::shared_ptr<Catalog> cat = current()) {
        auto it = cat->messages.find(std::string_view(message));
        if (it != cat->messages.end())
            return std::string(it->second);
    }
    return std::string(message);
}

} // namespace

bool load_translations(const std::string &resources_dir, const std::string &language)
{
    std::shared_ptr<Catalog> cat;
    if (!language.empty() && language != "en") {
        const std::string path = resources_dir + "/i18n/" + language + "/BambuStudio.mo";
        std::ifstream     in(path, std::ios::binary);
        if (in) {
            std::vector<char> bytes((std::istreambuf_iterator<char>(in)), std::istreambuf_iterator<char>());
            cat = parse_mo(std::move(bytes));
        }
    }
    const bool found = cat != nullptr;
    if (language == "de") {
        if (!cat)
            cat = std::make_shared<Catalog>();
        // (emplace keeps an entry that is there: Bambu Studio's wording wins where it has one)
        for (const auto &[english, german] : kOwnGerman)
            cat->messages.emplace(english, german);
    }
    {
        std::lock_guard<std::mutex> lock(s_mutex);
        s_catalog = cat;
    }
    Slic3r::I18N::set_translate_callback(&translate_cstr);
    return found;
}

std::string translate(const std::string &message) { return translate_cstr(message.c_str()); }

} // namespace slicy
