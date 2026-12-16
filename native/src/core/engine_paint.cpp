// Painting onto the parts of an object: colours (multi-material segmentation), support enforcers / blockers and
// seam enforcers / blockers. The paint lives where Bambu Studio keeps it (TriangleSelector trees per triangle,
// stored in the FacetsAnnotation of every part), so slicing and project files treat it the same way.
//
// Rules of a session (see also slicy_core.hpp):
//   * one session at a time; paint_begin() while one is open fails with code "paint_session";
//   * no call ends a session implicitly; clear_scene(), remove_object() and slice() are refused while a session is
//     open, set_filaments() is refused in a colour session if it would remove filaments (code "paint_session");
//   * everything else is allowed: settings, printers, filaments, importing more objects, copies, moving, rotating,
//     scaling, orienting and arranging. Strokes use the transformation that the object has at the time;
//   * if the object or one of its parts is gone or got another mesh, the session is closed and the next painting
//     call fails with "paint_session".
#include "engine_impl.hpp"

#include <algorithm>
#include <array>
#include <cfloat>
#include <cmath>
#include <deque>
#include <numeric>
#include <utility>

#include "libslic3r/TriangleSelector.hpp"

namespace slicy {

using namespace Slic3r;

namespace painting {

constexpr int    KIND_COLOR    = 0;
constexpr int    KIND_SUPPORT  = 1;
constexpr int    KIND_SEAM     = 2;
constexpr int    TOOL_CIRCLE   = 0;
constexpr int    TOOL_SPHERE   = 1;
constexpr int    TOOL_TRIANGLE = 2;
// Brush radius (mm). The largest is the desktop's: the work and the undo memory of a dab grow with its area.
constexpr double RADIUS_MIN    = 0.05;
constexpr double RADIUS_MAX    = 8.;
// Facets per display chunk: a stroke only resends the chunks it changed.
constexpr int CHUNK_FACETS = 2048;
// Undo steps that a session keeps at most; their memory is limited by Engine::Impl::paint_history_limit.
constexpr size_t HISTORY_STEPS = 100;
// Bookkeeping of the allocator per heap block (about), for the memory count of the history.
constexpr size_t HEAP_BLOCK = 32;
// Samples between two stroke samples at most (the desktop follows the mouse pixel by pixel).
constexpr int MAX_SAMPLES = 512;
// Sample distance of the triangle tool, mm.
constexpr double TRIANGLE_STEP = 0.25;
// Highest paint state: the engine drops higher ones when it reads paint (one per filament it can have).
constexpr int STATE_LIMIT = int(EnforcerBlockerType::ExtruderMax);

using PaintBits = std::pair<std::vector<std::pair<int, int>>, std::vector<bool>>;

const char *paint_kind_name(int kind)
{
    switch (kind) {
    case KIND_COLOR: return "color";
    case KIND_SUPPORT: return "support";
    default: return "seam";
    }
}

FacetsAnnotation &paint_facets(ModelVolume &volume, int kind)
{
    switch (kind) {
    case KIND_COLOR: return volume.mmu_segmentation_facets;
    case KIND_SUPPORT: return volume.supported_facets;
    default: return volume.seam_facets;
    }
}

const FacetsAnnotation &paint_facets(const ModelVolume &volume, int kind)
{
    switch (kind) {
    case KIND_COLOR: return volume.mmu_segmentation_facets;
    case KIND_SUPPORT: return volume.supported_facets;
    default: return volume.seam_facets;
    }
}

// Bits in the format of TriangleSelector::serialize(), packed into words. The undo history keeps the paint of the
// facets that a stroke changed in one of these per step: a std::vector<bool> per facet costs a heap block each.
class BitStore
{
public:
    size_t size() const { return m_size; }
    void   clear()
    {
        m_words.clear();
        m_size = 0;
    }
    void release()
    {
        std::vector<uint64_t>().swap(m_words);
        m_size = 0;
    }
    void   shrink_to_fit() { m_words.shrink_to_fit(); }
    size_t heap_bytes() const { return m_words.capacity() * sizeof(uint64_t); }

    bool operator[](size_t i) const { return ((m_words[i >> 6] >> (i & 63)) & 1u) != 0; }
    void push_back(bool bit)
    {
        if ((m_size & 63) == 0)
            m_words.push_back(0);
        if (bit)
            m_words.back() |= uint64_t(1) << (m_size & 63);
        ++m_size;
    }
    void append(const BitStore &from, size_t first, size_t count)
    {
        for (size_t i = 0; i < count; ++i)
            push_back(from[first + i]);
    }
    // bits [first, first + count) equal those of `other` from other_first on
    bool equal(size_t first, const BitStore &other, size_t other_first, size_t count) const
    {
        for (size_t i = 0; i < count; ++i)
            if ((*this)[first + i] != other[other_first + i])
                return false;
        return true;
    }
    void copy_to(size_t first, size_t count, std::vector<bool> &out) const
    {
        out.resize(count);
        for (size_t i = 0; i < count; ++i)
            out[i] = (*this)[first + i];
    }

private:
    std::vector<uint64_t> m_words;
    size_t                m_size = 0;
};

// TriangleSelector with what painting needs on top: the facets that a cursor reaches, the paint of one facet as bits
// (for undo), the leaf triangle under a point and the triangle tool.
class PaintSelector : public TriangleSelector
{
public:
    explicit PaintSelector(const TriangleMesh &mesh) : TriangleSelector(mesh, 0.2f) {}

    size_t       vertex_capacity() const { return m_vertices.size(); }
    const Vec3f &vertex(int index) const { return m_vertices[size_t(index)].v; }

    bool facet_painted(int facet) const
    {
        const Triangle &tr = m_triangles[size_t(facet)];
        return tr.is_split() || tr.get_state() != EnforcerBlockerType::NONE;
    }

    // An original facet that is one triangle with the state already: select_patch() leaves it as it is, whatever part
    // of it the cursor covers.
    bool can_change(int facet, EnforcerBlockerType state) const
    {
        const Triangle &tr = m_triangles[size_t(facet)];
        return tr.is_split() || tr.get_state() != state;
    }

    // The original facets that select_patch() visits for this cursor: the same breadth-first walk from the start
    // facet over the neighbours that the cursor reaches. `stamp` has an entry per facet, `mark` is new for every call.
    void reached_facets(int start, const Cursor &cursor, std::vector<uint32_t> &stamp, uint32_t mark, std::vector<int> &out) const
    {
        out.clear();
        std::vector<int> queue{start};
        for (size_t head = 0; head < queue.size(); ++head) {
            const int facet = queue[head];
            if (stamp[size_t(facet)] == mark)
                continue;
            stamp[size_t(facet)] = mark;
            const Triangle &tr = m_triangles[size_t(facet)];
            if (cursor.vertices_inside(tr, m_vertices) == 0 && !cursor.is_pointer_in_triangle(tr, m_vertices) &&
                !cursor.is_edge_inside_cursor(tr, m_vertices))
                continue;
            out.push_back(facet);
            for (int neighbor : m_neighbors[size_t(facet)])
                if (neighbor >= 0 && cursor.is_facet_visible(neighbor, m_face_normals))
                    queue.push_back(neighbor);
        }
    }

    // Appends the paint of one original facet in the bit format of serialize(); returns the number of bits.
    template<class Bits> size_t facet_bits(int facet, Bits &out) const
    {
        const size_t size = out.size();
        append_bits(facet, out);
        return out.size() - size;
    }

