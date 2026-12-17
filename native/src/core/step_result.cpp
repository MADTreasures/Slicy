// Private, transient STEP handoff, v1. Neither side serialises a C++ object or an
// arbitrary file path. The receiving process treats every field as untrusted.
//
// Little endian: "SLICYSTP", u32 version, u32 object count. Per object: name,
// u32 part count. Per part: name, 3 f64 translation (mm), u32 point count,
// u32 triangle count, packed triples of f32 local coordinates then triples of
// u32 indices. Names are u32 byte length + UTF-8. Final u32: CRC32 of all prior
// bytes to detect damaged and incomplete output. No trailing data.
#include "step.hpp"

#include <algorithm>
#include <array>
#include <cerrno>
#include <cmath>
#include <fstream>
#include <limits>
#include <unistd.h>

#include <boost/crc.hpp>
#include <boost/locale/utf.hpp>
#include <boost/predef/other/endian.h>

#include "libslic3r/Model.hpp"

namespace slicy {
namespace {

using namespace Slic3r;
static_assert(BOOST_ENDIAN_LITTLE_BYTE && sizeof(float) == 4 && sizeof(double) == 8 &&
              std::numeric_limits<float>::is_iec559 && std::numeric_limits<double>::is_iec559);
static_assert(sizeof(stl_vertex) == 12 && sizeof(stl_triangle_vertex_indices) == 12 && sizeof(int) == 4);

constexpr char MAGIC[] = "SLICYSTP";
constexpr uint32_t VERSION = 1;
constexpr size_t MAX_BYTES = 128 * 1024 * 1024;
constexpr size_t MAX_OBJECTS = 4096;
constexpr size_t MAX_PARTS = 8192;
constexpr size_t MAX_NAME = 4096;
constexpr size_t MAX_POINTS = 4000000;
constexpr size_t MAX_FACES = 4000000;

void require(bool ok)
{
    if (!ok)
        throw Error("Invalid or oversized STEP conversion result", "file");
}

void validate_name(const std::string &name)
{
    using namespace boost::locale::utf;
    auto it = name.begin();
    while (it != name.end()) {
        const auto cp = utf_traits<char>::decode(it, name.end());
        require(cp != 0 && is_valid_codepoint(cp));
    }
}

struct Limits
{
    size_t parts = 0, points = 0, faces = 0;

    void count(size_t nv, size_t nf)
    {
        require(++parts <= MAX_PARTS && nv >= 4 && nv <= MAX_POINTS - points && nf >= 2 && nf <= MAX_FACES - faces &&
                nv <= 3 * nf);
        points += nv;
        faces += nf;
    }
};

// OCCT has baked rotations and assembly transforms into the vertices. The only
// transform left on a volume is the offset from libslic3r's mesh centering.
void validate_mesh(const Vec3d &offset, const indexed_triangle_set &mesh)
{
    for (int i = 0; i < 3; ++i)
        require(std::abs(offset[i]) <= 10000.);
    for (const auto &v : mesh.vertices)
        for (int i = 0; i < 3; ++i)
            require(std::abs(v[i]) <= 10000 && std::abs(v[i] + offset[i]) <= 10000.);
    std::vector<bool> referenced(mesh.vertices.size());
    for (const auto &f : mesh.indices) {
        for (int i = 0; i < 3; ++i) {
            require(size_t(f[i]) < mesh.vertices.size());
            referenced[size_t(f[i])] = true;
        }
        require(f[0] != f[1] && f[0] != f[2] && f[1] != f[2]);
    }
    require(std::find(referenced.begin(), referenced.end(), false) == referenced.end());
}

struct Writer
{
    explicit Writer(int fd) : fd(fd) {}

    int fd;
    size_t size = 0;
    boost::crc_32_type crc;

    void bytes(const void *data, size_t length)
    {
        require(length <= MAX_BYTES - size);
        size += length;
        crc.process_bytes(data, length);
        const char *p = static_cast<const char *>(data);
        while (length > 0) {
            const auto n = ::write(fd, p, length);
            if (n < 0 && errno == EINTR)
                continue;
            if (n <= 0)
                throw Error("Cannot write STEP conversion result", "file");
            length -= n;
            p += n;
        }
    }

    void u32(uint32_t value) { bytes(&value, sizeof value); }

    void name(const std::string &value)
    {
        require(value.size() <= MAX_NAME);
        validate_name(value);
        u32(uint32_t(value.size()));
        bytes(value.data(), value.size());
    }
};

struct Reader
{
    std::ifstream stream;
    size_t remaining;
    boost::crc_32_type crc;

    explicit Reader(const std::string &path) : stream(path, std::ios::binary | std::ios::ate)
    {
        const std::streamoff length = stream.tellg();
        require(length > 0 && size_t(length) <= MAX_BYTES);
        remaining = size_t(length);
        stream.seekg(0);
    }

