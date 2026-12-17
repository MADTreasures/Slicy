# OCCT for the STEP import

`native/scripts/build-occt.sh` builds Open CASCADE Technology 7.6.0 (tag `V7_6_0`) for the
STEP import. This directory holds what the script uses besides: the patches for OCCT and the
checks of the built libraries. The last sections are for whoever enables the import: what
OCCT does with damaged files, and what that asks of the app.

## Patches

The script applies two kinds of patches to the sources:

1. the patch Bambu Studio applies to its OCCT, `deps/OCCT/0001-OCCT-fix.patch` in the Bambu
   Studio sources (it is not copied into this repository), and then
2. the `*.patch` files of this directory, in the order of their names.

A patch here is a `git diff` of the OCCT checkout, with paths relative to its root. After
adding or changing one, remove `native/.work/src/OCCT` and run the script again: it clones
the sources anew and rebuilds for the platform it is called for. The script notes which
patches it applied and what the checkout looked like afterwards, and it does not build from a
checkout that has changed since (a patch undone, a file edited or added).

### 01-no-host-lookup.patch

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

## Checks of every build

The script checks the libraries in the build directory before it installs anything. A build
that fails the checks is not installed, and the prefix keeps what it had. After installing,
the script makes sure that the prefix holds exactly the libraries it checked; if not, it
removes the prefix again.

1. The libraries have to be exactly the 26 the engine links.
2. `test-check-symbols.sh` compiles three objects with the compiler of the build.
   The first calls network functions the way OCCT's code would. The C library gives
   some of them other names (`__recv_chk`, `__res_init`, ...). The check must report every
   reference and let the harmless second object pass.
   A third object checks that both an external C++ call with a `std::` argument and an
   invalid mangled name fail the import check.
3. `check-symbols.sh` lists every name the libraries refer to, with the object that refers
   to it, in `occt.undefined.txt`, and the names they need from outside in `occt.imports.txt`
   (both in `native/.work/host/build/` or `native/.work/android/<abi>/build/`). It fails
   * if any object refers to a function that reaches the network or starts another program:
     sockets, name and address lookup, the resolver, network interfaces, the name and id of
     the host, remote execution, RPC, `system`, `popen`, `fork`, `exec...`. Names count
     without the decorations of the C libraries, so `__recv_chk` is `recv`;
   * for Android, if the libraries need a C name from outside that `android-imports.txt`
     does not list. The list holds the 194 names OCCT 7.6.0 for arm64-v8a needs from
     Android's libc, libm, libdl and liblog, from the C++ runtime and from the compiler's
     helper functions, each one looked at. For the PC there is no such list, its C library
     differs between distributions.
   * for Android, if a mangled C++ import fails to demangle to a C++ runtime name. The NDK's
     `llvm-cxxfilt` writes `occt.demangled.txt` in the order of `occt.imports.txt`. The check
     accepts `std::`, `__cxxabiv1::`, operators new and delete and the corresponding type
     information, vtables and VTTs. This includes the NDK's `std::__ndk1::__sort`
     templates with a leading `void` and its standard stream adjustment thunks.

When a newer OCCT, a new patch or another ABI needs another name, the check stops and names
it. Find out what it is for (`occt.undefined.txt` names the object). Add C names to the list
only if they neither reach the network nor start a program. The list cannot approve C++
names. Remove any unexpected C++ dependency instead. A change of the check scripts or
of the list makes the next run of the script check the installed build again, without
compiling anything.

## Linking

The script prints at its end how to compile and link against the libraries. Two points of it:

* OCCT was compiled with `OCC_CONVERT_SIGNALS` defined. The macro changes inline functions of
  `Standard_ErrorHandler.hxx` (constructor, destructor and callbacks of
  `Standard_ErrorHandler::Callback`, the base class of `Standard_Mutex`), so code compiled
  against the headers has to define it as well; otherwise the program has two different
  definitions of these functions. `find_package(OpenCASCADE)` adds it to the targets of the
  directory that calls it, in Release builds only; other builds have to define it themselves.
* On Android the libraries need `log` and `dl` (`${CMAKE_DL_LIBS}`). A static executable
  (`-static`, as `slicy_cli` is linked) cannot have `log`, the NDK has no static liblog: leave
  it out and give the program a stand-in for `__android_log_write`. It still needs `dl`:
  `dlopen()` and its relatives are in the NDK's static libdl, not in its static libc.