    // Gives an original facet the paint that facet_bits() returned for it.
    void restore_facet(int facet, const std::vector<bool> &bits)
    {
        set_facet(facet, EnforcerBlockerType::NONE);
        if (std::find(bits.begin(), bits.end(), true) != bits.end()) {
            PaintBits data;
            data.first.emplace_back(facet, 0);
            data.second = bits;
            deserialize(data, false);
        }
        collect_garbage();
    }

    void collect_garbage()
    {
        if (2 * m_invalid_triangles > int(m_triangles.size()))
            garbage_collect();
    }

    // Leaf triangle of an original facet at p (mesh coordinates). Every level takes the child that p is least
    // outside of, so points on edges find a leaf as well.
    int leaf_at(int facet, const Vec3f &p) const
    {
        int index = facet;
        while (m_triangles[size_t(index)].is_split()) {
            const Triangle &tr         = m_triangles[size_t(index)];
            int             best       = tr.children[0];
            float           best_score = -FLT_MAX;
            for (int c = 0; c <= tr.number_of_split_sides(); ++c) {
                const int   child = tr.children[size_t(c)];
                const float score = inside_score(m_triangles[size_t(child)], p);
                if (score > best_score) {
                    best_score = score;
                    best       = child;
                }
            }
            index = best;
        }
        return index;
    }

    int state_at(int facet, const Vec3f &p) const { return int(m_triangles[size_t(leaf_at(facet, p))].get_state()); }

    // The triangle tool: paints the leaf triangle at p. Returns false if it had that state already.
    bool paint_leaf(int facet, const Vec3f &p, EnforcerBlockerType state)
    {
        const int leaf = leaf_at(facet, p);
        if (m_triangles[size_t(leaf)].get_state() == state)
            return false;
        m_triangles[size_t(leaf)].set_state(state);
        if (leaf != facet && all_leaves_are(facet, state)) {
            // one triangle again, as select_patch() would leave it
            set_facet(facet, state);
            collect_garbage();
        }
        return true;
    }

    // fn(vertex indices, state) for every leaf triangle of an original facet.
    template<class Fn> void for_each_leaf(int index, Fn &&fn) const
    {
        const Triangle &tr = m_triangles[size_t(index)];
        if (tr.is_split()) {
            for (int c = 0; c <= tr.number_of_split_sides(); ++c)
                for_each_leaf(tr.children[size_t(c)], fn);
        } else
            fn(tr.verts_idxs, int(tr.get_state()));
    }

private:
    template<class Bits> void append_bits(int index, Bits &out) const
    {
        const Triangle &tr    = m_triangles[size_t(index)];
        const int       split = tr.number_of_split_sides();
        out.push_back(split & 0b01);
        out.push_back(split & 0b10);
        if (split) {
            out.push_back(tr.special_side() & 0b01);
            out.push_back(tr.special_side() & 0b10);
            // children in reverse order, as serialize() writes them
            for (int c = split; c >= 0; --c)
                append_bits(tr.children[size_t(c)], out);
        } else {
            int n = int(tr.get_state());
            if (n >= 3) {
                out.push_back(true);
                out.push_back(true);
                n -= 3;
                while (n >= 15) {
                    for (int bit = 0; bit < 4; ++bit)
                        out.push_back(true);
                    n -= 15;
                }
                for (int bit = 0; bit < 4; ++bit)
                    out.push_back(n & (1 << bit));
            } else {
                out.push_back(n & 0b01);
                out.push_back(n & 0b10);
            }
        }
    }

    bool all_leaves_are(int index, EnforcerBlockerType state) const
    {
        const Triangle &tr = m_triangles[size_t(index)];
        if (!tr.is_split())
            return tr.get_state() == state;
        for (int c = 0; c <= tr.number_of_split_sides(); ++c)
            if (!all_leaves_are(tr.children[size_t(c)], state))
                return false;
        return true;
    }

    // Smallest barycentric coordinate of p (projected onto the plane of the triangle).
    float inside_score(const Triangle &tr, const Vec3f &p) const
    {
        const Vec3f &a = m_vertices[size_t(tr.verts_idxs[0])].v;
        const Vec3f  v0 = m_vertices[size_t(tr.verts_idxs[1])].v - a;
        const Vec3f  v1 = m_vertices[size_t(tr.verts_idxs[2])].v - a;
        const Vec3f  v2 = p - a;
        const float  d00 = v0.dot(v0), d01 = v0.dot(v1), d11 = v1.dot(v1), d20 = v2.dot(v0), d21 = v2.dot(v1);
        const float  denom = d00 * d11 - d01 * d01;
        if (!(denom > 0.f))
            return -FLT_MAX;
        const float v = (d11 * d20 - d01 * d21) / denom;
        const float w = (d00 * d21 - d01 * d20) / denom;
        return std::min({1.f - v - w, v, w});
    }
};

// Bounding volume hierarchy over the facets of a mesh, for picking. About 12 bytes per facet; the generic AABB tree of
// the engine needs about ten times as much, too much for a phone with a mesh of a million triangles.
class FacetTree
{
public:
    void build(const indexed_triangle_set &its)
    {
        constexpr int32_t LEAF = 8;
        const size_t      n    = its.indices.size();
        m_order.resize(n);
        std::iota(m_order.begin(), m_order.end(), 0);
        m_nodes.clear();
        m_margin = 0.;
        if (n == 0)
            return;
        std::vector<Vec3f> centroid(n);
        for (size_t i = 0; i < n; ++i) {
            const stl_triangle_vertex_indices &f = its.indices[i];
            centroid[i] = (its.vertices[size_t(f[0])] + its.vertices[size_t(f[1])] + its.vertices[size_t(f[2])]) / 3.f;
        }
        m_nodes.reserve(n / 2 + 2);
        m_nodes.push_back(Node{});
        struct Task
        {
            int32_t node, first, count;
        };
        std::vector<Task> tasks{{0, 0, int32_t(n)}};
        while (!tasks.empty()) {
            const Task task = tasks.back();
            tasks.pop_back();
            int  axis  = 0;
            bool split = task.count > LEAF;
            if (split) {
                Vec3f lo = Vec3f::Constant(FLT_MAX), hi = Vec3f::Constant(-FLT_MAX);
                for (int32_t i = task.first; i < task.first + task.count; ++i) {
                    lo = lo.cwiseMin(centroid[size_t(m_order[size_t(i)])]);
                    hi = hi.cwiseMax(centroid[size_t(m_order[size_t(i)])]);
                }
                const Vec3f extent = hi - lo;
                if (extent.y() > extent[axis])
                    axis = 1;
                if (extent.z() > extent[axis])
                    axis = 2;
                split = extent[axis] > 0.f;
            }
            if (!split) {
                m_nodes[size_t(task.node)].first = task.first;
                m_nodes[size_t(task.node)].count = task.count;
                continue;
            }
            const int32_t mid = task.first + task.count / 2;
            std::nth_element(m_order.begin() + task.first, m_order.begin() + mid, m_order.begin() + task.first + task.count,
                             [&centroid, axis](int32_t a, int32_t b) { return centroid[size_t(a)][axis] < centroid[size_t(b)][axis]; });
            const int32_t child = int32_t(m_nodes.size());
            m_nodes.push_back(Node{});
            m_nodes.push_back(Node{});
            m_nodes[size_t(task.node)].first = child;
            m_nodes[size_t(task.node)].count = 0;
            tasks.push_back({child, task.first, mid - task.first});
            tasks.push_back({child + 1, mid, task.first + task.count - mid});
        }
        // bounds; children come after their parents
        for (size_t i = m_nodes.size(); i-- > 0;) {
            Node &node = m_nodes[i];
            Vec3f lo   = Vec3f::Constant(FLT_MAX), hi = Vec3f::Constant(-FLT_MAX);
            if (node.count > 0) {
                for (int32_t k = node.first; k < node.first + node.count; ++k)
                    for (int corner = 0; corner < 3; ++corner) {
                        const Vec3f &v = its.vertices[size_t(its.indices[size_t(m_order[size_t(k)])][corner])];
                        lo             = lo.cwiseMin(v);
                        hi             = hi.cwiseMax(v);
                    }
            } else {
                const Node &a = m_nodes[size_t(node.first)], &b = m_nodes[size_t(node.first + 1)];
                for (int k = 0; k < 3; ++k) {
                    lo[k] = std::min(a.lo[k], b.lo[k]);
                    hi[k] = std::max(a.hi[k], b.hi[k]);
                }
            }
            for (int k = 0; k < 3; ++k) {
                node.lo[k] = lo[k];
                node.hi[k] = hi[k];
            }
        }
        // The boxes are tested a little larger than they are, so that a ray along the side of a box enters it: an edge
        // of the mesh seen straight from above or from the side is hit, as the facet test accepts hits on facet edges.
        double size = 0.;
        for (int k = 0; k < 3; ++k)
            size = std::max({size, std::abs(double(m_nodes.front().lo[k])), std::abs(double(m_nodes.front().hi[k]))});
        m_margin = 1e-6 * (1. + size);
    }

