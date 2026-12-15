// Stand-ins for functions of Bambu Studio modules that are not part of the headless build.
#include <string>

#include "libslic3r/Format/AssimpImport.hpp"

namespace Slic3r {

// glTF / GLB / FBX import needs the Assimp library, which the app does not ship.
bool load_assimp_textured_model(const std::string & /*path*/, TexturedMesh & /*out*/, std::string *error_message)
{
    if (error_message != nullptr)
        *error_message = "glTF, GLB and FBX files are not supported";
    return false;
}

} // namespace Slic3r
