// Loads a gettext .mo catalogue (Bambu Studio ships its translations in this format) and
// installs it as the translation callback of the slicing engine, so that setting names,
// tooltips and validation messages are available in the user's language.
#pragma once

#include <string>

namespace slicy {

// Loads <resources_dir>/i18n/<language>/BambuStudio.mo. An empty language or "en" removes the
// catalogue again. Returns false if no catalogue exists for the language (English is used then).
bool load_translations(const std::string &resources_dir, const std::string &language);

// Translates a single message with the active catalogue. Besides Bambu Studio's messages the German catalogue has the
// engine's own that a user gets to read (see translations.cpp): an own message is passed through here where it is made.
std::string translate(const std::string &message);

} // namespace slicy