    // Closest facet that the ray (mesh coordinates) hits from the front at a ray parameter in (0, t); t is updated.
    // Returns -1 if there is none.
    int intersect(const indexed_triangle_set &its, const Vec3d &origin, const Vec3d &dir, double &t) const
    {
        if (m_nodes.empty())
            return -1;
        // a direction without (or with a vanishing) component along an axis: the ray stays at its coordinate there
        bool  parallel[3];
        Vec3d inv = Vec3d::Zero();
        for (int k = 0; k < 3; ++k) {
            parallel[k] = !(std::abs(dir[k]) > 1e-200);
            if (!parallel[k])
                inv[k] = 1. / dir[k];
        }
        auto enter = [&](const Node &node, double &t_enter) {
            double t0 = 0., t1 = t;
            for (int k = 0; k < 3; ++k) {
                const double lo = double(node.lo[k]) - m_margin, hi = double(node.hi[k]) + m_margin;
                if (parallel[k]) {
                    if (origin[k] < lo || origin[k] > hi)
                        return false;
                    continue;
                }
                double a = (lo - origin[k]) * inv[k];
                double b = (hi - origin[k]) * inv[k];
                if (a > b)
                    std::swap(a, b);
                t0 = std::max(t0, a);
                t1 = std::min(t1, b);
                if (t0 > t1)
                    return false;
            }
            t_enter = t0;
            return true;
        };
        int                  best = -1;
        std::vector<int32_t> stack;
        stack.reserve(64);
        double t_root = 0.;
        if (enter(m_nodes.front(), t_root))
            stack.push_back(0);
        while (!stack.empty()) {
            const Node &node = m_nodes[size_t(stack.back())];
            stack.pop_back();
            if (node.count > 0) {
                for (int32_t k = node.first; k < node.first + node.count; ++k) {
                    double hit_t = 0.;
                    if (hit_front(its, m_order[size_t(k)], origin, dir, hit_t) && hit_t > 0. && hit_t < t) {
                        t    = hit_t;
                        best = m_order[size_t(k)];
                    }
                }
                continue;
            }
            double     ta = 0., tb = 0.;
            const bool a = enter(m_nodes[size_t(node.first)], ta);
            const bool b = enter(m_nodes[size_t(node.first + 1)], tb);
            // the nearer child is taken first
            if (a && b) {
                stack.push_back(ta <= tb ? node.first + 1 : node.first);
                stack.push_back(ta <= tb ? node.first : node.first + 1);
            } else if (a)
                stack.push_back(node.first);
            else if (b)
                stack.push_back(node.first + 1);
        }
        return best;
    }

    // Facets in the order of the tree's leaves: neighbouring entries lie close together.
    const std::vector<int32_t> &order() const { return m_order; }

    // Centre of the mesh's bounding box.
    Vec3d center() const
    {
        if (m_nodes.empty())
            return Vec3d::Zero();
        const Node &root = m_nodes.front();
        return 0.5 * Vec3d(double(root.lo[0]) + root.hi[0], double(root.lo[1]) + root.hi[1], double(root.lo[2]) + root.hi[2]);
    }

private:
    struct Node
    {
        float   lo[3] = {0.f, 0.f, 0.f}, hi[3] = {0.f, 0.f, 0.f};
        int32_t first = 0, count = 0; // count 0: inner node with the children first and first + 1
    };

    // Möller-Trumbore; only faces that look at the ray's origin count.
    static bool hit_front(const indexed_triangle_set &its, int facet, const Vec3d &origin, const Vec3d &dir, double &t)
    {
        const stl_triangle_vertex_indices &f   = its.indices[size_t(facet)];
        const Vec3d                        v0  = its.vertices[size_t(f[0])].cast<double>();
        const Vec3d                        e1  = its.vertices[size_t(f[1])].cast<double>() - v0;
        const Vec3d                        e2  = its.vertices[size_t(f[2])].cast<double>() - v0;
        const Vec3d                        pv  = dir.cross(e2);
        const double                       det = e1.dot(pv);
        // det > 0: the ray looks against the face normal
        if (!(det > 0.))
            return false;
        constexpr double tol = 1e-9; // closes cracks between neighbouring facets
        const Vec3d      tv  = origin - v0;
        const double     u   = tv.dot(pv);
        if (u < -tol * det || u > det * (1. + tol))
            return false;
        const Vec3d  qv = tv.cross(e1);
        const double v  = dir.dot(qv);
        if (v < -tol * det || u + v > det * (1. + tol))
            return false;
        t = e2.dot(qv) / det;
        return true;
    }

    std::vector<Node>    m_nodes;
    std::vector<int32_t> m_order;
    double               m_margin = 0.; // mm, see build()
};

struct PaintPart
{
    ModelVolume                         *volume = nullptr;
    ObjectID                             volume_id;
    std::shared_ptr<const TriangleMesh>  mesh; // keeps the mesh alive: the selector refers to it
    std::unique_ptr<PaintSelector>       selector;
    FacetTree                            tree;
    int                                  index       = 0; // among the model parts of the object (scene description)
    int                                  first_chunk = 0; // global id of the first display chunk
    int                                  chunk_count = 0;
    std::vector<int32_t>                 chunk_of; // facet -> global chunk id
    std::vector<uint32_t>                stamp;    // marks of reached_facets()
    uint32_t                             mark = 0;
    std::vector<bool>                    recorded; // facets that the open stroke has kept for undo
};

// An original facet that a stroke changed. Its paint is in the bits of the step: `before` bits, then (in the
// history) `after` bits, then those of the next record.
struct FacetRecord
{
    int32_t  part   = 0;
    int32_t  facet  = 0;
    uint32_t before = 0;
    uint32_t after  = 0;
};

// The paint of a whole part before and after a clear.
struct PartRecord
{
    int       part = 0;
    PaintBits before, after;
};

// One undo step: a stroke (the facets it changed) or a clear (whole parts).
struct HistoryStep
{
    std::vector<FacetRecord> facets;
    BitStore                 bits;
    std::vector<PartRecord>  parts;
    size_t                   bytes = 0; // memory of the step
};

struct RaySample
{
    bool  hit   = false;
    int   part  = -1; // index into PaintSession::parts
    int   facet = -1;
    double t    = 0.;  // ray parameter (mm, the direction has unit length)
    Vec3d origin = Vec3d::Zero(), dir = Vec3d::UnitZ(), world = Vec3d::Zero();
    Vec3f mesh   = Vec3f::Zero();
};

} // namespace painting

struct PaintSession
{
    ModelObject *object = nullptr;
    ObjectID     object_id;
    int          kind = painting::KIND_COLOR;

