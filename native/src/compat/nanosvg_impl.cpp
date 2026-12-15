// The SVG parser that libslic3r uses is a single-header library; Bambu Studio compiles its
// implementation as part of the desktop GUI. The headless build compiles it here instead.
#include <cmath>
#include <cstdio>
#include <cstdlib>
#include <cstring>

#define NANOSVG_IMPLEMENTATION
#include "nanosvg/nanosvg.h"
