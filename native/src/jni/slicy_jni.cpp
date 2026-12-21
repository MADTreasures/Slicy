// JNI bridge between the Android app (class io.github.madtreasures.slicy.engine.NativeEngine)
// and the slicing core (slicy_core.hpp).
//
// The app calls the engine from one dedicated thread. Progress callbacks may arrive on
// worker threads of the engine, so they attach to the Java VM when needed.
#include <jni.h>

#include <cstring>
#include <memory>
#include <new>
#include <string>
#include <vector>

#include "slicy_core.hpp"

namespace {

const char *const kEngineClass    = "io/github/madtreasures/slicy/engine/NativeEngine";
const char *const kExceptionClass = "io/github/madtreasures/slicy/engine/EngineException";
const char *const kMeshClass      = "io/github/madtreasures/slicy/engine/MeshData";
const char *const kToolpathClass  = "io/github/madtreasures/slicy/engine/ToolpathData";
const char *const kListenerClass  = "io/github/madtreasures/slicy/engine/ProgressListener";

JavaVM   *g_vm              = nullptr;
jclass    g_exception_class = nullptr;
jmethodID g_exception_ctor  = nullptr;
jclass    g_mesh_class      = nullptr;
jmethodID g_mesh_ctor       = nullptr;
jclass    g_toolpath_class  = nullptr;
jmethodID g_toolpath_ctor   = nullptr;
jmethodID g_listener_method = nullptr;

// The engine lives as long as the process and is never destroyed on purpose. At the end of a
// process its destructor would run among those of libslic3r's own static objects, in an order
// that libslic3r is not made for: a model that is released then asks a helper thread to remove
// its backup, and that thread is gone already.
slicy::Engine *g_engine = nullptr;

// The Android NDK and the JDK declare a few things slightly differently. The bridge is also
// built for the PC, where the tests run the engine in a desktop Java VM.
jint attach_current_thread(JNIEnv **env)
{
#ifdef __ANDROID__
    return g_vm->AttachCurrentThread(env, nullptr);
#else
    return g_vm->AttachCurrentThread(reinterpret_cast<void **>(env), nullptr);
#endif
}

slicy::Engine &engine()
{
    if (!g_engine)
        g_engine = new slicy::Engine();
    return *g_engine;
}

// --- strings ------------------------------------------------------------------------------
// JNI's own UTF-8 functions use "modified UTF-8", which is not valid UTF-8 for characters
// outside the basic multilingual plane. Convert from / to UTF-16 here instead.

std::string to_utf8(JNIEnv *env, jstring text)
{
    std::string out;
    if (text == nullptr)
        return out;
    const jsize  length = env->GetStringLength(text);
    const jchar *chars  = env->GetStringChars(text, nullptr);
    if (chars == nullptr)
        return out;
    out.reserve(size_t(length) * 3);
    for (jsize i = 0; i < length; ++i) {
        uint32_t c = chars[i];
        if (c >= 0xD800 && c <= 0xDBFF && i + 1 < length && chars[i + 1] >= 0xDC00 && chars[i + 1] <= 0xDFFF) {
            c = 0x10000 + ((c - 0xD800) << 10) + (uint32_t(chars[i + 1]) - 0xDC00);
            ++i;
        } else if (c >= 0xD800 && c <= 0xDFFF) {
            c = 0xFFFD; // lone surrogate
        }
        if (c < 0x80) {
            out.push_back(char(c));
        } else if (c < 0x800) {
            out.push_back(char(0xC0 | (c >> 6)));
            out.push_back(char(0x80 | (c & 0x3F)));
        } else if (c < 0x10000) {
            out.push_back(char(0xE0 | (c >> 12)));
            out.push_back(char(0x80 | ((c >> 6) & 0x3F)));
            out.push_back(char(0x80 | (c & 0x3F)));
        } else {
            out.push_back(char(0xF0 | (c >> 18)));
            out.push_back(char(0x80 | ((c >> 12) & 0x3F)));
            out.push_back(char(0x80 | ((c >> 6) & 0x3F)));
            out.push_back(char(0x80 | (c & 0x3F)));
        }
    }
    env->ReleaseStringChars(text, chars);
    return out;
}

// Returns null with an exception pending: when the string cannot be made (OutOfMemoryError), and when an exception
// is pending already. JNI then allows only the functions that deal with the exception or release something, so
// nothing more is asked of the VM, and the caller returns with the exception that is on its way.
jstring to_jstring(JNIEnv *env, const std::string &text)
{
    if (env->ExceptionCheck())
        return nullptr;
    std::vector<jchar> out;
    out.reserve(text.size());
    const auto  *s = reinterpret_cast<const unsigned char *>(text.data());
    const size_t n = text.size();
    for (size_t i = 0; i < n;) {
        uint32_t c    = s[i];
        size_t   more = 0;
        if (c < 0x80) {
            more = 0;
        } else if ((c & 0xE0) == 0xC0) {
            c &= 0x1F;
            more = 1;
        } else if ((c & 0xF0) == 0xE0) {
            c &= 0x0F;
            more = 2;
        } else if ((c & 0xF8) == 0xF0) {
            c &= 0x07;
            more = 3;
        } else {
            c    = 0xFFFD;
            more = 0;
        }
        ++i;
        bool valid = true;
        for (size_t k = 0; k < more; ++k) {
            if (i >= n || (s[i] & 0xC0) != 0x80) {
                valid = false;
                break;
            }
            c = (c << 6) | (s[i] & 0x3F);
            ++i;
        }
        if (!valid || c > 0x10FFFF || (c >= 0xD800 && c <= 0xDFFF))
            c = 0xFFFD;
        if (c >= 0x10000) {
            c -= 0x10000;
            out.push_back(jchar(0xD800 + (c >> 10)));
            out.push_back(jchar(0xDC00 + (c & 0x3FF)));
        } else {
            out.push_back(jchar(c));
        }
    }
    return env->NewString(out.data(), jsize(out.size()));
}

// --- errors -------------------------------------------------------------------------------

void throw_java(JNIEnv *env, const std::string &code, const std::string &message)
{
    if (env->ExceptionCheck())
        return; // a Java exception (e.g. from a progress listener) is already on its way
    jstring jcode    = to_jstring(env, code);
    jstring jmessage = to_jstring(env, message);
    if (jcode == nullptr || jmessage == nullptr)
        return;
    jobject exception = env->NewObject(g_exception_class, g_exception_ctor, jcode, jmessage);
    if (exception != nullptr)
        env->Throw(static_cast<jthrowable>(exception));
}

// Runs fn and turns C++ exceptions into a Java EngineException.
template<class Fn> auto guarded(JNIEnv *env, Fn &&fn) -> decltype(fn())
{
    try {
        return fn();
    } catch (const slicy::Error &e) {
        throw_java(env, e.code(), e.what());
    } catch (const std::bad_alloc &) {
        throw_java(env, "memory", "Out of memory");
    } catch (const std::exception &e) {
        throw_java(env, "error", e.what());
    } catch (...) {
        throw_java(env, "error", "Unknown engine error");
    }
    return decltype(fn())();
}

// --- progress -----------------------------------------------------------------------------

// Wraps a Java ProgressListener. Usable from any thread.
slicy::ProgressFn make_progress(JNIEnv *env, jobject listener)
{
    if (listener == nullptr)
        return nullptr;
    jobject global = env->NewGlobalRef(listener);
    if (global == nullptr)
        return nullptr; // out of memory: there is nothing to call, the work goes on without reporting its progress
    // The global reference lives as long as the returned function object.
    std::shared_ptr<_jobject> ref(global, [](jobject r) {
        JNIEnv *e = nullptr;
        if (r != nullptr && g_vm->GetEnv(reinterpret_cast<void **>(&e), JNI_VERSION_1_6) == JNI_OK)
            e->DeleteGlobalRef(r);
    });
    return [ref](int percent, const std::string &message) {
        JNIEnv *e        = nullptr;
        bool    attached = false;
        if (g_vm->GetEnv(reinterpret_cast<void **>(&e), JNI_VERSION_1_6) != JNI_OK) {
            if (attach_current_thread(&e) != JNI_OK)
                return;
            attached = true;
        }
        if (!e->ExceptionCheck()) {
            jstring text = to_jstring(e, message);
            if (text != nullptr) {
                e->CallVoidMethod(ref.get(), g_listener_method, jint(percent), text);
                e->DeleteLocalRef(text);
            }
        }
        if (attached) {
            // nobody could handle an exception on a worker thread
            if (e->ExceptionCheck())
                e->ExceptionClear();
            g_vm->DetachCurrentThread();
        }
    };
}

// --- array helpers ------------------------------------------------------------------------
// They return null with an exception pending, like to_jstring(): when the array cannot be made (OutOfMemoryError),
// and without asking the VM when an exception is pending already. So a row of conversions stops at the first one
// that fails; the caller tests the results before it uses them and returns.

jfloatArray to_array(JNIEnv *env, const std::vector<float> &v)
{
    if (env->ExceptionCheck())
        return nullptr;
    jfloatArray a = env->NewFloatArray(jsize(v.size()));
    if (a != nullptr && !v.empty())
        env->SetFloatArrayRegion(a, 0, jsize(v.size()), v.data());
    return a;
}

jintArray to_array(JNIEnv *env, const std::vector<uint32_t> &v)
{
    if (env->ExceptionCheck())
        return nullptr;
    jintArray a = env->NewIntArray(jsize(v.size()));
    if (a != nullptr && !v.empty())
        env->SetIntArrayRegion(a, 0, jsize(v.size()), reinterpret_cast<const jint *>(v.data()));
    return a;
}

jintArray to_array(JNIEnv *env, const std::vector<int32_t> &v)
{
    if (env->ExceptionCheck())
        return nullptr;
    jintArray a = env->NewIntArray(jsize(v.size()));
    if (a != nullptr && !v.empty())
        env->SetIntArrayRegion(a, 0, jsize(v.size()), reinterpret_cast<const jint *>(v.data()));
    return a;
}

jbyteArray to_array(JNIEnv *env, const std::vector<uint8_t> &v)
{
    if (env->ExceptionCheck())
        return nullptr;
    jbyteArray a = env->NewByteArray(jsize(v.size()));
    if (a != nullptr && !v.empty())
        env->SetByteArrayRegion(a, 0, jsize(v.size()), reinterpret_cast<const jbyte *>(v.data()));
    return a;
}

void check_size(size_t elements)
{
    if (elements > size_t(0x7FFFFFF0))
        throw slicy::Error("The model is too large to be displayed.", "memory");
}

// --- native methods -----------------------------------------------------------------------

void n_init(JNIEnv *env, jclass, jstring resources_dir, jstring data_dir, jstring language, jint log_level, jint threads)
{
    guarded(env, [&] {
        slicy::InitOptions options;
        options.resources_dir = to_utf8(env, resources_dir);
        options.data_dir      = to_utf8(env, data_dir);
        options.language      = to_utf8(env, language);
        options.log_level     = log_level;
        options.threads       = threads;
        engine().initialize(options);
    });
}

jboolean n_initialized(JNIEnv *, jclass) { return g_engine && g_engine->initialized() ? JNI_TRUE : JNI_FALSE; }

void n_set_language(JNIEnv *env, jclass, jstring language)
{
    guarded(env, [&] { engine().set_language(to_utf8(env, language)); });
}

jstring n_localize(JNIEnv *env, jclass, jstring text)
{
    return guarded(env, [&] { return to_jstring(env, engine().localize(to_utf8(env, text))); });
}

jstring n_catalog(JNIEnv *env, jclass)
{
    return guarded(env, [&] { return to_jstring(env, engine().catalog_json()); });
}

void n_select_printer(JNIEnv *env, jclass, jstring name)
{
    guarded(env, [&] { engine().select_printer(to_utf8(env, name)); });
}

void n_select_process(JNIEnv *env, jclass, jstring name)
{
    guarded(env, [&] { engine().select_process(to_utf8(env, name)); });
}

void n_set_bed_type(JNIEnv *env, jclass, jstring key)
{
    guarded(env, [&] { engine().set_bed_type(to_utf8(env, key)); });
}

void n_set_nozzle_volume_type(JNIEnv *env, jclass, jint extruder, jstring key)
{
    guarded(env, [&] { engine().set_nozzle_volume_type(extruder, to_utf8(env, key)); });
}

void n_set_filaments(JNIEnv *env, jclass, jstring json)
{
    guarded(env, [&] { engine().set_filaments(to_utf8(env, json)); });
}

jstring n_describe_settings(JNIEnv *env, jclass, jstring scope, jobjectArray keys)
{
    return guarded(env, [&] {
        std::vector<std::string> list;
        const jsize              count = keys != nullptr ? env->GetArrayLength(keys) : 0;
        list.reserve(size_t(count));
        for (jsize i = 0; i < count; ++i) {
            auto key = static_cast<jstring>(env->GetObjectArrayElement(keys, i));
            list.push_back(to_utf8(env, key));
            env->DeleteLocalRef(key);
        }
        return to_jstring(env, engine().describe_settings(to_utf8(env, scope), list));
    });
}

void n_set_setting(JNIEnv *env, jclass, jstring scope, jstring key, jstring value)
{
    guarded(env, [&] { engine().set_setting(to_utf8(env, scope), to_utf8(env, key), to_utf8(env, value)); });
}

void n_reset_settings(JNIEnv *env, jclass, jstring scope)
{
    guarded(env, [&] { engine().reset_settings(to_utf8(env, scope)); });
}

jstring n_open_file(JNIEnv *env, jclass, jstring path, jobject listener)
{
    return guarded(env, [&] {
        return to_jstring(env, engine().open_file(to_utf8(env, path), make_progress(env, listener)));
    });
}

jstring n_import_pending(JNIEnv *env, jclass, jstring options)
{
    return guarded(env, [&] { return to_jstring(env, engine().import_pending(to_utf8(env, options))); });
}

void n_discard_pending(JNIEnv *env, jclass)
{
    guarded(env, [&] { engine().discard_pending(); });
}

void n_clear_scene(JNIEnv *env, jclass)
{
    guarded(env, [&] { engine().clear_scene(); });
}

jstring n_scene(JNIEnv *env, jclass)
{
    return guarded(env, [&] { return to_jstring(env, engine().scene_json()); });
}

jobject n_object_mesh(JNIEnv *env, jclass, jint object_index)
{
    return guarded(env, [&]() -> jobject {
        const slicy::MeshData mesh = engine().object_mesh(object_index);
        check_size(mesh.positions.size());
        check_size(mesh.indices.size());
        std::vector<int32_t> parts;
        parts.reserve(mesh.parts.size() * 3);
        for (const slicy::MeshPart &part : mesh.parts) {
            parts.push_back(part.first_index);
            parts.push_back(part.index_count);
            parts.push_back(part.filament);
        }
        jfloatArray positions = to_array(env, mesh.positions);
        jintArray   indices   = to_array(env, mesh.indices);
        jintArray   jparts    = to_array(env, parts);
        if (positions == nullptr || indices == nullptr || jparts == nullptr)
            return nullptr; // OutOfMemoryError is pending
        return env->NewObject(g_mesh_class, g_mesh_ctor, positions, indices, jparts);
    });
}

void n_remove_object(JNIEnv *env, jclass, jint object_index)
{
    guarded(env, [&] { engine().remove_object(object_index); });
}

jint n_set_instance_count(JNIEnv *env, jclass, jint object_index, jint count)
{
    return guarded(env, [&] { return jint(engine().set_instance_count(object_index, count)); });
}

void n_set_instance_transform(JNIEnv *env, jclass, jint object_index, jint instance_index, jdoubleArray values)
{
    guarded(env, [&] {
        if (values == nullptr || env->GetArrayLength(values) != 9)
            throw slicy::Error("Invalid transformation");
        jdouble v[9];
        env->GetDoubleArrayRegion(values, 0, 9, v);
        engine().set_instance_transform(object_index, instance_index, v, v + 3, v + 6);
    });
}

void n_set_object_filament(JNIEnv *env, jclass, jint object_index, jint part_index, jint filament)
{
    guarded(env, [&] { engine().set_object_filament(object_index, part_index, filament); });
}

void n_rotate_object(JNIEnv *env, jclass, jint object_index, jint axis, jdouble angle)
{
    guarded(env, [&] { engine().rotate_object(object_index, axis, angle); });
}

void n_drop_to_bed(JNIEnv *env, jclass, jint object_index)
{
    guarded(env, [&] { engine().drop_to_bed(object_index); });
}

void n_auto_orient(JNIEnv *env, jclass, jint object_index)
{
    guarded(env, [&] { engine().auto_orient(object_index); });
}

jboolean n_arrange(JNIEnv *env, jclass)
{
    return guarded(env, [&]() -> jboolean { return engine().arrange() ? JNI_TRUE : JNI_FALSE; });
}

jstring n_slice(JNIEnv *env, jclass, jstring output_path, jobject listener)
{
    return guarded(env, [&] {
        return to_jstring(env, engine().slice(to_utf8(env, output_path), make_progress(env, listener)));
    });
}

void n_cancel(JNIEnv *, jclass)
{
    if (g_engine)
        g_engine->cancel();
}

jobject n_toolpaths(JNIEnv *env, jclass)
{
    return guarded(env, [&]() -> jobject {
        const slicy::ToolpathData &data = engine().toolpaths();
        check_size(data.positions.size());
        check_size(data.indices.size());
        jfloatArray positions = to_array(env, data.positions);
        jbyteArray  roles     = to_array(env, data.roles);
        jbyteArray  filaments = to_array(env, data.filaments);
        jintArray   indices   = to_array(env, data.indices);
        jintArray   layer_end = to_array(env, data.layer_index_end);
        jfloatArray layer_z   = to_array(env, data.layer_z);
        if (positions == nullptr || roles == nullptr || filaments == nullptr || indices == nullptr || layer_end == nullptr ||
            layer_z == nullptr)
            return nullptr; // OutOfMemoryError is pending
        return env->NewObject(g_toolpath_class, g_toolpath_ctor, positions, roles, filaments, indices, layer_end, layer_z);
    });
}

void n_release_toolpaths(JNIEnv *env, jclass)
{
    guarded(env, [&] { engine().release_toolpaths(); });
}

jstring n_engine_version(JNIEnv *env, jclass) { return to_jstring(env, slicy::Engine::engine_version()); }

jstring n_printer_models(JNIEnv *env, jclass)
{
    return guarded(env, [&] { return to_jstring(env, engine().printer_models_json()); });
}

void n_set_nozzle_count(JNIEnv *env, jclass, jint extruder, jint count)
{
    guarded(env, [&] { engine().set_nozzle_count(extruder, count); });
}

// --- plates -------------------------------------------------------------------------------

jstring n_plates(JNIEnv *env, jclass)
{
    return guarded(env, [&] { return to_jstring(env, engine().plates_json()); });
}

jint n_add_plate(JNIEnv *env, jclass)
{
    return guarded(env, [&] { return jint(engine().add_plate()); });
}

void n_remove_plate(JNIEnv *env, jclass, jint plate)
{
    guarded(env, [&] { engine().remove_plate(plate); });
}

void n_rename_plate(JNIEnv *env, jclass, jint plate, jstring name)
{
    guarded(env, [&] { engine().rename_plate(plate, to_utf8(env, name)); });
}

void n_select_plate(JNIEnv *env, jclass, jint plate)
{
    guarded(env, [&] { engine().select_plate(plate); });
}

jint n_move_to_plate(JNIEnv *env, jclass, jint object_index, jint instance_index, jint plate)
{
    return guarded(env, [&] { return jint(engine().move_to_plate(object_index, instance_index, plate)); });
}

jboolean n_arrange_all(JNIEnv *env, jclass)
{
    return guarded(env, [&]() -> jboolean { return engine().arrange_all() ? JNI_TRUE : JNI_FALSE; });
}

jint n_move_outside_to_new_plates(JNIEnv *env, jclass)
{
    return guarded(env, [&] { return jint(engine().move_outside_to_new_plates()); });
}

jbyteArray n_plate_thumbnail(JNIEnv *env, jclass, jint plate, jint width, jint height, jint view)
{
    return guarded(env, [&] {
        const std::vector<uint8_t> rgba = engine().plate_thumbnail(plate, width, height, view);
        check_size(rgba.size());
        return to_array(env, rgba);
    });
}

// --- all plates, print files of several plates, G-code files --------------------------------

// A Java ToolpathData with a copy of the data (null with a pending OutOfMemoryError).
jobject toolpath_object(JNIEnv *env, const slicy::ToolpathData &data)
{
    check_size(data.positions.size());
    check_size(data.indices.size());
    jfloatArray positions = to_array(env, data.positions);
    jbyteArray  roles     = to_array(env, data.roles);
    jbyteArray  filaments = to_array(env, data.filaments);
    jintArray   indices   = to_array(env, data.indices);
    jintArray   layer_end = to_array(env, data.layer_index_end);
    jfloatArray layer_z   = to_array(env, data.layer_z);
    if (positions == nullptr || roles == nullptr || filaments == nullptr || indices == nullptr || layer_end == nullptr || layer_z == nullptr)
        return nullptr;
    return env->NewObject(g_toolpath_class, g_toolpath_ctor, positions, roles, filaments, indices, layer_end, layer_z);
}

jstring n_slice_all(JNIEnv *env, jclass, jobject listener)
{
    return guarded(env, [&] { return to_jstring(env, engine().slice_all(make_progress(env, listener))); });
}

jstring n_export_plates(JNIEnv *env, jclass, jstring output_path, jstring options, jobject listener)
{
    return guarded(env, [&] {
        return to_jstring(env, engine().export_plates(to_utf8(env, output_path), to_utf8(env, options), make_progress(env, listener)));
    });
}

void n_load_plate_toolpaths(JNIEnv *env, jclass, jint plate, jobject listener)
{
    guarded(env, [&] { engine().load_plate_toolpaths(plate, make_progress(env, listener)); });
}

// Returns {summary JSON, ToolpathData}.
jobjectArray n_load_gcode(JNIEnv *env, jclass, jstring path, jobject listener)
{
    return guarded(env, [&]() -> jobjectArray {
        slicy::ToolpathData data;
        const std::string   summary = engine().load_gcode(to_utf8(env, path), data, make_progress(env, listener));
        if (env->ExceptionCheck())
            return nullptr; // from the progress listener
        jclass object_class = env->FindClass("java/lang/Object");
        if (object_class == nullptr)
            return nullptr;
        jobjectArray out = env->NewObjectArray(2, object_class, nullptr);
        if (out == nullptr)
            return nullptr;
        jstring text = to_jstring(env, summary);
        if (text == nullptr)
            return nullptr;
        env->SetObjectArrayElement(out, 0, text);
        jobject toolpaths = toolpath_object(env, data);
        if (toolpaths == nullptr)
            return nullptr;
        env->SetObjectArrayElement(out, 1, toolpaths);
        return out;
    });
}

jstring n_read_print_file(JNIEnv *env, jclass, jstring path)
{
    return guarded(env, [&] { return to_jstring(env, engine().read_print_file(to_utf8(env, path))); });
}

// --- painting -----------------------------------------------------------------------------

const char *const kPaintDataClass = "io/github/madtreasures/slicy/engine/PaintData";
jclass            g_paint_class   = nullptr;
jmethodID         g_paint_ctor    = nullptr;

std::vector<double> paint_doubles(JNIEnv *env, jdoubleArray values)
{
    std::vector<double> out;
    if (values == nullptr)
        return out;
    out.resize(size_t(env->GetArrayLength(values)));
    if (!out.empty())
        env->GetDoubleArrayRegion(values, 0, jsize(out.size()), out.data());
    return out;
}

// hit, part, facet, state, point xyz, normal xyz, changed, revision, object point xyz
jdoubleArray paint_hit_array(JNIEnv *env, const slicy::PaintHit &hit)
{
    const double values[15] = {hit.hit ? 1. : 0.,
                               double(hit.part),
                               double(hit.facet),
                               double(hit.state),
                               hit.point[0],
                               hit.point[1],
                               hit.point[2],
                               hit.normal[0],
                               hit.normal[1],
                               hit.normal[2],
                               hit.changed ? 1. : 0.,
                               double(hit.revision),
                               hit.object_point[0],
                               hit.object_point[1],
                               hit.object_point[2]};
    jdoubleArray a = env->NewDoubleArray(15);
    if (a != nullptr)
        env->SetDoubleArrayRegion(a, 0, 15, values);
    return a;
}

jobject paint_data_object(JNIEnv *env, const slicy::PaintData &data)
{
    check_size(data.positions.size());
    check_size(data.indices.size());
    jintArray   chunks    = to_array(env, data.chunks);
    jfloatArray positions = to_array(env, data.positions);
    jintArray   indices   = to_array(env, data.indices);
    jintArray   ranges    = to_array(env, data.ranges);
    if (chunks == nullptr || positions == nullptr || indices == nullptr || ranges == nullptr)
        return nullptr; // OutOfMemoryError is pending
    return env->NewObject(g_paint_class, g_paint_ctor, jint(data.revision), data.full ? JNI_TRUE : JNI_FALSE, chunks, positions, indices,
                          ranges);
}

jstring n_paint_begin(JNIEnv *env, jclass, jint object_index, jint kind)
{
    return guarded(env, [&] { return to_jstring(env, engine().paint_begin(object_index, kind)); });
}

jboolean n_paint_end(JNIEnv *env, jclass, jboolean apply)
{
    return guarded(env, [&]() -> jboolean { return engine().paint_end(apply == JNI_TRUE) ? JNI_TRUE : JNI_FALSE; });
}

jdoubleArray n_paint_hover(JNIEnv *env, jclass, jint instance_index, jdoubleArray ray)
{
    return guarded(env, [&]() -> jdoubleArray {
        const std::vector<double> values = paint_doubles(env, ray);
        if (values.size() != 6)
            throw slicy::Error("Invalid ray");
        return paint_hit_array(env, engine().paint_hover(instance_index, values.data()));
    });
}

jdoubleArray n_paint_stroke(JNIEnv *env, jclass, jint instance_index, jdoubleArray rays, jint tool, jdouble radius, jint state,
                            jboolean start)
{
    return guarded(env, [&]() -> jdoubleArray {
        return paint_hit_array(env, engine().paint_stroke(instance_index, paint_doubles(env, rays), tool, radius, state, start == JNI_TRUE));
    });
}

jboolean n_paint_stroke_end(JNIEnv *env, jclass)
{
    return guarded(env, [&]() -> jboolean { return engine().paint_stroke_end() ? JNI_TRUE : JNI_FALSE; });
}

jboolean n_paint_undo(JNIEnv *env, jclass)
{
    return guarded(env, [&]() -> jboolean { return engine().paint_undo() ? JNI_TRUE : JNI_FALSE; });
}

jboolean n_paint_redo(JNIEnv *env, jclass)
{
    return guarded(env, [&]() -> jboolean { return engine().paint_redo() ? JNI_TRUE : JNI_FALSE; });
}

jboolean n_paint_clear(JNIEnv *env, jclass)
{
    return guarded(env, [&]() -> jboolean { return engine().paint_clear() ? JNI_TRUE : JNI_FALSE; });
}

jstring n_paint_state(JNIEnv *env, jclass)
{
    return guarded(env, [&] { return to_jstring(env, engine().paint_state_json()); });
}

jobject n_paint_display(JNIEnv *env, jclass, jint since)
{
    return guarded(env, [&]() -> jobject { return paint_data_object(env, engine().paint_display(since)); });
}

jobject n_object_paint(JNIEnv *env, jclass, jint object_index, jint kind)
{
    return guarded(env, [&]() -> jobject { return paint_data_object(env, engine().object_paint(object_index, kind)); });
}

// --- fill and range tools, filament and support rules of painting --------------------------

// options: fill angle, overhang angle, height (slicy::PaintOptions)
jdoubleArray n_paint_stroke_with(JNIEnv *env, jclass, jint instance_index, jdoubleArray rays, jint tool, jdouble radius, jint state,
                                 jboolean start, jdoubleArray options)
{
    return guarded(env, [&]() -> jdoubleArray {
        const std::vector<double> values = paint_doubles(env, options);
        if (values.size() != 3)
            throw slicy::Error("Invalid paint options");
        slicy::PaintOptions o;
        o.fill_angle     = values[0];
        o.overhang_angle = values[1];
        o.height         = values[2];
        return paint_hit_array(env, engine().paint_stroke(instance_index, paint_doubles(env, rays), tool, radius, state, start == JNI_TRUE, o));
    });
}

jboolean n_paint_height_range(JNIEnv *env, jclass, jint instance_index, jdouble bottom, jdouble height, jint state, jdouble overhang_angle)
{
    return guarded(env, [&]() -> jboolean {
        return engine().paint_height_range(instance_index, bottom, height, state, overhang_angle) ? JNI_TRUE : JNI_FALSE;
    });
}

jobject n_paint_gaps(JNIEnv *env, jclass, jdouble area)
{
    return guarded(env, [&]() -> jobject { return paint_data_object(env, engine().paint_gaps(area)); });
}

jboolean n_paint_fill_gaps(JNIEnv *env, jclass, jdouble area)
{
    return guarded(env, [&]() -> jboolean { return engine().paint_fill_gaps(area) ? JNI_TRUE : JNI_FALSE; });
}

void n_remove_filament(JNIEnv *env, jclass, jint filament, jint replacement)
{
    guarded(env, [&] { engine().remove_filament(filament, replacement); });
}

void n_reorder_filaments(JNIEnv *env, jclass, jintArray order)
{
    guarded(env, [&] {
        std::vector<jint> raw;
        if (order != nullptr) {
            raw.resize(size_t(env->GetArrayLength(order)));
            if (!raw.empty())
                env->GetIntArrayRegion(order, 0, jsize(raw.size()), raw.data());
        }
        engine().reorder_filaments(std::vector<int>(raw.begin(), raw.end()));
    });
}

jboolean n_enable_support_for_enforcers(JNIEnv *env, jclass)
{
    return guarded(env, [&]() -> jboolean { return engine().enable_support_for_enforcers() ? JNI_TRUE : JNI_FALSE; });
}

// The isolated STEP worker loads this library without ever creating an engine.
jstring n_step_convert(JNIEnv *env, jclass, jint input_fd, jint output_fd, jstring options, jobject listener)
{
    return guarded(env, [&] {
        return to_jstring(env, slicy::step_convert(input_fd, output_fd, to_utf8(env, options), make_progress(env, listener)));
    });
}

jstring n_step_convert_paths(JNIEnv *env, jclass, jstring input, jstring output, jstring options, jobject listener)
{
    return guarded(env, [&] {
        return to_jstring(env, slicy::step_convert(to_utf8(env, input), to_utf8(env, output), to_utf8(env, options),
                                                   make_progress(env, listener)));
    });
}

void n_step_cancel(JNIEnv *, jclass)
{
    slicy::step_cancel();
}

#define SLICY_STR "Ljava/lang/String;"
#define SLICY_LISTENER "Lio/github/madtreasures/slicy/engine/ProgressListener;"

#define SLICY_NATIVE(name, signature, function) \
    {const_cast<char *>(name), const_cast<char *>(signature), reinterpret_cast<void *>(function)}

const JNINativeMethod kMethods[] = {
    SLICY_NATIVE("nativeInit", "(" SLICY_STR SLICY_STR SLICY_STR "II)V", n_init),
    SLICY_NATIVE("nativeInitialized", "()Z", n_initialized),
    SLICY_NATIVE("nativeSetLanguage", "(" SLICY_STR ")V", n_set_language),
    SLICY_NATIVE("nativeLocalize", "(" SLICY_STR ")" SLICY_STR, n_localize),
    SLICY_NATIVE("nativeCatalog", "()" SLICY_STR, n_catalog),
    SLICY_NATIVE("nativeSelectPrinter", "(" SLICY_STR ")V", n_select_printer),
    SLICY_NATIVE("nativeSelectProcess", "(" SLICY_STR ")V", n_select_process),
    SLICY_NATIVE("nativeSetBedType", "(" SLICY_STR ")V", n_set_bed_type),
    SLICY_NATIVE("nativeSetNozzleVolumeType", "(I" SLICY_STR ")V", n_set_nozzle_volume_type),
    SLICY_NATIVE("nativeSetFilaments", "(" SLICY_STR ")V", n_set_filaments),
    SLICY_NATIVE("nativeDescribeSettings", "(" SLICY_STR "[" SLICY_STR ")" SLICY_STR, n_describe_settings),
    SLICY_NATIVE("nativeSetSetting", "(" SLICY_STR SLICY_STR SLICY_STR ")V", n_set_setting),
    SLICY_NATIVE("nativeResetSettings", "(" SLICY_STR ")V", n_reset_settings),
    SLICY_NATIVE("nativeOpenFile", "(" SLICY_STR SLICY_LISTENER ")" SLICY_STR, n_open_file),
    SLICY_NATIVE("nativeImportPending", "(" SLICY_STR ")" SLICY_STR, n_import_pending),
    SLICY_NATIVE("nativeDiscardPending", "()V", n_discard_pending),
    SLICY_NATIVE("nativeClearScene", "()V", n_clear_scene),
    SLICY_NATIVE("nativeScene", "()" SLICY_STR, n_scene),
    SLICY_NATIVE("nativeObjectMesh", "(I)Lio/github/madtreasures/slicy/engine/MeshData;", n_object_mesh),
    SLICY_NATIVE("nativeRemoveObject", "(I)V", n_remove_object),
    SLICY_NATIVE("nativeSetInstanceCount", "(II)I", n_set_instance_count),
    SLICY_NATIVE("nativeSetInstanceTransform", "(II[D)V", n_set_instance_transform),
    SLICY_NATIVE("nativeSetObjectFilament", "(III)V", n_set_object_filament),
    SLICY_NATIVE("nativeRotateObject", "(IID)V", n_rotate_object),
    SLICY_NATIVE("nativeDropToBed", "(I)V", n_drop_to_bed),
    SLICY_NATIVE("nativeAutoOrient", "(I)V", n_auto_orient),
    SLICY_NATIVE("nativeArrange", "()Z", n_arrange),
    SLICY_NATIVE("nativeSlice", "(" SLICY_STR SLICY_LISTENER ")" SLICY_STR, n_slice),
    SLICY_NATIVE("nativeCancel", "()V", n_cancel),
    SLICY_NATIVE("nativeToolpaths", "()Lio/github/madtreasures/slicy/engine/ToolpathData;", n_toolpaths),
    SLICY_NATIVE("nativeReleaseToolpaths", "()V", n_release_toolpaths),
    SLICY_NATIVE("nativeEngineVersion", "()" SLICY_STR, n_engine_version),
    SLICY_NATIVE("nativePrinterModels", "()" SLICY_STR, n_printer_models),
    SLICY_NATIVE("nativeSetNozzleCount", "(II)V", n_set_nozzle_count),
    // plates
    SLICY_NATIVE("nativePlates", "()" SLICY_STR, n_plates),
    SLICY_NATIVE("nativeAddPlate", "()I", n_add_plate),
    SLICY_NATIVE("nativeRemovePlate", "(I)V", n_remove_plate),
    SLICY_NATIVE("nativeRenamePlate", "(I" SLICY_STR ")V", n_rename_plate),
    SLICY_NATIVE("nativeSelectPlate", "(I)V", n_select_plate),
    SLICY_NATIVE("nativeMoveToPlate", "(III)I", n_move_to_plate),
    SLICY_NATIVE("nativeArrangeAll", "()Z", n_arrange_all),
    SLICY_NATIVE("nativeMoveOutsideToNewPlates", "()I", n_move_outside_to_new_plates),
    SLICY_NATIVE("nativePlateThumbnail", "(IIII)[B", n_plate_thumbnail),
    // all plates, print files of several plates, G-code files
    SLICY_NATIVE("nativeSliceAll", "(" SLICY_LISTENER ")" SLICY_STR, n_slice_all),
    SLICY_NATIVE("nativeExportPlates", "(" SLICY_STR SLICY_STR SLICY_LISTENER ")" SLICY_STR, n_export_plates),
    SLICY_NATIVE("nativeLoadPlateToolpaths", "(I" SLICY_LISTENER ")V", n_load_plate_toolpaths),
    SLICY_NATIVE("nativeLoadGcode", "(" SLICY_STR SLICY_LISTENER ")[Ljava/lang/Object;", n_load_gcode),
    SLICY_NATIVE("nativeReadPrintFile", "(" SLICY_STR ")" SLICY_STR, n_read_print_file),
    // painting
    SLICY_NATIVE("nativePaintBegin", "(II)" SLICY_STR, n_paint_begin),
    SLICY_NATIVE("nativePaintEnd", "(Z)Z", n_paint_end),
    SLICY_NATIVE("nativePaintHover", "(I[D)[D", n_paint_hover),
    SLICY_NATIVE("nativePaintStroke", "(I[DIDIZ)[D", n_paint_stroke),
    SLICY_NATIVE("nativePaintStrokeEnd", "()Z", n_paint_stroke_end),
    SLICY_NATIVE("nativePaintUndo", "()Z", n_paint_undo),
    SLICY_NATIVE("nativePaintRedo", "()Z", n_paint_redo),
    SLICY_NATIVE("nativePaintClear", "()Z", n_paint_clear),
    SLICY_NATIVE("nativePaintState", "()" SLICY_STR, n_paint_state),
    SLICY_NATIVE("nativePaintDisplay", "(I)Lio/github/madtreasures/slicy/engine/PaintData;", n_paint_display),
    SLICY_NATIVE("nativeObjectPaint", "(II)Lio/github/madtreasures/slicy/engine/PaintData;", n_object_paint),
    SLICY_NATIVE("nativePaintStrokeWith", "(I[DIDIZ[D)[D", n_paint_stroke_with),
    SLICY_NATIVE("nativePaintHeightRange", "(IDDID)Z", n_paint_height_range),
    SLICY_NATIVE("nativePaintGaps", "(D)Lio/github/madtreasures/slicy/engine/PaintData;", n_paint_gaps),
    SLICY_NATIVE("nativePaintFillGaps", "(D)Z", n_paint_fill_gaps),
    SLICY_NATIVE("nativeRemoveFilament", "(II)V", n_remove_filament),
    SLICY_NATIVE("nativeReorderFilaments", "([I)V", n_reorder_filaments),
    SLICY_NATIVE("nativeEnableSupportForEnforcers", "()Z", n_enable_support_for_enforcers),
    // isolated STEP worker
    SLICY_NATIVE("nativeStepConvert", "(II" SLICY_STR SLICY_LISTENER ")" SLICY_STR, n_step_convert),
    SLICY_NATIVE("nativeStepConvertPaths", "(" SLICY_STR SLICY_STR SLICY_STR SLICY_LISTENER ")" SLICY_STR, n_step_convert_paths),
    SLICY_NATIVE("nativeStepCancel", "()V", n_step_cancel),
};

jclass global_class(JNIEnv *env, const char *name)
{
    jclass local = env->FindClass(name);
    if (local == nullptr)
        return nullptr;
    auto global = static_cast<jclass>(env->NewGlobalRef(local));
    env->DeleteLocalRef(local);
    return global;
}

} // namespace