    std::vector<painting::PaintPart> parts;
    std::vector<int>                 chunk_revision; // per global chunk: revision of its last change
    // Display data of a revision below this one is replaced as a whole: the session began after it, or the part
    // matrices or the number of filaments (the colours that can be shown) changed after it.
    int                              base_revision = 0;
    std::vector<Transform3d>         matrices;      // part matrices of the display data
    int                              filaments = 1; // colour session: highest state that is shown as it is

    std::deque<painting::HistoryStep> undo, redo;
    size_t                            history_bytes = 0;
    size_t                            history_limit = 0;
    bool                              trimmed       = false; // steps were dropped from the history

    // the stroke in progress: the facets it changed, with the paint they had before (in stroke_bits)
    bool                               stroking = false;
    std::vector<painting::FacetRecord> stroke;
    painting::BitStore                 stroke_bits;
    bool                               has_last = false;
    painting::RaySample                last;
    int                                last_instance = -1, last_tool = -1, last_state = -1;
    double                             last_radius   = 0.;

    // scratch space for vertex numbering of the display data
    std::vector<uint32_t> vertex_stamp;
    std::vector<int32_t>  vertex_number;
    uint32_t              vertex_mark = 0;
};

void PaintSessionDeleter::operator()(PaintSession *session) const { delete session; }

namespace painting {

int object_index_of(const Model &model, const ModelObject *object)
{
    for (size_t i = 0; i < model.objects.size(); ++i)
        if (model.objects[i] == object)
            return int(i);
    return -1;
}

// The session still paints what it was opened for: its object (not another one at the same address), with the same
// parts and meshes.
bool session_matches(const PaintSession &s, const Model &model)
{
    // the object is only touched once it is known to be in the model
    if (object_index_of(model, s.object) < 0 || s.object->id() != s.object_id)
        return false;
    size_t k = 0;
    for (const ModelVolume *volume : s.object->volumes) {
        if (!volume->is_model_part())
            continue;
        if (k >= s.parts.size() || s.parts[k].volume != volume || volume->id() != s.parts[k].volume_id ||
            volume->get_mesh_shared_ptr() != s.parts[k].mesh)
            return false;
        ++k;
    }
    return k == s.parts.size();
}

// Closes a session whose object changed: its paint cannot be applied anymore. Returns true if it did.
bool drop_stale(std::unique_ptr<PaintSession, PaintSessionDeleter> &paint, const Model &model)
{
    if (!paint || session_matches(*paint, model))
        return false;
    paint.reset();
    return true;
}

// Highest colour state that is shown as it is: the number of filaments.
int shown_filaments(size_t filament_count) { return std::clamp(int(filament_count), 1, STATE_LIMIT); }

// Highest state of a kind that display data shows as it is.
int top_state(int kind, int filaments) { return kind == KIND_COLOR ? filaments : int(EnforcerBlockerType::BLOCKER); }

// The state that paint is shown with (0: not at all). Colours above the number of filaments as the last filament, as
// object_mesh() shows them; support and seam states other than enforcer and blocker are not shown.
int shown_state(int kind, int state, int top)
{
    if (state <= 0)
        return 0;
    if (state <= top)
        return state;
    return kind == KIND_COLOR ? top : 0;
}

// Highest state that a stroke accepts.
int max_paint_state(const PaintSession &s, size_t filament_count)
{
    return s.kind == KIND_COLOR ? std::min(int(filament_count), STATE_LIMIT) : int(EnforcerBlockerType::BLOCKER);
}

json session_json(const PaintSession &s, const Model &model, size_t filament_count, int revision)
{
    json out;
    out["object"]     = object_index_of(model, s.object);
    out["kind"]       = paint_kind_name(s.kind);
    out["kind_index"] = s.kind;
    out["max_state"]  = max_paint_state(s, filament_count);
    json parts        = json::array();
    for (const PaintPart &part : s.parts) {
        json item;
        item["index"]       = part.index;
        item["name"]        = part.volume->name;
        item["triangles"]   = part.mesh->its.indices.size();
        item["first_chunk"] = part.first_chunk;
        item["chunks"]      = part.chunk_count;
        parts.push_back(std::move(item));
    }
    out["parts"]    = std::move(parts);
    out["chunks"]   = s.chunk_revision.size();
    out["revision"] = revision;
    // the open stroke counts once it changed paint: it becomes an undo step when it ends
    const bool stroke_changed = s.stroking && !s.stroke.empty();
    out["can_undo"]      = !s.undo.empty() || stroke_changed;
    out["can_redo"]      = !s.redo.empty() && !stroke_changed;
    out["undo_steps"]    = s.undo.size();
    out["redo_steps"]    = s.redo.size();
    out["modified"]      = !s.undo.empty() || s.trimmed || stroke_changed;
    out["stroke"]        = s.stroking;
    out["history_bytes"] = s.history_bytes;
    out["radius_min"]    = RADIUS_MIN;
    out["radius_max"]    = RADIUS_MAX;
    return out;
}

// Heap memory of a block of `bytes` bytes.
size_t heap(size_t bytes) { return bytes == 0 ? 0 : bytes + HEAP_BLOCK; }

size_t step_bytes(const HistoryStep &step)
{
    size_t bytes = sizeof(HistoryStep) + heap(step.facets.capacity() * sizeof(FacetRecord)) + heap(step.bits.heap_bytes()) +
                   heap(step.parts.capacity() * sizeof(PartRecord));
    for (const PartRecord &r : step.parts)
        for (const PaintBits *bits : {&r.before, &r.after})
            bytes += heap(bits->first.capacity() * sizeof(bits->first.front())) + heap((bits->second.capacity() + 63) / 64 * 8);
    return bytes;
}

void push_history(PaintSession &s, HistoryStep &&step)
{
    for (const HistoryStep &r : s.redo)
        s.history_bytes -= r.bytes;
    s.redo.clear();
    step.facets.shrink_to_fit();
    step.bits.shrink_to_fit();
    step.parts.shrink_to_fit();
    step.bytes = step_bytes(step);
    s.history_bytes += step.bytes;
    s.undo.push_back(std::move(step));
    // The newest step stays, even if it alone is over the limit: the last stroke can always be undone.
    while (s.undo.size() > 1 && (s.undo.size() > HISTORY_STEPS || s.history_bytes > s.history_limit)) {
        s.history_bytes -= s.undo.front().bytes;
        s.undo.pop_front();
        s.trimmed = true;
    }
}

// Closes the stroke in progress: the facets it changed become one undo step, with their paint from before and after
// the stroke (a facet that it changed back is left out). Returns true if the stroke changed anything.
bool finish_stroke(PaintSession &s)
{
    if (!s.stroking)
        return false;
    s.stroking = false;
    s.has_last = false;
    HistoryStep step;
    BitStore    after;
    size_t      offset = 0;
    for (const FacetRecord &r : s.stroke) {
        PaintPart &part = s.parts[size_t(r.part)];
        part.recorded[size_t(r.facet)] = false;
        after.clear();
        part.selector->facet_bits(r.facet, after);
        if (after.size() != r.before || !s.stroke_bits.equal(offset, after, 0, r.before)) {
            step.facets.push_back({r.part, r.facet, r.before, uint32_t(after.size())});
            step.bits.append(s.stroke_bits, offset, r.before);
            step.bits.append(after, 0, after.size());
        }
        offset += r.before;
    }
    std::vector<FacetRecord>().swap(s.stroke);
    s.stroke_bits.release();
    if (step.facets.empty())
        return false;
    push_history(s, std::move(step));
    return true;
}

// Marks a chunk as changed; the first change of a call takes a new revision.
struct RevisionMark
{
    PaintSession &s;
    int          &counter;
    int           current = 0;

