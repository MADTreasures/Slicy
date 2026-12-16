# STEP sample files

STEP files (schema AP214) for tests of the STEP import. OCCT 7.6.0, the library that also
reads them, wrote them: `make-samples.cpp` in this directory builds the shapes and writes the
files, the damaged copies in `bad/` included.

| File                   | Contents                                                              | Length unit |
|------------------------|-----------------------------------------------------------------------|-------------|
| `box.step`             | part "Box", a box of 20 x 30 x 10 mm                                  | mm          |
| `cylinder-hole.step`   | part "CylinderWithHole", a cylinder (radius 10 mm, height 20 mm) with a hole of radius 4 mm along its axis | mm |
| `box-inch.step`        | part "InchBox", a box of 1 x 2 x 0.5 inch; the numbers in the file are 1, 2 and 0.5 | inch |
| `assembly-colors.step` | assembly "Bracket" of a red plate "Base" (40 x 30 x 5 mm) and a blue cylinder "Pin" (radius 4 mm, height 12 mm) standing on the middle of the plate. The pin is modelled at the origin and gets its place from the assembly. | mm |
| `names-utf8.step`      | assembly "Gehäuse" of a 10 mm cube "Würfel", a pin "Stift Ø3 – 2 €" (diameter 3 mm, height 10 mm) and a badge "Smiley 😀" (diameter 6 mm, 1 mm thick), side by side. The names are in UTF-8, as OCCT writes them. | mm |
| `names-escaped.step`   | the same, with the names in the escapes of ISO 10303-21 that other CAD programs write: `Geh\X\E4use`, `W\X2\00FC\X0\rfel`, `Stift \X2\00D8\X0\3 \X2\2013\X0\ 2 \X2\20AC\X0\`, `Smiley \X4\0001F600\X0\` | mm |
| `open-shell.step`      | "OpenBox", the five faces of a 20 x 20 x 10 mm box without its top: a surface that encloses no volume | mm |

Only `cylinder-hole.step` describes the edges of its faces also by curves in the parameter
space of the faces ("pcurves", OCCT's default and what many CAD programs write). The other
files have the curves in space only, which makes them about half as long (6 to 16 KB); the
reader computes the missing curves itself.

## What reading them gives

Read the way Bambu Studio's `STEP.cpp` does it (lengths converted to millimetres, linear
deflection 0.003 mm, angular deflection 0.5), OCCT 7.6.0 gives the same numbers on x86-64
Linux and in its build for 64 bit ARM Android (run as a static program in the qemu emulator,
not on a phone):

| File                   | Solids: name (object)               | Triangles      | Volume of the mesh (mm³)   | Bounding box (mm)           |
|------------------------|-------------------------------------|----------------|----------------------------|-----------------------------|
| `box.step`             | Box (Box)                           | 12             | 6000.000                   | 0 0 0 .. 20 30 10           |
| `cylinder-hole.step`   | CylinderWithHole (CylinderWithHole) | 1188           | 5277.128                   | -10 -9.999 0 .. 10 9.999 20 |
| `box-inch.step`        | InchBox (InchBox)                   | 12             | 16387.063                  | 0 0 0 .. 25.4 50.8 12.7     |
| `assembly-colors.step` | Base (Bracket), Pin (Bracket)       | 12 + 456       | 6000.000 + 602.886         | 0 0 0 .. 40 30 17           |
| `names-utf8.step`, `names-escaped.step` | Würfel, Stift Ø3 – 2 €, Smiley 😀 (Gehäuse); see "Names" | 12 + 280 + 396 | 1000.000 + 70.594 + 28.256 | 0 0 0 .. 26 10 10 |
| `open-shell.step`      | OpenBox (OpenBox), a shell          | 10             | none; area 1200.000 mm²    | 0 0 0 .. 20 20 10           |

"Object" is the name `STEP.cpp` gives the whole model: the name of the top level shape.
The colours of the assembly are red (1, 0, 0) for "Base" and blue (0, 0, 1) for "Pin", in
the file the predefined colours `red` and `blue`; `STEP.cpp` does not read colours. The
exact volume of the cylinder with the hole is 5277.876 mm³ and that of the pin 603.186 mm³:
the meshes are a little smaller because flat facets stand in for the round faces.
`STEP.cpp` takes the open shell like a solid, meshes it and puts its name on the list of
unclosed shells (`Step::get_unclosed_shells()`); a volume computed from its mesh means
nothing.

### Comparing results between platforms

Only the numbers agree between x86-64 and arm64: the counts of solids, faces, nodes and
triangles, volumes, areas and bounding boxes. Compare them with a tolerance; the values above
are rounded to three decimals. The meshes themselves differ: their vertices are the same bit
for bit, but OCCT joins them into triangles differently on the two processors. Of the 1188
triangles of `cylinder-hole.step` 138 exist on one of them only, of the 456 of "Pin" 246, of
the 12 of `box-inch.step` 4; only the meshes of "Box", "Base", "Würfel" and the open shell
are the same. Each platform gives the same mesh on every run. So a test must not compare
triangle lists, hashes of meshes, or 3MF files or G-code made from an imported STEP file with
ones made on another platform; such reference files are needed once per platform.

### Names

OCCT reads the names of `names-utf8.step` and of `names-escaped.step` alike, as the UTF-16
code units of "Gehäuse", "Würfel", "Stift Ø3 – 2 €" and "Smiley 😀" (the last one with the
surrogate pair D83D DE00). These are the names an import should show.

`STEP.cpp` of Bambu Studio 02.09.02.65 turns them into something else on Linux and Android
(`step_extended_name_to_utf8()`, `StepPreProcessor::isUtf8()`, `getNamedSolids()`):

* "Gehäuse" and "Würfel" have no letter above U+00FF, so they are taken as single bytes
  (ISO 8859-1). `isUtf8()` rejects those bytes, and the names become the numbers "1" and "2".
* "Stift Ø3 – 2 €" is converted to correct UTF-8, which `getNamedSolids()` rejects all the
  same: `isUtf8()` does not accept a two byte sequence (`preNum(...) > 2`), so every letter
  from U+0080 to U+07FF fails it (Latin-1 such as "Ø", Greek, Cyrillic, ...). The name
  becomes "3".
* "Smiley 😀" becomes "Smiley ��" (two U+FFFD): the UTF-16 code units are widened one by one
  into the 32 bit `wchar_t` of these platforms, and the two halves of the surrogate pair are
  then replaced as invalid.

So `STEP.cpp` as it is gives the solids "2", "3" and "Smiley ��" of the object "1". Whoever
enables the import has to convert the code units to UTF-8 directly (decoding surrogate pairs)
and check the result with a correct UTF-8 test; ASCII names are not affected.

## Damaged files (`bad/`)

| File                           | Made from            | Damage                                                                        | OCCT's check after reading (`ModelCheckList()`) |
|--------------------------------|----------------------|-------------------------------------------------------------------------------|-------------------------------------------------|
| `bad/wrong-type.step`          | `box.step`           | `#12`, the origin of the part's coordinate system, is a `DIRECTION` instead of a `CARTESIAN_POINT` | 1 fail |
| `bad/unchecked-reference.step` | `cylinder-hole.step` | the pcurve `#71` refers to the direction `#40` instead of the line `#72`      | no fail                                         |
| `bad/deep-nesting.sh`          | -                    | writes a file whose one entity holds lists nested 200000 levels deep (400 KB); `bad/deep-nesting.sh [levels] > deep-nesting.step` | not reached |