    void bytes(void *data, size_t length)
    {
        require(length <= remaining && stream.read(static_cast<char *>(data), length));
        remaining -= length;
        crc.process_bytes(data, length);
    }

    uint32_t u32()
    {
        uint32_t value;
        bytes(&value, sizeof value);
        return value;
    }

    std::string name()
    {
        size_t n = u32();
        require(n <= MAX_NAME && n <= remaining);
        std::string text(n, '\0');
        bytes(text.data(), n);
        validate_name(text);
        return text;
    }
};

struct Part
{
    std::string name;
    Vec3d offset;
    indexed_triangle_set mesh;
};

struct Object
{
    std::string name;
    std::vector<Part> parts;
};

} // namespace

void check_step_hulls(const Slic3r::Model &model)
{
    // Placement dereferences every part's 3D hull. A single triangle has no
    // hull, and even a large mesh of coplanar vertices can have an empty one.
    for (const auto *obj : model.objects)
        for (const auto *part : obj->volumes) {
            const auto &hull = part->get_convex_hull_shared_ptr();
            require(hull && !hull->empty());
        }
}

void write_step_result(int fd, const Slic3r::Model &model, bool split)
{
    size_t count = 0;
    for (const auto *object : model.objects) {
        require(!object->volumes.empty() && object->volumes.size() <= MAX_PARTS);
        count += split ? object->volumes.size() : 1;
    }
    require(count > 0 && count <= MAX_OBJECTS);
    Writer out{fd};
    out.bytes(MAGIC, sizeof MAGIC - 1);
    out.u32(VERSION);
    out.u32(uint32_t(count));
    Limits limits;
    for (const auto *object : model.objects) {
        if (!split) {
            out.name(object->name);
            out.u32(uint32_t(object->volumes.size()));
        }
        for (const auto *volume : object->volumes) {
            // Bambu Studio splits compounds into volumes. The app's split option
            // also gives each body an independent object for placement and painting.
            if (split) {
                out.name(volume->name);
                out.u32(1);
            }
            const auto &mesh = volume->mesh().its;
            const auto &offset = volume->get_offset();
            limits.count(mesh.vertices.size(), mesh.indices.size());
            validate_mesh(offset, mesh);
            out.name(volume->name);
            out.bytes(offset.data(), 3 * sizeof(double));
            out.u32(uint32_t(mesh.vertices.size()));
            out.u32(uint32_t(mesh.indices.size()));
            out.bytes(mesh.vertices.data(), 12 * mesh.vertices.size());
            out.bytes(mesh.indices.data(), 12 * mesh.indices.size());
        }
    }
    out.u32(out.crc.checksum());
}

void read_step_result(const std::string &path, Slic3r::Model &model)
{
    Reader in(path);
    std::array<char, sizeof MAGIC - 1> magic;
    in.bytes(magic.data(), magic.size());
    require(std::equal(magic.begin(), magic.end(), MAGIC) && in.u32() == VERSION);
    size_t count = in.u32();
    require(count > 0 && count <= MAX_OBJECTS);
    std::vector<Object> objects(count);
    Limits limits;
    for (auto &object : objects) {
        object.name = in.name();
        const size_t parts = in.u32();
        require(parts > 0 && parts <= MAX_PARTS - limits.parts);
        object.parts.resize(parts);
        for (auto &part : object.parts) {
            part.name = in.name();
            in.bytes(part.offset.data(), 3 * sizeof(double));
            const size_t nv = in.u32(), nf = in.u32();
            limits.count(nv, nf);
            require(12 * (nv + nf) <= in.remaining);
            part.mesh.vertices.resize(nv);
            part.mesh.indices.resize(nf);
            in.bytes(part.mesh.vertices.data(), 12 * nv);
            in.bytes(part.mesh.indices.data(), 12 * nf);
            validate_mesh(part.offset, part.mesh);
        }
    }
    const uint32_t checksum = in.crc.checksum();
    require(in.u32() == checksum && in.remaining == 0);

    // Only validated geometry reaches the engine, including its convex hull builder.
    for (auto &object : objects) {
        auto *obj = model.add_object();
        obj->name = std::move(object.name);
        obj->input_file = path;
        for (auto &part : object.parts) {
            part.mesh.properties.resize(part.mesh.indices.size());
            TriangleMesh mesh(std::move(part.mesh));
            mesh.set_init_shift(part.offset);
            auto *volume = obj->add_volume(std::move(mesh), ModelVolumeType::MODEL_PART, false);
            volume->set_offset(part.offset);
            volume->name = std::move(part.name);
            volume->source.input_file = path;
            volume->source.object_idx = int(model.objects.size()) - 1;
            volume->source.volume_idx = int(obj->volumes.size()) - 1;
            volume->source.mesh_offset = part.offset;
        }
    }
    check_step_hulls(model);
}

} // namespace slicy
