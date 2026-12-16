# Patches for OCCT

`native/scripts/build-occt.sh` builds Open CASCADE Technology 7.6.0 (tag `V7_6_0`) for the
STEP import. It applies two kinds of patches to the sources:

1. the patch Bambu Studio applies to its OCCT, `deps/OCCT/0001-OCCT-fix.patch` in the Bambu
   Studio sources (it is not copied into this repository), and then
2. the `*.patch` files of this directory, in the order of their names.

A patch here is a `git diff` of the OCCT checkout, with paths relative to its root. After
adding or changing one, remove `native/.work/src/OCCT` and run the script again: it clones
the sources anew and rebuilds for the platform it is called for.

## 01-no-host-lookup.patch

Changes `src/OSD/OSD_Host.cxx` so that it calls no network or host name function:

* `OSD_Host::InternetAddress()` looked up the address of the machine with `gethostbyname()`.
  It returns an empty string now.
* `OSD_Host::HostName()` asked for the name of the machine with `gethostname()`. It returns
  `"localhost"` now.

Why: the engine must not refer to any network function, the app reaches the network only
from its Kotlin code. `InternetAddress()` is called by OCCT's STEP *writer*
(`STEPConstruct_AP203Context` puts the first three numbers of the address into the file as
the id of an organisation), and the writer cannot be separated from the reader: both hang on
`STEPControl_Controller`. Without the patch every program that reads a STEP file with OCCT
would import `gethostbyname`. With it the writer leaves that id as `IP`. `HostName()` has
one caller left, `UTL::LocalHost()`, which nothing in OCCT calls.

The script checks after each build that no object file in the libraries refers to a socket,
name service or host name function, and stops if one does.
