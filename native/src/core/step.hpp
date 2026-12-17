#pragma once

#include "slicy_core.hpp"

namespace Slic3r { class Model; }

namespace slicy {

// OCCT is confined to step.cpp. The result parser must never call the CAD reader.
void check_step_hulls(const Slic3r::Model &model);
void write_step_result(int fd, const Slic3r::Model &model, bool split);
void read_step_result(const std::string &path, Slic3r::Model &model);
#ifndef __ANDROID__
void read_trusted_step(const std::string &path, Slic3r::Model &model, const ProgressFn &progress);
#endif

} // namespace slicy
