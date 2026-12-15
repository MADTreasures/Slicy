Slicy – components and their licences
======================================

Slicy as a whole is distributed under the GNU Affero General Public License,
version 3 (AGPL-3.0). The full text is in the file LICENSE and is shown in the app
under "About this app". The complete source code, including the build scripts,
belongs to the project the app was built from:

    https://github.com/MADTreasures/Slicy

Slicy is not a product of Bambu Lab and is not connected with Bambu Lab.

The app contains the following third-party components. Each of them stays under its
own licence; the texts of these licences are part of the respective source packages,
which the build scripts in native/scripts fetch from the locations given below.

Slicing engine
--------------

Bambu Studio 02.09.02.65 (libslic3r and the libraries in its source tree)
    Copyright (c) Bambu Lab; based on PrusaSlicer, copyright (c) Prusa Research,
    which is based on Slic3r, copyright (c) Alessandro Ranellucci and the RepRap
    community.
    Licence: AGPL-3.0
    Source: https://github.com/bambulab/BambuStudio (tag v02.09.02.65)
    Changes made for this app: native/patches/bambustudio-headless.patch

    Also taken from Bambu Studio, under the same licence: the printer, filament
    and process profiles for the Bambu Lab H2D, the translations of the setting
    names, and the root certificates of Bambu Lab's printer certificate authority.

Libraries inside the Bambu Studio source tree that are part of the engine:

    admesh                       GPL-2.0-or-later
    Anti-Grain Geometry 2.4      Modified BSD licence
    ankerl::unordered_dense      MIT
    Boost.Nowide                 Boost Software License 1.0
    Clipper                      Boost Software License 1.0
    Clipper2                     Boost Software License 1.0
    Eigen 3.3.7                  MPL-2.0
    fast_float                   Apache-2.0 or MIT or Boost Software License 1.0
    GLU libtess (SGI)            SGI Free Software License B 2.0
    libigl                       MPL-2.0
    libnest2d                    LGPL-3.0
    MCUT                         GPL-3.0
    miniz                        MIT
    nanosvg                      zlib licence
    nlohmann/json                MIT
    Qhull                        Qhull licence (permissive)
    semver                       MIT
    Shiny profiler               MIT
    stb_truetype                 MIT or public domain

Libraries that the engine is linked with (built by native/scripts/build-android-deps.sh):

    Boost 1.84.0                 Boost Software License 1.0
        https://github.com/boostorg/boost
    CGAL 5.6.2                   GPL-3.0-or-later (some packages LGPL-3.0-or-later)
        https://github.com/CGAL/cgal
    GMP 6.3.0                    LGPL-3.0-or-later or GPL-2.0-or-later
        https://gmplib.org
    MPFR 4.2.1                   LGPL-3.0-or-later
        https://www.mpfr.org
    oneTBB 2021.13.0             Apache-2.0
        https://github.com/uxlfoundation/oneTBB
    NLopt 2.7.1                  MIT; contains algorithms under LGPL-2.1-or-later
        https://github.com/stevengj/nlopt
    cereal 1.3.2                 BSD-3-Clause
        https://github.com/USCiLab/cereal
    Expat 2.7.1                  MIT
        https://github.com/libexpat/libexpat
    libpng 1.6.43                PNG Reference Library License version 2
        https://github.com/pnggroup/libpng
    libnoise 1.0.0               LGPL-2.1-or-later
        https://github.com/bambulab/libnoise
    zlib (Android NDK)           zlib licence
    libc++ (Android NDK r28c)    Apache-2.0 with LLVM exceptions

Printer connection
------------------

    Certificates of the certificate authorities that sign the certificates of
    Bambu Lab printers: root and cross certificates from Bambu Studio
    (resources/cert/printer.cer), device CA certificates as collected by the
    ha-bambulab project (pybambu/certs).

    The connection code itself (MQTT, FTPS, discovery) is part of Slicy and was
    written for it; it uses no third-party library.

App
---

    Kotlin standard library      Apache-2.0    https://kotlinlang.org
    kotlinx.coroutines           Apache-2.0    https://github.com/Kotlin/kotlinx.coroutines
    kotlinx.serialization        Apache-2.0    https://github.com/Kotlin/kotlinx.serialization
    AndroidX: Jetpack Compose (UI, Foundation, Material 3, Material Icons),
    Activity, Lifecycle, Core    Apache-2.0    https://developer.android.com/jetpack/androidx

Licence texts
-------------

AGPL-3.0: file LICENSE.
GPL-3.0, GPL-2.0, LGPL-3.0, LGPL-2.1: https://www.gnu.org/licenses/
MPL-2.0: https://www.mozilla.org/MPL/2.0/
Apache-2.0: https://www.apache.org/licenses/LICENSE-2.0
Boost Software License 1.0: https://www.boost.org/LICENSE_1_0.txt
The texts of the remaining licences are in the source packages named above.