    void touch(int chunk)
    {
        if (current == 0)
            current = ++counter;
        s.chunk_revision[size_t(chunk)] = current;
    }
    bool changed() const { return current != 0; }
};

void touch_part(RevisionMark &rev, const PaintPart &part)
{
    for (int c = 0; c < part.chunk_count; ++c)
        rev.touch(part.first_chunk + c);
}

// Gives the facets and parts of a step the paint they had before it (undo) or after it (redo).
void restore(PaintSession &s, const HistoryStep &step, bool after, RevisionMark &rev)
{
    std::vector<bool> bits;
    size_t            offset = 0;
    for (const FacetRecord &r : step.facets) {
        PaintPart &part = s.parts[size_t(r.part)];
        if (after)
            step.bits.copy_to(offset + r.before, r.after, bits);
        else
            step.bits.copy_to(offset, r.before, bits);
        part.selector->restore_facet(r.facet, bits);
        rev.touch(part.chunk_of[size_t(r.facet)]);
        offset += size_t(r.before) + r.after;
    }
    for (const PartRecord &r : step.parts) {
        PaintPart &part = s.parts[size_t(r.part)];
        part.selector->deserialize(after ? r.after : r.before, true);
        touch_part(rev, part);
    }
}

// Mesh <-> plate transformation of a part for one copy.
struct PartFrame
{
    Transform3d trafo;        // mesh -> plate
    Transform3d no_translate; // the same without the translation
    Transform3d inverse;      // plate -> mesh
    Matrix3d    normal;       // mesh normals -> plate normals
};

std::vector<PartFrame> frames_of(const PaintSession &s, const Transform3d &instance)
{
    std::vector<PartFrame> out;
    out.reserve(s.parts.size());
    for (const PaintPart &part : s.parts) {
        PartFrame f;
        f.trafo                    = instance * part.volume->get_matrix();
        f.no_translate             = f.trafo;
        f.no_translate.translation() = Vec3d::Zero();
        f.inverse                  = f.trafo.inverse();
        f.normal                   = f.trafo.linear().inverse().transpose();
        out.push_back(f);
    }
    return out;
}

// Closest part surface that the ray (plate coordinates, unit direction) hits from outside.
RaySample cast_ray(const PaintSession &s, const std::vector<PartFrame> &frames, const Vec3d &origin, const Vec3d &dir)
{
    RaySample out;
    out.origin  = origin;
    out.dir     = dir;
    double best = DBL_MAX;
    for (size_t i = 0; i < s.parts.size(); ++i) {
        const PaintPart &part = s.parts[i];
        const Vec3d      o    = frames[i].inverse * origin;
        const Vec3d      d    = frames[i].inverse.linear() * dir;
        double           t    = best;
        const int        f    = part.tree.intersect(part.mesh->its, o, d, t);
        if (f >= 0 && t < best) {
            best      = t;
            out.hit   = true;
            out.part  = int(i);
            out.facet = f;
            out.t     = t;
            out.world = origin + t * dir;
            out.mesh  = (o + t * d).cast<float>();
        }
    }
    return out;
}

const ModelInstance &paint_instance(const PaintSession &s, int instance_index)
{
    if (instance_index < 0 || size_t(instance_index) >= s.object->instances.size())
        throw Error("Invalid copy index");
    return *s.object->instances[size_t(instance_index)];
}

void read_ray(const double *ray, Vec3d &origin, Vec3d &dir)
{
    for (int k = 0; k < 6; ++k)
        if (!std::isfinite(ray[k]))
            throw Error("Invalid ray");
    origin = Vec3d(ray[0], ray[1], ray[2]);
    dir    = Vec3d(ray[3], ray[4], ray[5]);
    if (!(dir.norm() > 1e-12))
        throw Error("Invalid ray");
    dir.normalize();
}

PaintHit describe_hit(const PaintSession &s, const std::vector<PartFrame> &frames, const RaySample &sample, bool changed, int revision)
{
    PaintHit out;
    out.changed  = changed;
    out.revision = revision;
    if (!sample.hit)
        return out;
    const PaintPart &part = s.parts[size_t(sample.part)];
    out.hit               = true;
    out.part              = part.index;
    out.facet             = sample.facet;
    // as the display data shows it
    out.state = shown_state(s.kind, part.selector->state_at(sample.facet, sample.mesh), top_state(s.kind, s.filaments));
    const stl_triangle_vertex_indices &f = part.mesh->its.indices[size_t(sample.facet)];
    const Vec3d a = part.mesh->its.vertices[size_t(f[0])].cast<double>();
    const Vec3d n = (part.mesh->its.vertices[size_t(f[1])].cast<double>() - a).cross(part.mesh->its.vertices[size_t(f[2])].cast<double>() - a);
    // the inverse transpose keeps the normal pointing out of the part, mirrored or not
    Vec3d normal = frames[size_t(sample.part)].normal * n;
    if (normal.norm() > 0.)
        normal.normalize();
    const Vec3d object_point = part.volume->get_matrix() * sample.mesh.cast<double>();
    for (int k = 0; k < 3; ++k) {
        out.point[k]        = sample.world[k];
        out.normal[k]       = normal[k];
        out.object_point[k] = object_point[k];
    }
    return out;
}

// Applies stroke samples to the selectors. One painter per paint_stroke() call.
class Painter
{
public:
    Painter(PaintSession &s, const std::vector<PartFrame> &frames, int tool, double radius, int state, RevisionMark &rev)
        : s(s), frames(frames), tool(tool), radius(radius), state(EnforcerBlockerType(state)), rev(rev)
    {}

    // Paints from the last sample of the stroke (if any) to `cur`.
    void paint_to(const RaySample &cur)
    {
        std::vector<RaySample> path;
        size_t              fresh = 0; // path[0] was painted by the previous sample
        if (s.has_last) {
            path.push_back(s.last);
            fill_between(s.last, cur, path);
            fresh = 1;
        }
        path.push_back(cur);
        if (tool == TOOL_TRIANGLE) {
            for (size_t i = fresh; i < path.size(); ++i)
                if (path[i].hit)
                    paint_triangle(path[i]);
            return;
        }
        // runs of samples on the same part are connected
        for (size_t i = 0; i < path.size();) {
            if (!path[i].hit) {
                ++i;
                continue;
            }
            size_t j = i + 1;
            while (j < path.size() && path[j].hit && path[j].part == path[i].part)
                ++j;
            if (j - i == 1) {
                if (i >= fresh)
                    dab(path[i]);
            } else
                connect(path, i, j);
            i = j;
        }
    }

private:
    // Samples between two stroke samples, close enough that the connection follows the surface.
    void fill_between(const RaySample &a, const RaySample &b, std::vector<RaySample> &out) const
    {
        const double step = tool == TOOL_TRIANGLE ? TRIANGLE_STEP : radius / 2.;
        double       distance;
        if (a.hit && b.hit)
            distance = (b.world - a.world).norm();
        else {
            double depth;
            if (a.hit)
                depth = a.t;
            else if (b.hit)
                depth = b.t;
            else
                depth = (frames.front().trafo * s.parts.front().tree.center() - a.origin).norm();
            distance = ((b.origin + depth * b.dir) - (a.origin + depth * a.dir)).norm();
        }
        if (!std::isfinite(distance))
            return;
        const int n = int(std::clamp(std::ceil(distance / step), 1., double(MAX_SAMPLES)));
        for (int k = 1; k < n; ++k) {
            const double f = double(k) / double(n);
            Vec3d        d = a.dir + f * (b.dir - a.dir);
            if (!(d.norm() > 1e-12))
                continue;
            out.push_back(cast_ray(s, frames, a.origin + f * (b.origin - a.origin), d.normalized()));
        }
    }

