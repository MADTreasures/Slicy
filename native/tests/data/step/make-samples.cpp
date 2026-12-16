// Makes the STEP files of this directory with OCCT itself (README.md says how to build it):
//
//   make-samples <output directory>
//
// writes the samples into the directory and the damaged files into its subdirectory bad/.
// The time stamp in the file header is set to a fixed value, so making the files again gives
// the same bytes. The exception is assembly-colors.step: OCCT writes its colours in an order
// that depends on memory addresses (README.md).
#include <APIHeaderSection_MakeHeader.hxx>
#include <BRepAlgoAPI_Cut.hxx>
#include <BRepPrimAPI_MakeBox.hxx>
#include <BRepPrimAPI_MakeCylinder.hxx>
#include <BRep_Builder.hxx>
#include <IFSelect_ReturnStatus.hxx>
#include <Interface_Static.hxx>
#include <Quantity_Color.hxx>
#include <STEPCAFControl_Writer.hxx>
#include <STEPControl_Controller.hxx>
#include <TCollection_ExtendedString.hxx>
#include <TCollection_HAsciiString.hxx>
#include <TDF_Label.hxx>
#include <TDataStd_Name.hxx>
#include <TDocStd_Document.hxx>
#include <TopExp_Explorer.hxx>
#include <TopLoc_Location.hxx>
#include <TopoDS_Face.hxx>
#include <TopoDS_Shape.hxx>
#include <TopoDS_Shell.hxx>
#include <XCAFApp_Application.hxx>
#include <XCAFDoc_ColorTool.hxx>
#include <XCAFDoc_DocumentTool.hxx>
#include <XCAFDoc_ShapeTool.hxx>
#include <gp_Ax2.hxx>
#include <gp_Trsf.hxx>

#include <cstdio>
#include <filesystem>
#include <fstream>
#include <sstream>
#include <string>
#include <utility>
#include <vector>

namespace {

// What a CAD program keeps of a model: shapes with names, colours and their places in
// assemblies. Lengths are millimetres, names UTF-8.
struct Document
{
    Handle(TDocStd_Document)  doc;
    Handle(XCAFDoc_ShapeTool) shapes;
    Handle(XCAFDoc_ColorTool) colors;

    Document()
    {
        XCAFApp_Application::GetApplication()->NewDocument(TCollection_ExtendedString("BinXCAF"), doc);
        shapes = XCAFDoc_DocumentTool::ShapeTool(doc->Main());
        colors = XCAFDoc_DocumentTool::ColorTool(doc->Main());
    }
    ~Document() { XCAFApp_Application::GetApplication()->Close(doc); }

    TDF_Label add_part(const TopoDS_Shape& shape, const char* name)
    {
        const TDF_Label part = shapes->AddShape(shape, Standard_False);
        TDataStd_Name::Set(part, TCollection_ExtendedString(name, Standard_True));
        return part;
    }

    TDF_Label add_part(const TopoDS_Shape& shape, const char* name, double red, double green, double blue)
    {
        const TDF_Label part = add_part(shape, name);
        colors->SetColor(part, Quantity_Color(red, green, blue, Quantity_TOC_RGB), XCAFDoc_ColorSurf);
        return part;
    }

    TDF_Label add_assembly(const char* name)
    {
        const TDF_Label assembly = shapes->NewShape();
        TDataStd_Name::Set(assembly, TCollection_ExtendedString(name, Standard_True));
        return assembly;
    }

