// OCCT must run in a dedicated process. This file has no dependency on an engine session.
#include "step.hpp"

#include <algorithm>
#include <atomic>
#include <cerrno>
#include <chrono>
#include <cmath>
#include <fcntl.h>
#include <istream>
#include <mutex>
#include <streambuf>
#include <string>
#include <sys/stat.h>
#include <unistd.h>
#include <vector>

#include <nlohmann/json.hpp>
#include <tbb/global_control.h>

#include "libslic3r/Model.hpp"
#include "libslic3r/Format/STEP.hpp"
#include <Standard_Failure.hxx>

namespace slicy {
namespace {

std::mutex        conversion;
std::atomic<bool> canceled{false};

void check_cancel()
{
    if (canceled.load())
        throw Error("STEP conversion canceled", "canceled");
}

// Use the borrowed descriptor directly. No /proc, pathname, or temporary file is
// accessible to the isolated service. pread leaves the caller's input position alone.
class InputBuffer : public std::streambuf
{
public:
    InputBuffer(int fd, off_t length) : fd(fd), length(length) {}
    bool failed = false;

protected:
    int_type underflow() override
    {
        if (pos == length || canceled.load())
            return traits_type::eof();
        ssize_t count;
        do {
            count = ::pread(fd, bytes, std::min<off_t>(sizeof bytes, length - pos), pos);
        } while (count < 0 && errno == EINTR);
        if (count <= 0) {
            failed = true;
            return traits_type::eof();
        }
        pos += count;
        setg(bytes, bytes, bytes + count);
        return traits_type::to_int_type(*gptr());
    }

private:
    int   fd;
    off_t pos = 0, length;
    char  bytes[65536];
};

struct File
{
    int fd;

    File(const std::string &path, int flags)
    {
        if (path.find('\0') != std::string::npos || (fd = ::open(path.c_str(), flags | O_CLOEXEC | O_NONBLOCK, 0600)) < 0)
            throw Error("Cannot open STEP conversion file", "file");
    }
    File(const File &) = delete;
    ~File() { ::close(fd); }
};

struct Options
{
    double linear = 0.003;
    double angle = 0.5;
    bool   split = false;

