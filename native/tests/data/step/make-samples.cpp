// Makes the STEP files of this directory with OCCT itself (README.md says how to build it):
//
//   make-samples <output directory>
//
// The time stamp in the file header is set to a fixed value, so making the files again gives
// the same bytes. The exception is assembly-colors.step: OCCT writes its two colours in an
// order that depends on memory addresses (README.md).
#include <APIHeaderSection_MakeHeader.hxx>
#include <BRepAlgoAPI_Cut.hxx>
#include <BRepPrimAPI_MakeBox.hxx>
#include <BRepPrimAPI_MakeCylinder.hxx>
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
#include <TopoDS_Shape.hxx>
#include <XCAFApp_Application.hxx>
#include <XCAFDoc_ColorTool.hxx>
#include <XCAFDoc_DocumentTool.hxx>
#include <XCAFDoc_ShapeTool.hxx>
#include <gp_Ax2.hxx>
#include <gp_Trsf.hxx>

#include <cstdio>
#include <string>

namespace {

// What a CAD program keeps of a model: shapes with names, colours and their places in
// assemblies. Lengths are millimetres.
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
        TDataStd_Name::Set(part, TCollection_ExtendedString(name));
        return part;
    }

    TDF_Label add_part(const TopoDS_Shape& shape, const char* name, double red, double green, double blue)
    {
        const TDF_Label part = add_part(shape, name);
        colors->SetColor(part, Quantity_Color(red, green, blue, Quantity_TOC_RGB), XCAFDoc_ColorSurf);
        return part;
    }
};

// Writes the document with `unit` ("MM" or "INCH") as the length unit of the file.
bool write(const Document& document, const char* unit, const std::string& dir, const char* file)
{
    // OCCT's writer takes the unit for the numbers from the global parameter at the moment
    // it is created, and the unit the file declares when it transfers the shapes. So the
    // parameters are set first (Init() makes them known), then the writer is created.
    STEPControl_Controller::Init();
    if (!Interface_Static::SetCVal("write.step.schema", "AP214IS") || !Interface_Static::SetCVal("write.step.unit", unit))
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

// box.step: a 20 x 30 x 10 mm box
bool box(const std::string& dir)
{
    Document document;
    document.add_part(BRepPrimAPI_MakeBox(20.0, 30.0, 10.0).Shape(), "Box");
    return write(document, "MM", dir, "box.step");
}

// cylinder-hole.step: a cylinder (radius 10 mm, height 20 mm) with a hole of radius 4 mm
// along its axis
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
    return write(document, "MM", dir, "cylinder-hole.step");
}

// box-inch.step: a 1 x 2 x 0.5 inch box in a file whose length unit is the inch: the numbers
// in the file are 1, 2 and 0.5
bool inch_box(const std::string& dir)
{
    Document document;
    document.add_part(BRepPrimAPI_MakeBox(25.4, 50.8, 12.7).Shape(), "InchBox");
    return write(document, "INCH", dir, "box-inch.step");
}

// assembly-colors.step: the assembly "Bracket" of a red plate "Base" (40 x 30 x 5 mm) and a
// blue cylinder "Pin" (radius 4 mm, height 12 mm). The pin is modelled at the origin and put
// onto the middle of the plate by its placement in the assembly.
bool assembly(const std::string& dir)
{
    Document        document;
    const TDF_Label base = document.add_part(BRepPrimAPI_MakeBox(40.0, 30.0, 5.0).Shape(), "Base", 1.0, 0.0, 0.0);
    const TDF_Label pin  = document.add_part(BRepPrimAPI_MakeCylinder(4.0, 12.0).Shape(), "Pin", 0.0, 0.0, 1.0);

    const TDF_Label bracket = document.shapes->NewShape();
    TDataStd_Name::Set(bracket, TCollection_ExtendedString("Bracket"));
    document.shapes->AddComponent(bracket, base, TopLoc_Location());
    gp_Trsf on_the_plate;
    on_the_plate.SetTranslation(gp_Vec(20.0, 15.0, 5.0));
    document.shapes->AddComponent(bracket, pin, TopLoc_Location(on_the_plate));
    document.shapes->UpdateAssemblies();
    return write(document, "MM", dir, "assembly-colors.step");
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
    // the next one would show in the expected numbers of README.md.
    bool ok = box(dir);
    ok      = cylinder_with_hole(dir) && ok;
    ok      = inch_box(dir) && ok;
    ok      = assembly(dir) && ok;
    if (!ok)
        std::fprintf(stderr, "make-samples: writing failed\n");
    return ok ? 0 : 1;
}
