# STEP sample files

Small STEP files (schema AP214) for testing the STEP import. They were written by
OCCT 7.6.0, the library that also reads them: `make-samples.cpp` in this directory builds
the shapes and writes the files.

| File                   | Contents                                                              | Length unit |
|------------------------|-----------------------------------------------------------------------|-------------|
| `box.step`             | part "Box", a box of 20 x 30 x 10 mm                                  | mm          |
| `cylinder-hole.step`   | part "CylinderWithHole", a cylinder (radius 10 mm, height 20 mm) with a hole of radius 4 mm along its axis | mm |
| `box-inch.step`        | part "InchBox", a box of 1 x 2 x 0.5 inch; the numbers in the file are 1, 2 and 0.5 | inch |
| `assembly-colors.step` | assembly "Bracket" of a red plate "Base" (40 x 30 x 5 mm) and a blue cylinder "Pin" (radius 4 mm, height 12 mm) standing on the middle of the plate. The pin is modelled at the origin and gets its place from the assembly. | mm |

## What reading them gives

Read the way Bambu Studio's `STEP.cpp` does it (lengths converted to millimetres, linear
deflection 0.003 mm, angular deflection 0.5), OCCT 7.6.0 gives the same on x86-64 Linux and
in its build for 64 bit ARM Android (run as a static program in the qemu emulator, not on a
phone):

| File                   | Solids: name (object)        | Triangles | Volume of the mesh (mm³) | Bounding box (mm)              |
|------------------------|------------------------------|-----------|--------------------------|--------------------------------|
| `box.step`             | Box (Box)                    | 12        | 6000.000                 | 0 0 0 .. 20 30 10              |
| `cylinder-hole.step`   | CylinderWithHole (CylinderWithHole) | 1188 | 5277.128               | -10 -9.999 0 .. 10 9.999 20    |
| `box-inch.step`        | InchBox (InchBox)            | 12        | 16387.063                | 0 0 0 .. 25.4 50.8 12.7        |
| `assembly-colors.step` | Base (Bracket), Pin (Bracket) | 12 + 456 | 6000.000 + 602.886       | 0 0 0 .. 40 30 17              |

"Object" is the name `STEP.cpp` gives the whole model: the name of the top level shape.
The colours of the assembly are red (1, 0, 0) for "Base" and blue (0, 0, 1) for "Pin", in
the file the predefined colours `red` and `blue`; `STEP.cpp` does not read colours. The
exact volume of the cylinder with the hole is 5277.876 mm³ and that of the pin
603.186 mm³: the meshes are a little smaller because flat facets stand in for the round
faces.

## Making them again

Build OCCT for the PC, compile the program against it and run it:

    native/scripts/build-occt.sh host
    P=native/.work/host/occt
    c++ -std=c++17 -O1 -I$P/include/opencascade native/tests/data/step/make-samples.cpp \
        -o /tmp/make-samples -L$P/lib \
        -lTKXDESTEP -lTKSTEP -lTKSTEP209 -lTKSTEPAttr -lTKSTEPBase -lTKXCAF -lTKXSBase -lTKVCAF \
        -lTKCAF -lTKLCAF -lTKCDF -lTKV3d -lTKService -lTKMesh -lTKBO -lTKPrim -lTKHLR \
        -lTKShHealing -lTKTopAlgo -lTKGeomAlgo -lTKBRep -lTKGeomBase -lTKG3d -lTKG2d -lTKMath \
        -lTKernel -pthread -ldl
    /tmp/make-samples native/tests/data/step

The time stamp in the header of the files is fixed, so `box.step`, `cylinder-hole.step` and
`box-inch.step` come out the same byte for byte. In `assembly-colors.step` OCCT writes the
two colours in an order that depends on memory addresses: the file comes out in one of two
forms that differ only in which colour is written first.