## Range checks are compiled out

OCCT's build defines `No_Exception` for release builds unless `BUILD_RELEASE_DISABLE_EXCEPTIONS`
is switched off, and the script leaves it on, as Bambu Studio's build does. `No_Exception`
removes the checks of `Standard_OutOfRange_Raise_if()`, `Standard_NullObject_Raise_if()` and
their relatives: an index out of range or an empty handle that a checked build would answer
with a `Standard_Failure` goes on unchecked, and reads or writes wherever it points.

Switching the checks on was tried once, for the PC (x86-64), with the files of the next
section: it changes nothing there. All 126 crashing copies of the samples, both damaged files
of `native/tests/data/step/bad/` and the deeply nested file still crash the reader the same
way, because they fail in places that no such check guards (handles are used without one).
The checks cost a reader linked like `libslicy.so` 2.07 MB more (22.40 MB instead of 20.34
MB stripped, 10 %, 0.86 MB more compressed) and about 12 % more processor time for reading
and meshing a file of twelve solids; the results were the same. So the build keeps Bambu
Studio's choice. What protects the app from damaged files, whatever goes wrong in the reader,
is the separate process of the next section.

## Damaged files crash the reader

OCCT 7.6 is not safe against damaged or hostile files; `native/tests/data/step/README.md`
describes test files for both of the following.

* A reference to an entity of the wrong type, one changed `#` number, crashes `Transfer()`
  with a null pointer access (SIGSEGV), on x86-64 and on arm64. Of 480 such copies of the
  samples, 126 crashed the reader on both. OCCT's own check of the file
  (`ModelCheckList()` after `ReadFile()`) reported a fail for 122 of them, for 4 none. In
  none of the 480 did an exception reach the caller.
* Deeply nested lists overflow the stack in `ReadFile()`, with about 120 to 130 bytes per
  level: in a thread with the 4 MiB of stack `STEP.cpp` gives its reader, a file of 64 KB is
  enough.

A `try`/`catch` cannot contain either. OCCT can turn signals into exceptions
(`OSD::SetSignal()`), but that is no way out in the app's process: the Android runtime uses
SIGSEGV itself (for null checks and to detect stack overflows), and after an access through a
wrong pointer or past the end of the stack nothing ensures that the process is still sound.
The engine is loaded into the app's process, so a crash of the reader would end the app, and
everything the user was doing with it.

So the import has to read STEP files in a process of its own that may crash:

* In the app, call `StepConverter.convert` in a non-exported `Service` with its own
  `android:process` and `android:isolatedProcess="true"`. It has no permissions and no
  access to the app's private paths.
* Hand the service two `ParcelFileDescriptor`s for separate regular files. It reads the
  input with `STEPCAFControl_Reader::ChangeReader().ReadStream(name, stream)` and writes
  a versioned `.slicystep` result (see `native/src/core/step_result.cpp`). Upstream Bambu Studio
  02.09.02.65 reads by path (`isUtf8File()` and `ReadFile()`). It never calls
  `StepPreProcessor::preprocess()`, so the GBK conversion that writes `temp.step` never runs.
* Pass the result to `EngineSession.openFile` only after success. If the process dies,
  discard the output, report a file error and start a new process for the next file.
* On a PC use `slicy_cli step-convert input.step output.slicystep` as a child process.
  Direct host imports are reserved for trusted fixtures.

The headless patch transports exceptions from the loader and meshing threads through a
future. The caller catches OCCT's `Standard_Failure` separately from C++ standard exceptions.
Only process isolation contains fatal signals.

Tests of the import with the files of `native/tests/data/step/bad/` expect an error report
and a process that survives; on the PC each file is read in a child process.

## Names

OCCT reads names with letters outside ASCII correctly, but `STEP.cpp` of Bambu Studio
02.09.02.65 turns them into numbers or replacement characters on Linux and Android ("Würfel"
becomes "2"). The headless patch converts OCCT's UTF-16 directly to UTF-8 and validates
the result. See `native/tests/data/step/README.md`, section "Names", for examples.
