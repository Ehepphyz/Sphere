// sphere_view_api.hpp -- what a line may call of sphere_view.hpp and sphere_view3d.hpp, declared.
//
// Sphere makes a library of each of the two with the machine's own compiler (RootExporter), and a ROOT session that has
// loaded one is told of its functions here, at once, instead of compiling them. A function added there for a line to
// call is added here too. The headers themselves may still be included before or after this one.
#pragma once

#include <string>

class TCanvas;
class TFile;
class TObject;
class TVirtualPad;

namespace SphereView {

std::string Canvas(TCanvas *canvas);
std::string Single(TObject *object, const char *option);
std::string Inventory();
TFile *File(const char *path);
TObject *Find(const std::string &where, const std::string &path);
std::string Open(const char *path);
std::string Object(const char *where, const char *path, const char *option);
std::string Leaves(const char *where, const char *path);
std::string Draw(const char *where, const char *path, const char *expression, const char *cut, const char *option);

} // namespace SphereView

namespace SphereView3D {

std::string Canvas(TCanvas *canvas);
std::string GeometryScene();
bool Write(const std::string &json, const char *path);
bool Save(TCanvas *canvas, const char *path);
bool ShowsGeometry(TVirtualPad *pad);

} // namespace SphereView3D