    void place(const TDF_Label& assembly, const TDF_Label& part, double x, double y, double z)
    {
        gp_Trsf move;
        move.SetTranslation(gp_Vec(x, y, z));
        shapes->AddComponent(assembly, part, TopLoc_Location(move));
    }
};

// How the edges of faces are written: always as curves in space, and with `Pcurves` also as
// curves in the parameter space of their faces (OCCT's default, and what many CAD programs
// write). Without them the reader has to compute those curves itself, and the files are about
// half as long.
enum EdgeCurves { SpaceCurves = 0, Pcurves = 1 };

// Writes the document with `unit` ("MM" or "INCH") as the length unit of the file.
bool write(const Document& document, const char* unit, EdgeCurves curves, const std::string& dir, const char* file)
{
    // OCCT's writer takes the unit for the numbers from the global parameter at the moment
    // it is created, and the unit the file declares when it transfers the shapes. So the
    // parameters are set first (Init() makes them known), then the writer is created.
    STEPControl_Controller::Init();
    if (!Interface_Static::SetCVal("write.step.schema", "AP214IS") || !Interface_Static::SetCVal("write.step.unit", unit)
        || !Interface_Static::SetIVal("write.surfacecurve.mode", curves))
        return false;

    STEPCAFControl_Writer writer;
    writer.SetColorMode(Standard_True);
    writer.SetNameMode(Standard_True);
    if (!writer.Transfer(document.doc, STEPControl_AsIs))
        return false;

    APIHeaderSection_MakeHeader header(writer.ChangeWriter().Model());
    header.SetName(new TCollection_HAsciiString(file));
    header.SetTimeStamp(new TCollection_HAsciiString("2025-01-01T00:00:00"));
    header.SetAuthorValue(1, new TCollection_HAsciiString("Slicy test data"));
    header.SetOrganizationValue(1, new TCollection_HAsciiString("Slicy"));
    return writer.Write((dir + "/" + file).c_str()) == IFSelect_RetDone;
}

std::string read_file(const std::string& path)
{
    std::ifstream     in(path, std::ios::binary);
    std::stringstream text;
    text << in.rdbuf();
    return text.str();
}

// box.step: a 20 x 30 x 10 mm box
bool box(const std::string& dir)
{
    Document document;
    document.add_part(BRepPrimAPI_MakeBox(20.0, 30.0, 10.0).Shape(), "Box");
    return write(document, "MM", SpaceCurves, dir, "box.step");
}

// cylinder-hole.step: a cylinder (radius 10 mm, height 20 mm) with a hole of radius 4 mm
// along its axis; the one file with pcurves
bool cylinder_with_hole(const std::string& dir)
{
    const TopoDS_Shape cylinder = BRepPrimAPI_MakeCylinder(10.0, 20.0).Shape();
    const TopoDS_Shape drill    = BRepPrimAPI_MakeCylinder(gp_Ax2(gp_Pnt(0.0, 0.0, -1.0), gp::DZ()), 4.0, 22.0).Shape();
    BRepAlgoAPI_Cut    cut(cylinder, drill);
    if (!cut.IsDone())
        return false;
    // the result is a compound holding the one solid
    TopExp_Explorer solid(cut.Shape(), TopAbs_SOLID);
    if (!solid.More())
        return false;

    Document document;
    document.add_part(solid.Current(), "CylinderWithHole");
    return write(document, "MM", Pcurves, dir, "cylinder-hole.step");
}

// box-inch.step: a 1 x 2 x 0.5 inch box in a file whose length unit is the inch: the numbers
// in the file are 1, 2 and 0.5
bool inch_box(const std::string& dir)
{
    Document document;
    document.add_part(BRepPrimAPI_MakeBox(25.4, 50.8, 12.7).Shape(), "InchBox");
    return write(document, "INCH", SpaceCurves, dir, "box-inch.step");
}

// assembly-colors.step: the assembly "Bracket" of a red plate "Base" (40 x 30 x 5 mm) and a
// blue cylinder "Pin" (radius 4 mm, height 12 mm). The pin is modelled at the origin and put
// onto the middle of the plate by its placement in the assembly.
bool assembly(const std::string& dir)
{
    Document        document;
    const TDF_Label base    = document.add_part(BRepPrimAPI_MakeBox(40.0, 30.0, 5.0).Shape(), "Base", 1.0, 0.0, 0.0);
    const TDF_Label pin     = document.add_part(BRepPrimAPI_MakeCylinder(4.0, 12.0).Shape(), "Pin", 0.0, 0.0, 1.0);
    const TDF_Label bracket = document.add_assembly("Bracket");
    document.place(bracket, base, 0.0, 0.0, 0.0);
    document.place(bracket, pin, 20.0, 15.0, 5.0);
    document.shapes->UpdateAssemblies();
    return write(document, "MM", SpaceCurves, dir, "assembly-colors.step");
}

// The names of names-utf8.step: letters of Latin-1, letters beyond it, and one beyond the 16 bit
// range of UTF-16 (a surrogate pair there). Each with the escapes of ISO 10303-21 that
// names-escaped.step has instead.
const char* const housing_name = "Geh\u00e4use";
const char* const cube_name    = "W\u00fcrfel";
const char* const pin_name     = "Stift \u00d83 \u2013 2 \u20ac";
const char* const smiley_name  = "Smiley \U0001F600";
const std::vector<std::pair<std::string, std::string>> escaped_names{
    {housing_name, "Geh\\X\\E4use"},
    {cube_name, "W\\X2\\00FC\\X0\\rfel"},
    {pin_name, "Stift \\X2\\00D8\\X0\\3 \\X2\\2013\\X0\\ 2 \\X2\\20AC\\X0\\"},
    {smiley_name, "Smiley \\X4\\0001F600\\X0\\"},
};

// names-utf8.step: the assembly "Gehäuse" of a 10 mm cube "Würfel", a pin "Stift Ø3 – 2 €"
// (diameter 3 mm, height 10 mm) and a badge "Smiley 😀" (diameter 6 mm, 1 mm thick). OCCT's
// writer puts the names into the file as they are, in UTF-8.
bool names(const std::string& dir)
{
    Document        document;
    const TDF_Label cube    = document.add_part(BRepPrimAPI_MakeBox(10.0, 10.0, 10.0).Shape(), cube_name);
    const TDF_Label pin     = document.add_part(BRepPrimAPI_MakeCylinder(1.5, 10.0).Shape(), pin_name);
    const TDF_Label smiley  = document.add_part(BRepPrimAPI_MakeCylinder(3.0, 1.0).Shape(), smiley_name);
    const TDF_Label housing = document.add_assembly(housing_name);
    document.place(housing, cube, 0.0, 0.0, 0.0);
    document.place(housing, pin, 15.0, 5.0, 0.0);
    document.place(housing, smiley, 23.0, 5.0, 0.0);
    document.shapes->UpdateAssemblies();
    return write(document, "MM", SpaceCurves, dir, "names-utf8.step");
}

// names-escaped.step: names-utf8.step with the names written the way ISO 10303-21 asks for
// letters outside ASCII and many CAD programs write them: \X\ (one ISO 8859-1 letter),
// \X2\ (UTF-16 code units), \X4\ (code points)
bool escaped_names_copy(const std::string& dir)
{
    std::string step = read_file(dir + "/names-utf8.step");
    const auto replace_all = [&step](const std::string& from, const std::string& to) {
        int count = 0;
        for (size_t at = step.find(from); at != std::string::npos; at = step.find(from, at + to.size()), ++count)
            step.replace(at, from.size(), to);
        return count;
    };
    // each name is in the file twice, as the id and as the name of its product
    for (const auto& name : escaped_names)
        if (replace_all("'" + name.first + "'", "'" + name.second + "'") != 2)
            return false;
    if (replace_all("FILE_NAME('names-utf8.step'", "FILE_NAME('names-escaped.step'") != 1)
        return false;
    std::ofstream out(dir + "/names-escaped.step", std::ios::binary);
    out << step;
    return bool(out);
}

// open-shell.step: "OpenBox", the five faces of a 20 x 20 x 10 mm box without its top: a
// surface that encloses no volume, which STEP.cpp reports as an unclosed shell
bool open_shell(const std::string& dir)
{
    BRepPrimAPI_MakeBox box(20.0, 20.0, 10.0);
    const TopoDS_Face   top = box.TopFace();
    BRep_Builder        builder;
    TopoDS_Shell        shell;
    builder.MakeShell(shell);
    for (TopExp_Explorer face(box.Shape(), TopAbs_FACE); face.More(); face.Next())
        if (!face.Current().IsSame(top))
            builder.Add(shell, face.Current());
    shell.Closed(Standard_False);

    Document document;
    document.add_part(shell, "OpenBox");
    return write(document, "MM", SpaceCurves, dir, "open-shell.step");
}

// Writes a copy of `from` in which the one line `line` reads `replacement`.
bool damaged_copy(const std::string& from, const std::string& to, const std::string& line, const std::string& replacement)
{
    std::string  step = read_file(from);
    const size_t at   = step.find("\n" + line + "\n");
    if (at == std::string::npos || step.find("\n" + line + "\n", at + 1) != std::string::npos)
        return false;
    step.replace(at + 1, line.size(), replacement);
    std::ofstream out(to, std::ios::binary);
    out << step;
    return bool(out);
}

// bad/: files damaged in one place each, for tests of what the import does with them. OCCT 7.6
// crashes on both with a null pointer access (README.md).
bool damaged_files(const std::string& dir)
{
    std::filesystem::create_directories(dir + "/bad");
    // the origin of the part's coordinate system is a direction instead of a point;
    // OCCT's check of the file finds this
    const bool wrong_type = damaged_copy(dir + "/box.step", dir + "/bad/wrong-type.step", "#12 = CARTESIAN_POINT('',(0.,0.,0.));",
                                         "#12 = DIRECTION('',(0.,0.,0.));");
    // the curve of an edge on the cylinder's face is a direction instead of a line; OCCT's
    // check of the file finds nothing
    const bool wrong_curve = damaged_copy(dir + "/cylinder-hole.step", dir + "/bad/unchecked-reference.step",
                                          "#71 = DEFINITIONAL_REPRESENTATION('',(#72),#76);",
                                          "#71 = DEFINITIONAL_REPRESENTATION('',(#40),#76);");
    return wrong_type && wrong_curve;
}

} // namespace

int main(int argc, char** argv)
{
    if (argc != 2) {
        std::fprintf(stderr, "usage: make-samples <output directory>\n");
        return 2;
    }
    const std::string dir = argv[1];

    // The inch file is written in the middle on purpose: a unit left over from one file in
    // the next one would show in the expected numbers of README.md. The same holds for the
    // edge curves of cylinder-hole.step.
    bool ok = box(dir);
    ok      = cylinder_with_hole(dir) && ok;
    ok      = inch_box(dir) && ok;
    ok      = assembly(dir) && ok;
    ok      = names(dir) && escaped_names_copy(dir) && ok;
    ok      = open_shell(dir) && ok;
    ok      = damaged_files(dir) && ok;
    if (!ok)
        std::fprintf(stderr, "make-samples: writing failed\n");
    return ok ? 0 : 1;
}