    explicit Options(const std::string &text)
    {
        if (text.empty())
            return;
        try {
            const auto json = nlohmann::json::parse(text);
            linear = json.value("linear_deflection", linear);
            angle  = json.value("angle_deflection", angle);
            split  = json.value("split_compound", split);
            if (std::isfinite(linear) && linear > 0 && std::isfinite(angle) && angle > 0)
                return;
        } catch (const nlohmann::json::exception &) {
        }
        throw Error("Invalid STEP conversion options", "file");
    }
};

// A part that the engine can place and the result format carries: a hull in 3D (see check_step_hulls()).
bool placeable(const Slic3r::ModelVolume &part)
{
    const auto &mesh = part.mesh().its;
    const auto &hull = part.get_convex_hull_shared_ptr();
    return mesh.vertices.size() >= 4 && mesh.indices.size() >= 2 && hull && !hull->empty();
}

// The reader makes a part of every shell that has triangles, also of a flat surface body that a CAD program exports
// beside the solids (a reference face, a split tool). Such a body encloses nothing and cannot be placed; it must not
// cost the solids of the file. Bambu Studio drops objects without volume after loading as well
// (Model::removed_objects_with_zero_volume()). Returns the number of parts dropped.
size_t drop_flat_parts(Slic3r::Model &model)
{
    size_t dropped = 0;
    for (size_t o = model.objects.size(); o-- > 0;) {
        Slic3r::ModelObject *object = model.objects[o];
        for (size_t v = object->volumes.size(); v-- > 0;) {
            if (placeable(*object->volumes[v]))
                continue;
            std::vector<Slic3r::Geometry::Transformation> places;
            for (const Slic3r::ModelVolume *part : object->volumes)
                places.push_back(part->get_transformation());
            places.erase(places.begin() + v);
            object->delete_volume(v);
            // (with one part left delete_volume() moves its place into the instances, which the converted model
            // does not have yet: the part keeps its place)
            for (size_t i = 0; i < object->volumes.size(); ++i)
                object->volumes[i]->set_transformation(places[i]);
            ++dropped;
        }
        if (object->volumes.empty())
            model.delete_object(o);
    }
    return dropped;
}

// The parts that are a surface which is not closed (by name, from Bambu Studio's list of unclosed shells). The slicer
// fills them like solids; Bambu Studio imports them after a warning, and so does the app.
size_t count_open_parts(const Slic3r::Model &model, const std::vector<std::string> &unclosed)
{
    size_t count = 0;
    for (const Slic3r::ModelObject *object : model.objects)
        for (const Slic3r::ModelVolume *part : object->volumes)
            if (std::find(unclosed.begin(), unclosed.end(), part->name) != unclosed.end())
                ++count;
    return count;
}

// What the user should know about a converted file (see step_convert()).
struct Findings
{
    size_t open_shells = 0;
    size_t left_out    = 0;
};

// The host's trusted direct import uses the identical reader, skipping only the wire format.
Findings convert(int input, int output, Slic3r::Model &model, const Options &options, const ProgressFn &progress)
{
    using namespace Slic3r;
    std::unique_lock<std::mutex> lock(conversion, std::try_to_lock);
    if (!lock)
        throw Error("STEP conversion already running", "file");
    canceled.store(false);
    struct stat in{}, out{};
    if (::fstat(input, &in) || !S_ISREG(in.st_mode) || in.st_size <= 0)
        throw Error("Cannot read STEP file", "file");
    if (output >= 0) {
        // Never truncate the input, including via a second fd, symlink or hard link.
        if (::fstat(output, &out) || !S_ISREG(out.st_mode) || (in.st_dev == out.st_dev && in.st_ino == out.st_ino) ||
            ::lseek(output, 0, SEEK_SET) != 0 || (out.st_size != 0 && ::ftruncate(output, 0)))
            throw Error("Invalid STEP output file", "file");
    }

    // A phase of the reader (reading the file, meshing one large solid) can take minutes on a phone without a new
    // percentage. The last one is repeated every few seconds meanwhile: the caller takes it as a sign of life and
    // can tell a slow conversion from a worker that hangs.
    constexpr auto keep_alive = std::chrono::seconds(2);
    int            last       = -1;
    auto           reported   = std::chrono::steady_clock::now();
    auto report = [&](int percent) {
        const auto now = std::chrono::steady_clock::now();
        if (progress && (percent > last || now - reported >= keep_alive)) {
            last     = std::max(last, percent);
            reported = now;
            progress(last, {});
        }
    };
    auto update = [&](int stage, int current, int total, bool &stop) {
        const double ratio = total > 0 ? std::clamp(double(current) / total, 0., 1.) : 0.;
        const double percent = stage == LOAD_STEP_STAGE_READ_FILE ? 30 * ratio :
                               stage == LOAD_STEP_STAGE_GET_SOLID ? (ratio <= 0.5 ? 30 + 20 * ratio : 40 + 90 * (ratio - 0.5)) :
                               85 + 10 * ratio;
        report(int(percent));
        stop = canceled.load();
    };

    Findings found;
    try {
        report(0);
        check_cancel();
        tbb::global_control workers(tbb::global_control::max_allowed_parallelism, 4);
        InputBuffer buffer(input, in.st_size);
        std::istream stream(&buffer);
        Step reader(std::string("model.step"), update);
        auto status = reader.load(&stream);
        check_cancel();
        if (buffer.failed || stream.bad() || status != Step::Step_Status::LOAD_SUCCESS)
            throw Error("Cannot read STEP file", "file");
        report(30);
        check_cancel();
        bool stop = false;
        status = reader.mesh(&model, stop, options.split, options.linear, options.angle);
        check_cancel();
        if (status == Step::Step_Status::MESH_SUCCESS)
            found.left_out = drop_flat_parts(model);
        if (status != Step::Step_Status::MESH_SUCCESS || model.objects.empty())
            throw Error("STEP file contains no usable mesh", "file");
        check_step_hulls(model);
        found.open_shells = count_open_parts(model, reader.get_unclosed_shells());
        report(95);
        check_cancel();
        if (output >= 0)
            write_step_result(output, model, options.split);
        check_cancel();
        report(100);
    } catch (const Error &) {
        throw;
    } catch (const Standard_Failure &) {
        check_cancel();
        throw Error("STEP reader failed", "file");
    } catch (...) {
        check_cancel();
        throw Error("Cannot convert STEP file", "file");
    }
    return found;
}

} // namespace

void step_cancel()
{
    canceled.store(true);
}

std::string step_convert(int input_fd, int output_fd, const std::string &options_json, const ProgressFn &progress)
{
    if (output_fd < 0)
        throw Error("Invalid STEP output descriptor", "file");
    Slic3r::Model  model;
    const Findings found = convert(input_fd, output_fd, model, Options(options_json), progress);
    return nlohmann::json{{"open_shells", found.open_shells}, {"left_out", found.left_out}}.dump();
}

std::string step_convert(const std::string &input_path, const std::string &output_path,
                         const std::string &options_json, const ProgressFn &progress)
{
    File input(input_path, O_RDONLY);
    File output(output_path, O_CREAT | O_WRONLY);
    return step_convert(input.fd, output.fd, options_json, progress);
}

#ifndef __ANDROID__
void read_trusted_step(const std::string &path, Slic3r::Model &model, const ProgressFn &progress)
{
    File input(path, O_RDONLY);
    convert(input.fd, -1, model, Options(""), progress);
}
#endif

} // namespace slicy