    // Connects the samples [first, last) of one part with capsules along a simplified path, as the desktop does.
    void connect(const std::vector<RaySample> &path, size_t first, size_t last)
    {
        std::vector<char> keep(last - first, 0);
        keep.front() = keep.back() = 1;
        simplify(path, first, last - 1, radius / 10., keep, first);
        size_t prev = first;
        for (size_t i = first + 1; i < last; ++i) {
            if (!keep[i - first])
                continue;
            capsule(path[prev], path[i]);
            prev = i;
        }
    }

    // Douglas-Peucker on the plate positions.
    static void simplify(const std::vector<RaySample> &path, size_t a, size_t b, double tolerance, std::vector<char> &keep, size_t base)
    {
        std::vector<std::pair<size_t, size_t>> todo{{a, b}};
        while (!todo.empty()) {
            const auto [i, j] = todo.back();
            todo.pop_back();
            if (j <= i + 1)
                continue;
            const Vec3d p = path[i].world, q = path[j].world;
            const Vec3d d = q - p;
            const double len2 = d.squaredNorm();
            double worst = -1.;
            size_t at    = i;
            for (size_t k = i + 1; k < j; ++k) {
                const Vec3d  v = path[k].world - p;
                const double f = len2 > 0. ? std::clamp(v.dot(d) / len2, 0., 1.) : 0.;
                const double e = (v - f * d).norm();
                if (e > worst) {
                    worst = e;
                    at    = k;
                }
            }
            if (worst > tolerance) {
                keep[at - base] = 1;
                todo.emplace_back(i, at);
                todo.emplace_back(at, j);
            }
        }
    }

    TriangleSelector::CursorType cursor_type() const { return tool == TOOL_SPHERE ? TriangleSelector::SPHERE : TriangleSelector::CIRCLE; }

    // A point of the camera (mesh coordinates) for the cursor: it only gives the view direction.
    Vec3f camera(const RaySample &sample) const
    {
        const Vec3d d = (frames[size_t(sample.part)].inverse.linear() * sample.dir).normalized();
        return (sample.mesh.cast<double>() - d).cast<float>();
    }

    void dab(const RaySample &a)
    {
        const PartFrame &frame = frames[size_t(a.part)];
        apply(a.part, a.facet,
              TriangleSelector::SinglePointCursor::cursor_factory(a.mesh, camera(a), float(radius), cursor_type(), frame.trafo,
                                                                  TriangleSelector::ClippingPlane()),
              frame.no_translate);
    }

    void capsule(const RaySample &a, const RaySample &b)
    {
        if (a.mesh == b.mesh) {
            dab(b);
            return;
        }
        const PartFrame &frame = frames[size_t(a.part)];
        apply(a.part, a.facet,
              TriangleSelector::DoublePointCursor::cursor_factory(a.mesh, b.mesh, camera(a), float(radius), cursor_type(), frame.trafo,
                                                                  TriangleSelector::ClippingPlane()),
              frame.no_translate);
    }

    // A facet changed: its chunk is to be shown anew, and at its first change in the stroke the paint it had before
    // (bits [offset, offset + count) of `bits`) is kept for undo. A facet that does not change costs no memory.
    void changed(int part_index, int facet, const BitStore &bits, size_t offset, size_t count)
    {
        PaintPart &part = s.parts[size_t(part_index)];
        rev.touch(part.chunk_of[size_t(facet)]);
        if (part.recorded[size_t(facet)])
            return;
        part.recorded[size_t(facet)] = true;
        s.stroke.push_back({part_index, facet, uint32_t(count), 0});
        s.stroke_bits.append(bits, offset, count);
    }

    // The facets that the cursor reaches and can change keep their paint in `before` while select_patch() paints;
    // those whose paint differs afterwards are the ones it changed.
    void apply(int part_index, int start, std::unique_ptr<TriangleSelector::Cursor> cursor, const Transform3d &no_translate)
    {
        PaintPart     &part = s.parts[size_t(part_index)];
        PaintSelector &sel  = *part.selector;
        sel.reached_facets(start, *cursor, part.stamp, ++part.mark, reached);
        candidates.clear();
        before.clear();
        for (int facet : reached)
            if (sel.can_change(facet, state)) {
                candidates.emplace_back(facet, before.size());
                sel.facet_bits(facet, before);
            }
        sel.select_patch(start, std::move(cursor), state, no_translate, true);
        for (size_t k = 0; k < candidates.size(); ++k) {
            const auto [facet, offset] = candidates[k];
            const size_t count         = (k + 1 < candidates.size() ? candidates[k + 1].second : before.size()) - offset;
            after.clear();
            if (sel.facet_bits(facet, after) != count || !before.equal(offset, after, 0, count))
                changed(part_index, facet, before, offset, count);
        }
    }

    void paint_triangle(const RaySample &a)
    {
        PaintPart &part = s.parts[size_t(a.part)];
        before.clear();
        part.selector->facet_bits(a.facet, before);
        if (part.selector->paint_leaf(a.facet, a.mesh, state))
            changed(a.part, a.facet, before, 0, before.size());
    }

    PaintSession                       &s;
    const std::vector<PartFrame>       &frames;
    int                                 tool;
    double                              radius;
    EnforcerBlockerType                 state;
    RevisionMark                       &rev;
    std::vector<int>                    reached;
    std::vector<std::pair<int, size_t>> candidates; // facet, first bit in `before`
    BitStore                            before, after;
};

// Writes painted triangles into PaintData.
class DisplayWriter
{
public:
    // top: highest state that is shown as it is (see shown_state())
    DisplayWriter(PaintData &out, int kind, int top) : out(out), kind(kind), top(top) { buckets.resize(size_t(top) + 1); }