extern "C" JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM *vm, void *)
{
    g_vm        = vm;
    JNIEnv *env = nullptr;
    if (vm->GetEnv(reinterpret_cast<void **>(&env), JNI_VERSION_1_6) != JNI_OK)
        return JNI_ERR;

    // A class or method that is not found leaves an exception pending, and no further lookup may be made with it:
    // each one is tested before the next (the && ends at the first that fails).
    jclass     listener = nullptr;
    jclass     engine   = nullptr;
    const bool classes  = (g_exception_class = global_class(env, kExceptionClass)) != nullptr &&
                          (g_mesh_class = global_class(env, kMeshClass)) != nullptr &&
                          (g_toolpath_class = global_class(env, kToolpathClass)) != nullptr &&
                          (listener = env->FindClass(kListenerClass)) != nullptr &&
                          (engine = env->FindClass(kEngineClass)) != nullptr;
    if (!classes)
        return JNI_ERR;

    const bool methods = (g_exception_ctor = env->GetMethodID(g_exception_class, "<init>", "(" SLICY_STR SLICY_STR ")V")) != nullptr &&
                         (g_mesh_ctor = env->GetMethodID(g_mesh_class, "<init>", "([F[I[I)V")) != nullptr &&
                         (g_toolpath_ctor = env->GetMethodID(g_toolpath_class, "<init>", "([F[B[B[I[I[F)V")) != nullptr &&
                         (g_listener_method = env->GetMethodID(listener, "onProgress", "(I" SLICY_STR ")V")) != nullptr;
    if (!methods)
        return JNI_ERR;

    // painting
    g_paint_class = global_class(env, kPaintDataClass);
    if (g_paint_class == nullptr)
        return JNI_ERR;
    g_paint_ctor = env->GetMethodID(g_paint_class, "<init>", "(IZ[I[F[I[I)V");
    if (g_paint_ctor == nullptr)
        return JNI_ERR;

    if (env->RegisterNatives(engine, kMethods, jint(sizeof(kMethods) / sizeof(kMethods[0]))) != JNI_OK)
        return JNI_ERR;
    return JNI_VERSION_1_6;
}