OCCT 7.6 does not reject these files, it crashes the program that reads them, on x86-64 and on
arm64 alike:

* The first two crash in `STEPCAFControl_Reader::Transfer()` with a null pointer access
  (SIGSEGV): a reference of the wrong type leaves an empty handle behind, which the
  translation of the geometry then uses. One wrong reference is enough: of 480 copies of the
  samples with one reference each changed to an entity of another type, 126 crashed the
  reader on both processors, 4 of those without any fail in OCCT's check. In none of the 480
  did an exception reach the caller.
* The third one overflows the stack in `ReadFile()`: lists are read recursively, with about
  120 to 130 bytes of stack per level. `STEP.cpp` reads in a thread with a stack of 4 MiB;
  with a stack of that size, 32000 levels (a file of 64 KB) crash the reader on arm64 and
  36000 levels on x86-64, while 28000 levels are reported as unreadable. With a stack large
  enough OCCT reports the file as unreadable: the default of 200000 levels needs more than
  24 MiB (32 MiB were enough). Real files nest lists a few levels deep.

A `try`/`catch` does not help against a crash of this kind; `native/scripts/occt/README.md`
says what the import has to do instead. The expected result of a test with these files: the
import reports that the file could not be read, and the program that started it survives. On
the PC, a test has to read each of them in a child process.

## Making them again

Build OCCT for the PC, compile the program against it and run it:

    native/scripts/build-occt.sh host
    P=native/.work/host/occt
    c++ -std=c++17 -O1 -DOCC_CONVERT_SIGNALS -I$P/include/opencascade \
        native/tests/data/step/make-samples.cpp -o /tmp/make-samples -L$P/lib \
        -lTKXDESTEP -lTKSTEP -lTKSTEP209 -lTKSTEPAttr -lTKSTEPBase -lTKXCAF -lTKXSBase -lTKVCAF \
        -lTKCAF -lTKLCAF -lTKCDF -lTKV3d -lTKService -lTKMesh -lTKBO -lTKPrim -lTKHLR \
        -lTKShHealing -lTKTopAlgo -lTKGeomAlgo -lTKBRep -lTKGeomBase -lTKG3d -lTKG2d -lTKMath \
        -lTKernel -pthread -ldl
    /tmp/make-samples native/tests/data/step

The time stamp in the header of the files is fixed, so all files but one come out the same
byte for byte. In `assembly-colors.step` OCCT writes the two colours in an order that depends
on memory addresses: the file comes out in one of two forms that differ only in which colour
is written first. The file of `bad/deep-nesting.sh` is not kept here; the script writes it
when it is needed.