    // One chunk of a session part; `list_empty` lists it even without paint (it replaces what the app has).
    void chunk(PaintSession &s, const PaintPart &part, const Transform3d &matrix, int local, bool list_empty)
    {
        const PaintSelector        &sel   = *part.selector;
        const std::vector<int32_t> &order = part.tree.order();
        const int                   begin = local * CHUNK_FACETS;
        const int                   end   = std::min(int(order.size()), begin + CHUNK_FACETS);
        for (int st : used)
            buckets[size_t(st)].clear();
        used.clear();
        for (int i = begin; i < end; ++i) {
            const int facet = order[size_t(i)];
            if (!sel.facet_painted(facet))
                continue;
            sel.for_each_leaf(facet, [this](const std::array<int, 3> &v, int st) {
                const int shown = shown_state(kind, st, top);
                if (shown == 0)
                    return;
                std::vector<int> &bucket = buckets[size_t(shown)];
                if (bucket.empty())
                    used.push_back(shown);
                bucket.insert(bucket.end(), v.begin(), v.end());
            });
        }
        const int id = part.first_chunk + local;
        if (used.empty() && !list_empty)
            return;
        std::sort(used.begin(), used.end());
        if (s.vertex_stamp.size() < sel.vertex_capacity()) {
            s.vertex_stamp.resize(sel.vertex_capacity(), 0);
            s.vertex_number.resize(sel.vertex_capacity(), 0);
        }
        const uint32_t mark         = ++s.vertex_mark;
        const int      first_vertex = int(out.positions.size() / 3);
        const bool     flip         = matrix.linear().determinant() < 0.;
        auto           number       = [&](int v) {
            if (s.vertex_stamp[size_t(v)] != mark) {
                s.vertex_stamp[size_t(v)]  = mark;
                s.vertex_number[size_t(v)] = int32_t(out.positions.size() / 3);
                const Vec3d p              = matrix * sel.vertex(v).cast<double>();
                out.positions.push_back(float(p.x()));
                out.positions.push_back(float(p.y()));
                out.positions.push_back(float(p.z()));
            }
            return uint32_t(s.vertex_number[size_t(v)]);
        };
        for (int st : used) {
            const std::vector<int> &tri         = buckets[size_t(st)];
            const int               first_index = int(out.indices.size());
            for (size_t k = 0; k + 2 < tri.size(); k += 3) {
                const uint32_t a = number(tri[k]), b = number(tri[k + 1]), c = number(tri[k + 2]);
                out.indices.push_back(a);
                out.indices.push_back(flip ? c : b);
                out.indices.push_back(flip ? b : c);
            }
            out.ranges.insert(out.ranges.end(), {id, kind, st, first_index, int(out.indices.size()) - first_index});
        }
        out.chunks.insert(out.chunks.end(), {id, first_vertex, int(out.positions.size() / 3) - first_vertex});
    }

private:
    PaintData                    &out;
    int                           kind;
    int                           top;
    std::vector<std::vector<int>> buckets; // per shown state: vertex indices of leaf triangles
    std::vector<int>              used;
};

} // namespace painting

using namespace painting;

json paint_kinds(const ModelVolume &volume)
{
    json out;
    for (int kind = KIND_COLOR; kind <= KIND_SEAM; ++kind)
        out[paint_kind_name(kind)] = !paint_facets(volume, kind).empty();
    return out;
}

json paint_session_json(const PaintSession *session, const Model &model)
{
    if (session == nullptr || !session_matches(*session, model))
        return nullptr;
    json out;
    out["object"] = object_index_of(model, session->object);
    out["kind"]   = paint_kind_name(session->kind);
    return out;
}

bool paint_hides_colors(const PaintSession *session, const Model &model, const ModelObject *object)
{
    return session != nullptr && session->kind == KIND_COLOR && session->object == object && session_matches(*session, model);
}

void Engine::Impl::refuse_while_painting()
{
    drop_stale(paint, model);
    if (paint)
        throw Error("Not possible while painting. Apply or cancel the painting first.", "paint_session");
}

void Engine::Impl::refuse_fewer_filaments(size_t count)
{
    drop_stale(paint, model);
    if (paint && paint->kind == KIND_COLOR && count < filament_count())
        throw Error("Filaments cannot be removed while painting colours. Apply or cancel the painting first.", "paint_session");
}

PaintSession &Engine::Impl::live_paint()
{
    if (!paint)
        throw Error("No painting session is open.", "paint_session");
    if (drop_stale(paint, model))
        throw Error("The painted object has changed; the painting session was closed.", "paint_session");
    PaintSession &s = *paint;
    // The display data follows the part matrices and, in a colour session, the number of filaments (the colours it
    // shows): when they changed, it is all to be sent again, under a new revision that every caller sees.
    bool outdated = false;
    for (size_t i = 0; i < s.parts.size(); ++i) {
        const Transform3d &matrix = s.parts[i].volume->get_matrix();
        if (!(matrix.matrix() == s.matrices[i].matrix())) {
            s.matrices[i] = matrix;
            outdated      = true;
        }
    }
    const int filaments = shown_filaments(filament_count());
    if (s.kind == KIND_COLOR && filaments != s.filaments) {
        s.filaments = filaments;
        outdated    = true;
    }
    if (outdated)
        s.base_revision = ++paint_revision;
    return s;
}

std::string Engine::paint_begin(int object_index, int kind)
{
    p->require_init();
    drop_stale(p->paint, p->model);
    if (p->paint)
        throw Error("A painting session is already open.", "paint_session");
    if (kind < KIND_COLOR || kind > KIND_SEAM)
        throw Error("Invalid paint kind");
    ModelObject *obj = p->object_at(object_index);

    std::unique_ptr<PaintSession, PaintSessionDeleter> session(new PaintSession());
    session->object        = obj;
    session->object_id     = obj->id();
    session->kind          = kind;
    session->filaments     = shown_filaments(p->filament_count());
    session->history_limit = p->paint_history_limit;
    int part_index = 0, chunks = 0;
    for (ModelVolume *volume : obj->volumes) {
        if (!volume->is_model_part())
            continue;
        PaintPart part;
        part.volume    = volume;
        part.volume_id = volume->id();
        part.mesh      = volume->get_mesh_shared_ptr();
        part.index     = part_index++;
        part.selector  = std::make_unique<PaintSelector>(*part.mesh);
        part.selector->deserialize(paint_facets(*volume, kind).get_data(), false);
        part.tree.build(part.mesh->its);
        const int n      = int(part.mesh->its.indices.size());
        part.first_chunk = chunks;
        part.chunk_count = (n + CHUNK_FACETS - 1) / CHUNK_FACETS;
        chunks += part.chunk_count;
        part.chunk_of.resize(size_t(n));
        const std::vector<int32_t> &order = part.tree.order();
        for (int i = 0; i < n; ++i)
            part.chunk_of[size_t(order[size_t(i)])] = part.first_chunk + i / CHUNK_FACETS;
        part.stamp.assign(size_t(n), 0);
        part.recorded.assign(size_t(n), false);
        session->matrices.push_back(volume->get_matrix());
        session->parts.push_back(std::move(part));
    }
    if (session->parts.empty())
        throw Error("The object has no parts to paint");
    session->base_revision = ++p->paint_revision;
    session->chunk_revision.assign(size_t(chunks), session->base_revision);
    p->paint = std::move(session);
    return session_json(*p->paint, p->model, p->filament_count(), p->paint_revision).dump();
}

bool Engine::paint_end(bool apply)
{
    p->require_init();
    if (!p->paint)
        return false;
    if (!apply) {
        p->paint.reset();
        return false;
    }
    PaintSession &s = p->live_paint();
    finish_stroke(s);
    bool changed = false;
    for (PaintPart &part : s.parts)
        changed = paint_facets(*part.volume, s.kind).set(*part.selector) || changed;
    const int kind = s.kind;
    p->paint.reset();
    if (changed) {
        p->invalidate_slice();
        if (kind == KIND_COLOR)
            p->place_wipe_tower(); // the colours may need more filaments than before
    }
    return changed;
}

PaintHit Engine::paint_hover(int instance_index, const double ray[6])
{
    p->require_init();
    PaintSession        &s    = p->live_paint();
    const ModelInstance &inst = paint_instance(s, instance_index);
    Vec3d                origin, dir;
    read_ray(ray, origin, dir);
    const std::vector<PartFrame> frames = frames_of(s, inst.get_matrix());
    return describe_hit(s, frames, cast_ray(s, frames, origin, dir), false, p->paint_revision);
}

PaintHit Engine::paint_stroke(int instance_index, const std::vector<double> &rays, int tool, double radius, int state, bool start)
{
    p->require_init();
    PaintSession        &s    = p->live_paint();
    const ModelInstance &inst = paint_instance(s, instance_index);
    if (tool < TOOL_CIRCLE || tool > TOOL_TRIANGLE)
        throw Error("Invalid paint tool");
    if (tool != TOOL_TRIANGLE && !(radius >= RADIUS_MIN && radius <= RADIUS_MAX))
        throw Error("Invalid brush radius");
    if (state < 0 || state > max_paint_state(s, p->filament_count()))
        throw Error("Invalid paint state");
    if (rays.empty() || rays.size() % 6 != 0)
        throw Error("Invalid ray");
    std::vector<std::pair<Vec3d, Vec3d>> samples(rays.size() / 6);
    for (size_t i = 0; i < samples.size(); ++i)
        read_ray(rays.data() + 6 * i, samples[i].first, samples[i].second);
    if (tool == TOOL_TRIANGLE)
        radius = 0.;

    // a new gesture: a stroke that is still open ends here, even if its end was not reported
    if (start)
        finish_stroke(s);
    if (!s.stroking) {
        s.stroking = true;
        s.has_last = false;
    }
    // a sample with another brush starts a new line within the same stroke
    if (s.has_last && (s.last_instance != instance_index || s.last_tool != tool || s.last_radius != radius || s.last_state != state))
        s.has_last = false;

    const std::vector<PartFrame> frames = frames_of(s, inst.get_matrix());
    RevisionMark                 rev{s, p->paint_revision};
    Painter                      painter(s, frames, tool, radius, state, rev);
    RaySample                    cur;
    for (const auto &[origin, dir] : samples) {
        cur = cast_ray(s, frames, origin, dir);
        painter.paint_to(cur);
        s.last          = cur;
        s.has_last      = true;
        s.last_instance = instance_index;
        s.last_tool     = tool;
        s.last_radius   = radius;
        s.last_state    = state;
    }
    return describe_hit(s, frames, cur, rev.changed(), p->paint_revision);
}

bool Engine::paint_stroke_end()
{
    p->require_init();
    return finish_stroke(p->live_paint());
}

bool Engine::paint_undo()
{
    p->require_init();
    PaintSession &s = p->live_paint();
    finish_stroke(s);
    if (s.undo.empty())
        return false;
    HistoryStep step = std::move(s.undo.back());
    s.undo.pop_back();
    RevisionMark rev{s, p->paint_revision};
    restore(s, step, false, rev);
    s.redo.push_back(std::move(step));
    return true;
}

bool Engine::paint_redo()
{
    p->require_init();
    PaintSession &s = p->live_paint();
    finish_stroke(s);
    if (s.redo.empty())
        return false;
    HistoryStep step = std::move(s.redo.back());
    s.redo.pop_back();
    RevisionMark rev{s, p->paint_revision};
    restore(s, step, true, rev);
    s.undo.push_back(std::move(step));
    return true;
}

bool Engine::paint_clear()
{
    p->require_init();
    PaintSession &s = p->live_paint();
    finish_stroke(s);
    HistoryStep  step;
    RevisionMark rev{s, p->paint_revision};
    for (size_t i = 0; i < s.parts.size(); ++i) {
        PaintPart &part = s.parts[i];
        PartRecord r;
        r.part   = int(i);
        r.before = part.selector->serialize();
        if (r.before.first.empty())
            continue;
        r.before.first.shrink_to_fit();
        r.before.second.shrink_to_fit();
        part.selector->reset();
        touch_part(rev, part);
        step.parts.push_back(std::move(r));
    }
    if (step.parts.empty())
        return false;
    push_history(s, std::move(step));
    return true;
}

std::string Engine::paint_state_json()
{
    p->require_init();
    if (!p->paint)
        return "null";
    PaintSession &s = p->live_paint();
    return session_json(s, p->model, p->filament_count(), p->paint_revision).dump();
}

PaintData Engine::paint_display(int since)
{
    p->require_init();
    PaintSession &s = p->live_paint();
    // a revision from before the base, or one that was never given out: everything
    const bool full = since < s.base_revision || since > p->paint_revision;

    PaintData out;
    out.revision = p->paint_revision;
    out.full     = full;
    DisplayWriter writer(out, s.kind, top_state(s.kind, s.filaments));
    for (size_t i = 0; i < s.parts.size(); ++i) {
        const PaintPart &part = s.parts[i];
        for (int c = 0; c < part.chunk_count; ++c)
            if (full || s.chunk_revision[size_t(part.first_chunk + c)] > since)
                writer.chunk(s, part, s.matrices[i], c, !full);
    }
    return out;
}

PaintData Engine::object_paint(int object_index, int kind) const
{
    p->require_init();
    const ModelObject *obj = p->object_at(object_index);
    if (kind < -1 || kind > KIND_SEAM)
        throw Error("Invalid paint kind");
    const int filaments = shown_filaments(p->filament_count());
    PaintData out;
    out.revision   = p->paint_revision;
    out.full       = true;
    int part_index = 0;
    for (const ModelVolume *volume : obj->volumes) {
        if (!volume->is_model_part())
            continue;
        const int          index        = part_index++;
        const int          first_vertex = int(out.positions.size() / 3);
        const Transform3d &matrix       = volume->get_matrix();
        const bool         flip         = matrix.linear().determinant() < 0.;
        for (int k = KIND_COLOR; k <= KIND_SEAM; ++k) {
            const FacetsAnnotation &facets = paint_facets(*volume, k);
            if ((kind >= 0 && k != kind) || facets.empty())
                continue;
            TriangleSelector selector(volume->mesh());
            selector.deserialize(facets.get_data(), false);
            std::vector<indexed_triangle_set> per_state;
            selector.get_facets(per_state);
            // one range per state as it is shown (several stored states can be shown as one)
            const int top = top_state(k, filaments);
            for (int shown = 1; shown <= top; ++shown) {
                const int first_index = int(out.indices.size());
                for (size_t st = 1; st < per_state.size(); ++st) {
                    const indexed_triangle_set &its = per_state[st];
                    if (its.indices.empty() || shown_state(k, int(st), top) != shown)
                        continue;
                    const uint32_t base = uint32_t(out.positions.size() / 3);
                    for (const stl_vertex &v : its.vertices) {
                        const Vec3d w = matrix * v.cast<double>();
                        out.positions.push_back(float(w.x()));
                        out.positions.push_back(float(w.y()));
                        out.positions.push_back(float(w.z()));
                    }
                    for (const stl_triangle_vertex_indices &f : its.indices) {
                        out.indices.push_back(base + uint32_t(f[0]));
                        out.indices.push_back(base + uint32_t(f[flip ? 2 : 1]));
                        out.indices.push_back(base + uint32_t(f[flip ? 1 : 2]));
                    }
                }
                if (int(out.indices.size()) > first_index)
                    out.ranges.insert(out.ranges.end(), {index, k, shown, first_index, int(out.indices.size()) - first_index});
            }
        }
        // one chunk per painted part, whatever kinds it carries
        if (int(out.positions.size() / 3) > first_vertex)
            out.chunks.insert(out.chunks.end(), {index, first_vertex, int(out.positions.size() / 3) - first_vertex});
    }
    return out;
}

} // namespace slicy
