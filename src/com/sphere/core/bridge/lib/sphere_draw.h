// sphere_draw.h - independent loop indices i0$ ... i9$ in TTree::Draw and TTree::Scan, in every ROOT session of Sphere.
//
//    t->Draw("GAe[i0$]:GAe[i1$]", "(i0$ != i1$) && (fabs(GAt[i0$] - GAt[i1$]) < 10)");
//    t->Draw("GAe[i1$]:GAe[i2$]", "mycut && (i1$ != i2$) && (fabs(GAt[i1$] - CDt[i0$]) < 100)"
//                                 " && (fabs(GAt[i2$] - CDt[i0$]) < 100) && (fabs(GAt[i1$] - GAt[i2$]) < 10)");
//
// An index runs over the arrays it subscripts, exactly as far as the shortest of them. The indices are independent:
// the expressions are evaluated for every combination of them, the highest index varying fastest. An array written
// without any index, like CDe and CDt behind a TCutG on "CDe:CDt", runs on i0$, the way TTree::Draw already pairs the
// dimensions nobody names: so mycut above follows i0$, and a cut whose variables name an index ("CDe[i1$]") follows
// that one. Alt$(a[ik$], x) gives x past the end of a and never shortens the loop. Iteration$ is the number of the
// combination and Length$ their count. Sum$, Min$, Max$, MinIf$, MaxIf$ and Length$(...) reduce over the index
// written inside them.
//
// Two defects of ROOT's own pairing are repaired on the way, with or without indices: ROOT takes a running size of 1
// for "not set yet", so a one-element array paired with a longer one is read past its end (NaN rows: GAe:CDe when
// GAn == 1 and CDn == 3 makes three rows), and an Alt$ alone in its variable shortens the loop to its first array.
// A request without indices that cannot meet either defect stays ROOT's own, unchanged.
//
// How it works: TVirtualTreePlayer::SetPlayer gives every new TTree a SphereTreePlayer. Its selector lets ROOT's
// TSelectorDraw make the histogram, profile, graph or entry list from the very text given, so titles, binning and
// options stay ROOT's, then fills it itself:
//  - each operand is a TTreeFormula of its own, so arrays, objects, Alt$ and TCutG keep their ROOT meaning, and each
//    array is measured by a formula of its own, which gives every loop its exact length;
//  - a term that mixes several indices is a TTreeFormula over an in-memory tree whose leaves hold the operands'
//    values, so operators, functions and precedence are ROOT's own;
//  - every term of the selection is tested as soon as its last index is set: a cut on i0$ alone drops a particle
//    before the loops over the gamma pairs are entered, and a term on one index drops its instances beforehand.
//
// Sphere declares this header and calls sphere::draw::Enable() in every ROOT session it starts; elsewhere, include it
// and call Enable(). sphere::draw::Adopt(tree) hands a tree that had already drawn something to the new player.
#ifndef SPHERE_DRAW_H
#define SPHERE_DRAW_H

#include <TClass.h>
#include <TCut.h>
#include <TCutG.h>
#include <TEntryList.h>
#include <TEntryListArray.h>
#include <TError.h>
#include <TLeaf.h>
#include <TList.h>
#include <TROOT.h>
#include <TSelectorDraw.h>
#include <TString.h>
#include <TSystem.h>
#include <TTree.h>
#include <TTreeFormula.h>
#include <TTreeFormulaManager.h>
#include <TTreePlayer.h>
#include <TVirtualTreePlayer.h>

#include <cctype>
#include <cstdio>
#include <cstdlib>
#include <map>
#include <memory>
#include <set>
#include <stdexcept>
#include <string>
#include <vector>

namespace sphere {
namespace draw {

constexpr int kIndices = 10; ///< i0$ ... i9$

/// What cannot be drawn, in words for the user.
struct Problem : std::runtime_error {
   using std::runtime_error::runtime_error;
};

namespace detail {

// Protected members reached the standard way: a pointer to member formed inside a derived class.
struct CutAccess : TCutG {
   static TString TCutG::*VarX() { return &CutAccess::fVarX; }
   static TString TCutG::*VarY() { return &CutAccess::fVarY; }
};
struct TreeAccess : TTree {
   static TVirtualTreePlayer *TTree::*Player() { return &TreeAccess::fPlayer; }
};
struct FormulaAccess : TTreeFormula {
   static Int_t TTreeFormula::*Ncodes() { return &FormulaAccess::fNcodes; }
   static Int_t (TTreeFormula::*Codes())[kMAXCODES] { return &FormulaAccess::fCodes; }
   static Int_t (TTreeFormula::*Ndimensions())[kMAXCODES] { return &FormulaAccess::fNdimensions; }
   static Int_t (TTreeFormula::*Indexes())[kMAXCODES][kMAXFORMDIM] { return &FormulaAccess::fIndexes; }
   static UChar_t (TTreeFormula::*MultipleVarDim())[kMAXCODES] { return &FormulaAccess::fHasMultipleVarDim; }
};

/// The most dimensions a leaf of f leaves unnamed ([] or not written), an array of arrays counting two.
inline int OpenDimensions(TTreeFormula *f)
{
   int most = 0;
   const Int_t ncodes = f->*FormulaAccess::Ncodes();
   for (Int_t c = 0; c < ncodes && c < kMAXCODES; ++c) {
      if ((f->*FormulaAccess::Codes())[c] < 0) continue; // a TCutG: its variables are formulas of their own
      int open = 0;
      for (Int_t d = 0; d < (f->*FormulaAccess::Ndimensions())[c] && d < kMAXFORMDIM; ++d)
         open += (f->*FormulaAccess::Indexes())[c][d] == -1;
      if ((f->*FormulaAccess::MultipleVarDim())[c]) open = std::max(open, 2);
      most = std::max(most, open);
   }
   return most;
}

/// Arrays with the same key always have the same length: the same counter leaf, or the same fixed size.
inline std::string LengthKey(TTreeFormula *f)
{
   char key[64];
   TLeaf *leaf = f->GetNcodes() == 1 ? f->GetLeaf(0) : nullptr;
   if (!leaf) std::snprintf(key, sizeof key, "formula %p", static_cast<void *>(f));
   else if (TLeaf *count = leaf->GetLeafCount()) std::snprintf(key, sizeof key, "count %p", static_cast<void *>(count));
   else if (!leaf->InheritsFrom("TLeafElement")) std::snprintf(key, sizeof key, "fixed %d", leaf->GetLenStatic());
   else std::snprintf(key, sizeof key, "leaf %p", static_cast<void *>(leaf));
   return key;
}

} // namespace detail

namespace text {

inline bool IdentStart(char c) { return std::isalpha(static_cast<unsigned char>(c)) || c == '_'; }
inline bool IdentChar(char c) { return std::isalnum(static_cast<unsigned char>(c)) || c == '_' || c == '$'; }
inline bool Digit(char c) { return std::isdigit(static_cast<unsigned char>(c)) != 0; }

inline std::string Trim(const std::string &s)
{
   const size_t a = s.find_first_not_of(" \t\r\n");
   if (a == std::string::npos) return "";
   return s.substr(a, s.find_last_not_of(" \t\r\n") - a + 1);
}

/// The quote that closes the string opened at p.
inline size_t EndOfString(const std::string &s, size_t p)
{
   for (size_t i = p + 1; i < s.size(); ++i) {
      if (s[i] == '\\') ++i;
      else if (s[i] == s[p]) return i;
   }
   throw Problem("a string is not closed in \"" + s + "\"");
}

/// The bracket that closes the '(' or '[' at p.
inline size_t Closing(const std::string &s, size_t p)
{
   int depth = 0;
   for (size_t i = p; i < s.size(); ++i) {
      const char c = s[i];
      if (c == '"' || c == '\'') i = EndOfString(s, i);
      else if (c == '(' || c == '[') ++depth;
      else if ((c == ')' || c == ']') && --depth == 0) return i;
   }
   throw Problem("a bracket is not closed in \"" + s + "\"");
}

/// The loop index written at p, "i<k>$" standing alone (its end in *end), or -1.
inline int IndexAt(const std::string &s, size_t p, size_t *end = nullptr)
{
   if (s[p] != 'i' || p + 2 >= s.size()) return -1;
   if (p > 0) {
      const char b = s[p - 1];
      if (IdentChar(b) || b == '.' || b == '@') return -1;
      if (p > 1 && ((b == '>' && s[p - 2] == '-') || (b == ':' && s[p - 2] == ':'))) return -1;
   }
   size_t q = p + 1;
   if (!Digit(s[q])) return -1;
   int k = 0;
   while (q < s.size() && Digit(s[q]) && k < 1000) k = 10 * k + (s[q++] - '0');
   if (q >= s.size() || s[q] != '$') return -1;
   if (++q < s.size() && IdentChar(s[q])) return -1;
   if (k >= kIndices) throw Problem("i" + std::to_string(k) + "$: the loop indices go from i0$ to i9$");
   if (end) *end = q;
   return k;
}

inline const std::set<std::string> &Reductions()
{
   static const std::set<std::string> names{"Sum$", "Min$", "Max$", "MinIf$", "MaxIf$", "Length$"};
   return names;
}

/// The TCutG of that name, as TTree::Draw finds one.
inline TCutG *Cut(const std::string &name)
{
   return dynamic_cast<TCutG *>(gROOT->GetListOfSpecials()->FindObject(name.c_str()));
}

/// Calls f(name, where it starts, where it ends) for each name at a word boundary in s, outside strings; f returns
/// where to go on.
template <typename F>
void Names(const std::string &s, F &&f)
{
   for (size_t i = 0; i < s.size(); ++i) {
      const char c = s[i];
      if (c == '"' || c == '\'') {
         i = EndOfString(s, i);
         continue;
      }
      if (!IdentStart(c) || (i > 0 && (IdentChar(s[i - 1]) || s[i - 1] == '.'))) continue;
      size_t j = i;
      while (j < s.size() && IdentChar(s[j])) ++j;
      i = f(s.substr(i, j - i), i, j) - 1;
   }
}

/// The indices written in s: the free ones, and the ones a reduction (Sum$ ...) runs over. A TCutG named in s counts
/// with the indices its variables name.
inline void Indices(const std::string &s, std::set<int> &free, std::set<int> &summed, bool inside = false, int depth = 0)
{
   if (depth > 8) throw Problem("a TCutG names itself through its variables in \"" + s + "\"");
   Names(s, [&](const std::string &name, size_t at, size_t after) -> size_t {
      size_t end;
      const int k = IndexAt(s, at, &end);
      if (k >= 0) {
         (inside ? summed : free).insert(k);
         return end;
      }
      if (after < s.size() && s[after] == '(' && Reductions().count(name)) {
         const size_t close = Closing(s, after);
         std::set<int> in;
         Indices(s.substr(after + 1, close - after - 1), in, in, true, depth);
         if (in.size() > 1)
            throw Problem(name + "(...) runs over one loop index at most: \"" + s.substr(at, close + 1 - at) + "\"");
         summed.insert(in.begin(), in.end());
         return close + 1;
      }
      if (TCutG *cut = Cut(name)) Indices(std::string(cut->GetVarX()) + " " + cut->GetVarY(), free, summed, inside, depth + 1);
      return after;
   });
}

/// The TCutG named in s.
inline void Cuts(const std::string &s, std::vector<TCutG *> &found, int depth = 0)
{
   if (depth > 8) return;
   Names(s, [&](const std::string &name, size_t, size_t after) -> size_t {
      if (TCutG *cut = Cut(name)) {
         bool known = false;
         for (TCutG *c : found) known |= c == cut;
         if (!known) {
            found.push_back(cut);
            Cuts(std::string(cut->GetVarX()) + " " + cut->GetVarY(), found, depth + 1);
         }
      }
      return after;
   });
}

/// s as TTreeFormula reads it inside the loop of its index: a[ik$] is a[], and ik$ standing alone is Iteration$.
/// *standalone, if given, tells whether an index stands alone somewhere.
inline std::string ForFormula(const std::string &s, bool *standalone = nullptr)
{
   std::string out;
   if (standalone) *standalone = false;
   for (size_t i = 0; i < s.size(); ++i) {
      const char c = s[i];
      if (c == '"' || c == '\'') {
         const size_t e = EndOfString(s, i);
         out.append(s, i, e - i + 1);
         i = e;
         continue;
      }
      size_t end;
      if (IndexAt(s, i, &end) < 0) {
         out += c;
         continue;
      }
      const size_t l = out.find_last_not_of(" \t");
      const size_t r = s.find_first_not_of(" \t", end);
      if (l != std::string::npos && out[l] == '[' && r != std::string::npos && s[r] == ']') {
         out.erase(l + 1);
         out += ']';
         i = r;
      } else {
         out += "Iteration$";
         if (standalone) *standalone = true;
         i = end - 1;
      }
   }
   return out;
}

/// The part of the expressions TSelectorDraw compiles: what comes before the last ">>".
inline std::string Expressions(const std::string &varexp)
{
   for (size_t k = varexp.size(); k-- > 1;)
      if (varexp[k] == '>' && varexp[k - 1] == '>') return varexp.substr(0, k - 1);
   return varexp;
}

/// The variables of "e1:e2:e3", split as TSelectorDraw::SplitNames does (not at "::", nor at a ternary's ':').
inline std::vector<std::string> Variables(const std::string &varexp)
{
   std::vector<std::string> names;
   if (Trim(varexp).empty()) return names;
   bool ternary = false;
   size_t prev = 0;
   for (size_t i = 0; i < varexp.size(); ++i) {
      if (varexp[i] == ':' && !((i > 0 && varexp[i - 1] == ':') || (i + 1 < varexp.size() && varexp[i + 1] == ':'))) {
         if (ternary) {
            ternary = false;
         } else {
            names.push_back(varexp.substr(prev, i - prev));
            prev = i + 1;
         }
      }
      if (varexp[i] == '?') ternary = true;
   }
   names.push_back(varexp.substr(prev));
   return names;
}

/// The terms of a selection joined by && at its top level; the selection whole when something looser binds there.
inline std::vector<std::string> Terms(const std::string &s)
{
   if (Trim(s).empty()) return {};
   std::vector<size_t> at;
   int depth = 0;
   for (size_t i = 0; i < s.size(); ++i) {
      const char c = s[i];
      if (c == '"' || c == '\'') {
         i = EndOfString(s, i);
      } else if (c == '(' || c == '[') {
         ++depth;
      } else if (c == ')' || c == ']') {
         --depth;
      } else if (depth == 0) {
         if (c == '?' || (c == '|' && i + 1 < s.size() && s[i + 1] == '|')) return {Trim(s)};
         if (c == '&' && i + 1 < s.size() && s[i + 1] == '&') at.push_back(i++);
      }
   }
   std::vector<std::string> terms;
   size_t from = 0;
   for (size_t a : at) {
      terms.push_back(Trim(s.substr(from, a - from)));
      from = a + 2;
   }
   terms.push_back(Trim(s.substr(from)));
   for (const std::string &t : terms)
      if (t.empty()) throw Problem("an && has nothing on one side in \"" + s + "\"");
   return terms;
}

/// A piece of an expression: text kept as written, an operand TTreeFormula reads, an index, Iteration$ or Length$.
struct Piece {
   enum Kind { kText, kOperand, kIndex, kIteration, kLength };
   Kind kind;
   std::string text;
   int index = -1;
};

/// The expression cut into pieces. An operand is a name with its subscripts, members and method calls
/// (fTracks[i0$].GetPx()), or a whole Alt$(...), Sum$(...) ...; the arguments of a function are read as pieces.
inline std::vector<Piece> Pieces(const std::string &s)
{
   std::vector<Piece> out;
   auto keep = [&](const std::string &t) {
      if (!out.empty() && out.back().kind == Piece::kText) out.back().text += t;
      else out.push_back({Piece::kText, t});
   };
   const size_t n = s.size();
   size_t i = 0;
   while (i < n) {
      const char c = s[i];
      if (c == '"' || c == '\'') {
         const size_t e = EndOfString(s, i);
         keep(s.substr(i, e - i + 1));
         i = e + 1;
         continue;
      }
      if (Digit(c) || (c == '.' && i + 1 < n && Digit(s[i + 1]))) {
         const bool hex = c == '0' && i + 1 < n && (s[i + 1] == 'x' || s[i + 1] == 'X');
         size_t j = i + 1;
         while (j < n && (std::isalnum(static_cast<unsigned char>(s[j])) || s[j] == '.' ||
                          ((s[j] == '+' || s[j] == '-') && !hex && (s[j - 1] == 'e' || s[j - 1] == 'E'))))
            ++j;
         keep(s.substr(i, j - i));
         i = j;
         continue;
      }
      size_t end;
      const int k = IdentStart(c) ? IndexAt(s, i, &end) : -1;
      if (k >= 0) {
         out.push_back({Piece::kIndex, s.substr(i, end - i), k});
         i = end;
         continue;
      }
      if (!IdentStart(c) && !(c == '@' && i + 1 < n && IdentStart(s[i + 1]))) {
         keep(std::string(1, c));
         ++i;
         continue;
      }
      size_t j = c == '@' ? i + 1 : i;
      auto name = [&] {
         while (j < n && IdentChar(s[j])) ++j;
      };
      name();
      while (j + 2 < n && s[j] == ':' && s[j + 1] == ':' && IdentStart(s[j + 2])) {
         j += 2;
         name();
      }
      const std::string head = s.substr(i, j - i);
      if (j < n && s[j] == '(') {
         if (Reductions().count(head) || head == "Alt$") {
            const size_t e = Closing(s, j);
            out.push_back({Piece::kOperand, s.substr(i, e + 1 - i)});
            i = e + 1;
         } else {
            keep(head); // a function: its arguments are pieces of their own
            i = j;
         }
         continue;
      }
      if (head == "Iteration$") {
         out.push_back({Piece::kIteration, head});
         i = j;
         continue;
      }
      if (head == "Length$") {
         out.push_back({Piece::kLength, head});
         i = j;
         continue;
      }
      while (j < n) {
         if (s[j] == '[') {
            j = Closing(s, j) + 1;
            continue;
         }
         size_t m = j;
         if (s[m] == '.') m += 1;
         else if (s.compare(m, 2, "->") == 0) m += 2;
         else break;
         if (m >= n || !IdentStart(s[m])) break;
         j = m;
         name();
         if (j < n && s[j] == '(') j = Closing(s, j) + 1;
      }
      out.push_back({Piece::kOperand, s.substr(i, j - i)});
      i = j;
   }
   return out;
}

/// True when a Draw or Scan request uses loop indices, in its expressions or in the TCutG they name.
inline bool UsesIndices(const std::string &varexp, const std::string &selection, std::set<int> *all = nullptr)
{
   std::set<int> free, summed;
   Indices(Expressions(varexp), free, summed);
   Indices(selection, free, summed);
   if (all) {
      *all = free;
      all->insert(summed.begin(), summed.end());
   }
   return !free.empty() || !summed.empty();
}

} // namespace text

/// The TCutG named by a request, read with their indices written for TTreeFormula while it compiles ("CDe[i0$]" as
/// "CDe[]"). The texts come back afterward without TCutG::SetVarX, which would delete the formulas just made.
class CutTexts {
   struct Saved {
      TCutG *cut;
      TString x, y;
   };
   std::vector<Saved> fSaved;

public:
   explicit CutTexts(const std::vector<TCutG *> &cuts)
   {
      std::vector<Saved> written; // all read first: a text that cannot be read leaves every cut as it was
      for (TCutG *cut : cuts)
         written.push_back({cut, text::ForFormula(cut->GetVarX()).c_str(), text::ForFormula(cut->GetVarY()).c_str()});
      for (const Saved &w : written) {
         fSaved.push_back({w.cut, w.cut->GetVarX(), w.cut->GetVarY()});
         w.cut->*detail::CutAccess::VarX() = w.x;
         w.cut->*detail::CutAccess::VarY() = w.y;
      }
   }
   ~CutTexts()
   {
      for (const Saved &s : fSaved) {
         s.cut->*detail::CutAccess::VarX() = s.x;
         s.cut->*detail::CutAccess::VarY() = s.y;
      }
   }
   CutTexts(const CutTexts &) = delete;
   CutTexts &operator=(const CutTexts &) = delete;
};

/// While alive, each loop index used is an alias of 0 on the tree: TSelectorDraw can then compile the request as
/// written, for the titles, the binning and the kind of object to fill. Earlier aliases of these names come back.
class IndexAliases {
   TTree *fTree;
   std::vector<std::pair<std::string, std::string>> fBefore; // name, previous value ("" when there was none)

public:
   IndexAliases(TTree *tree, const std::set<int> &indices) : fTree(tree)
   {
      for (int k : indices) {
         const std::string name = "i" + std::to_string(k) + "$";
         TList *aliases = tree->GetListOfAliases();
         TObject *before = aliases ? aliases->FindObject(name.c_str()) : nullptr;
         fBefore.emplace_back(name, before ? before->GetTitle() : "");
         tree->SetAlias(name.c_str(), "0");
      }
   }
   ~IndexAliases()
   {
      TList *aliases = fTree->GetListOfAliases();
      for (const auto &b : fBefore) {
         if (!b.second.empty()) {
            fTree->SetAlias(b.first.c_str(), b.second.c_str());
         } else if (aliases) {
            if (TObject *a = aliases->FindObject(b.first.c_str())) {
               aliases->Remove(a);
               delete a;
            }
         }
      }
   }
   IndexAliases(const IndexAliases &) = delete;
   IndexAliases &operator=(const IndexAliases &) = delete;
};

/// The evaluation of a request, entry by entry: its loops, their exact lengths, the selection term by term.
class Engine {
public:
   /// variables: the expressions of varexp, split; selection: the selection whole. Throws Problem.
   Engine(TTree *tree, const std::vector<std::string> &variables, const std::string &selection) : fTree(tree)
   {
      using namespace text;
      std::vector<std::string> all(variables);
      const std::vector<std::string> terms = Terms(selection);
      all.insert(all.end(), terms.begin(), terms.end());
      std::set<int> free, summed;
      for (const std::string &e : all) Indices(e, free, summed);
      for (int k : summed)
         if (free.count(k))
            throw Problem("i" + std::to_string(k) + "$ is reduced by Sum$, Min$, Max$ or Length$ and used outside it too:"
                          " give the reduction an index of its own");
      std::vector<TCutG *> cuts;
      for (const std::string &e : all) Cuts(e, cuts);
      CutTexts texts(cuts);
      for (const std::string &v : variables) fVariables.push_back(Analyze(v));
      for (const std::string &t : terms) fTerms.push_back(Analyze(t));
      if (fTerms.size() == 1) fWeight = fTerms[0].get();
      Build();
   }
   Engine(const Engine &) = delete;
   Engine &operator=(const Engine &) = delete;

   /// A new tree of a chain: the formulas find their leaves again.
   void Notify()
   {
      for (TTreeFormula *f : fOnTree) f->UpdateFormulaLeaves();
   }

   /// For a request without indices: whether ROOT's own pairing can go wrong on it, because arrays of different
   /// lengths share its loop or because of an Alt$.
   bool Repairs() const
   {
      for (const Loop &L : fLoops) {
         if (!L.alternates.empty()) return true;
         std::set<std::string> lengths;
         for (TTreeFormula *p : L.probes) lengths.insert(detail::LengthKey(p));
         if (lengths.size() > 1) return true;
      }
      return false;
   }

   /// True when a variable gives text, which only ROOT's own path draws (as labels).
   bool HasStrings() const
   {
      for (const auto &t : fVariables)
         if (t->formula && t->kind != Term::kMixed && t->formula->IsString()) return true;
      return false;
   }

   /// The entry the tree has loaded: accept(weight) for every combination of the indices the selection keeps, with
   /// Value(i), Index(k) and Combination() set for it.
   template <typename Accept>
   void Run(Accept &&accept)
   {
      for (Operand *o : fEntryOperands) {
         if (o->formula->GetNdata() <= 0) return;
         fSlots[o->slot] = o->formula->EvalInstance(0);
      }
      for (Term *t : fEntryTerms) {
         if (t->formula->GetNdata() <= 0) return;
         if ((t->value = t->formula->EvalInstance(0)) == 0) return;
      }
      for (Term *t : fEntryVariables) {
         if (t->formula->GetNdata() <= 0) return;
         t->value = t->formula->EvalInstance(0);
      }
      // Every size first: a TCutG's formulas are shared by whatever names the cut.
      for (Loop &L : fLoops)
         for (TTreeFormula *f : L.read) f->GetNdata();
      Long64_t total = 1;
      for (Loop &L : fLoops) {
         int n = -1;
         for (TTreeFormula *p : L.probes) {
            const int m = p->GetNdata();
            if (n < 0 || m < n) n = m;
         }
         if (n < 0) // only Alt$: the array inside it gives the length, as ROOT means it
            for (TTreeFormula *a : L.alternates) {
               const int m = a->GetNdata();
               if (n < 0 || m < n) n = m;
            }
         L.n = n;
         if (L.n <= 0) return;
         total *= L.n;
         L.kept.clear();
         for (Term *t : L.filters) {
            t->formula->ResetLoading();
            if (static_cast<int>(t->cache.size()) < L.n) t->cache.resize(L.n);
         }
         for (int j = 0; j < L.n; ++j) {
            bool keep = true;
            for (Term *t : L.filters)
               if ((t->cache[j] = t->formula->EvalInstance(j)) == 0) {
                  keep = false;
                  break;
               }
            if (keep) L.kept.push_back(j);
         }
         if (L.kept.empty()) return;
         for (Term *t : L.values) Cache(t->formula.get(), t->cache, L);
         for (Operand *o : L.operands) Cache(o->formula.get(), o->cache, L);
      }
      Long64_t stride = 1;
      for (size_t l = fLoops.size(); l-- > 0;) {
         fLoops[l].stride = stride;
         stride *= fLoops[l].n;
      }
      if (fLengthSlot >= 0) fSlots[fLengthSlot] = static_cast<double>(total);
      Nest(0, accept);
   }

   double Value(size_t i) const { return fVariables[i]->value; }
   int Index(int k) const { return fIndex[k]; }
   /// The number of the combination, the highest index varying fastest: what Iteration$ reads.
   Long64_t Combination() const
   {
      Long64_t c = 0;
      for (const Loop &L : fLoops) c += fIndex[L.index] * L.stride;
      return c;
   }
   /// The indices that run, in order.
   std::vector<int> Loops() const
   {
      std::vector<int> k;
      for (const Loop &L : fLoops) k.push_back(L.index);
      return k;
   }
   size_t Dimension() const { return fVariables.size(); }

private:
   struct Operand {
      enum Kind { kValue, kArray, kAlternate, kCut };
      std::string text;  ///< as TTreeFormula reads it
      Kind kind = kValue;
      int loop = -1;     ///< the index it follows, -1 when it has one value per entry
      std::unique_ptr<TTreeFormula> formula;
      std::vector<std::unique_ptr<TTreeFormula>> probes; ///< kCut: its variables, each measured alone
      std::vector<double> cache; ///< per instance of its loop
      int slot = -1;     ///< its leaf in the values tree, -1 when no mixed term reads it
   };
   struct Term {
      enum Kind { kEntry, kLoop, kMixed };
      std::string written;
      Kind kind = kEntry;
      int loop = -1;     ///< kLoop: its index; kMixed: the last index it needs (-1: none)
      bool last = false; ///< kMixed reading Iteration$ or Length$: evaluated once every index is set
      std::string over;  ///< kMixed: the text over the values tree
      std::unique_ptr<TTreeFormula> formula;
      std::vector<double> cache; ///< kLoop: per instance
      double value = 0;
   };
   struct Loop {
      int index = 0;
      std::vector<TTreeFormula *> probes;     ///< the arrays it runs over, each measured alone
      std::vector<TTreeFormula *> alternates; ///< its Alt$, which never shorten it
      std::vector<TTreeFormula *> read;       ///< every formula read in it
      std::vector<Term *> filters, values, mixed;
      std::vector<Operand *> operands;
      int slot = -1; ///< the index itself, as mixed terms read it
      std::vector<int> kept;
      int n = 0;
      Long64_t stride = 1;
   };

   /// A TTreeFormula alone under its own manager, synchronized so that its TCutG and Alt$ formulas belong to it.
   std::unique_ptr<TTreeFormula> Compile(const std::string &formula, const std::string &written, TTree *on)
   {
      auto f = std::make_unique<TTreeFormula>("sphere_draw", formula.c_str(), on);
      if (f->GetNdim() == 0) throw Problem("TTree::Draw cannot read \"" + written + "\"");
      f->SetQuickLoad(true);
      if (f->GetManager()) f->GetManager()->Sync();
      if (on == fTree) fOnTree.push_back(f.get());
      return f;
   }

   int Slot(const std::string &name)
   {
      fSlotNames.push_back(name);
      return static_cast<int>(fSlotNames.size()) - 1;
   }

   void OneDimension(TTreeFormula *f, const std::string &written)
   {
      if (detail::OpenDimensions(f) > 1)
         throw Problem("\"" + written + "\" leaves more than one dimension unnamed: name the others with a number, as in "
                       "M[i0$][2]");
   }

   Operand *OperandFor(const std::string &written)
   {
      std::set<int> free, summed;
      text::Indices(written, free, summed);
      if (free.size() > 1)
         throw Problem("\"" + written + "\" follows several loop indices; an operand can follow one only");
      bool standalone = false;
      const std::string formula = text::ForFormula(written, &standalone);
      const bool alternate = written.rfind("Alt$(", 0) == 0;
      bool reduction = false;
      for (const std::string &r : text::Reductions()) reduction |= written.rfind(r + "(", 0) == 0;
      if (standalone && !alternate && !reduction && !free.empty())
         throw Problem("write a loop index as a whole subscript, as in GAe[i0$]: \"" + written + "\" computes with it");
      for (auto &o : fOperands)
         if (o->text == formula && (free.empty() || o->loop == *free.begin())) return o.get();
      auto o = std::make_unique<Operand>();
      o->text = formula;
      o->formula = Compile(formula, written, fTree);
      o->loop = !free.empty() ? *free.begin() : (!reduction && o->formula->GetMultiplicity() != 0 ? 0 : -1);
      if (o->loop >= 0) {
         TCutG *cut = text::Cut(text::Trim(written));
         if (alternate) {
            o->kind = Operand::kAlternate;
         } else if (cut) {
            o->kind = Operand::kCut;
            for (const char *v : {cut->GetVarX(), cut->GetVarY()}) {
               if (!v || !*v) continue;
               auto probe = Compile(v, std::string(cut->GetName()) + " (" + v + ")", fTree);
               if (probe->GetMultiplicity() == 0) continue;
               OneDimension(probe.get(), v);
               o->probes.push_back(std::move(probe));
            }
         } else {
            o->kind = Operand::kArray;
            OneDimension(o->formula.get(), written);
         }
      }
      fOperands.push_back(std::move(o));
      return fOperands.back().get();
   }

   std::unique_ptr<Term> Analyze(const std::string &written)
   {
      using text::Piece;
      auto term = std::make_unique<Term>();
      term->written = written;
      const std::vector<Piece> pieces = text::Pieces(written);
      std::vector<Operand *> operands(pieces.size(), nullptr);
      std::set<int> loops;
      bool flat = false;
      for (size_t p = 0; p < pieces.size(); ++p) {
         const Piece &piece = pieces[p];
         if (piece.kind == Piece::kOperand) {
            operands[p] = OperandFor(piece.text);
            if (operands[p]->loop >= 0) loops.insert(operands[p]->loop);
         } else if (piece.kind == Piece::kIndex) {
            loops.insert(piece.index);
         } else if (piece.kind == Piece::kIteration || piece.kind == Piece::kLength) {
            flat = true;
         }
      }
      if (!flat && loops.size() <= 1) {
         // One TTreeFormula for the whole term: it follows its one index, or has one value per entry.
         term->formula = Compile(text::ForFormula(written), written, fTree);
         if (loops.empty() && term->formula->GetMultiplicity() == 0) {
            term->kind = Term::kEntry;
         } else {
            term->kind = Term::kLoop;
            term->loop = loops.empty() ? 0 : *loops.begin();
         }
         return term;
      }
      // Several indices: the operands are read in their loops, the term over their values.
      term->kind = Term::kMixed;
      term->loop = loops.empty() ? -1 : *loops.rbegin();
      term->last = flat;
      for (size_t p = 0; p < pieces.size(); ++p) {
         const Piece &piece = pieces[p];
         switch (piece.kind) {
         case Piece::kText: term->over += piece.text; break;
         case Piece::kOperand: {
            Operand *o = operands[p];
            if (o->formula->IsString())
               throw Problem("\"" + piece.text + "\" is a string: a term that mixes loop indices reads numbers only");
            if (o->slot < 0) o->slot = Slot("sphere_p" + std::to_string(fSlotNames.size()));
            term->over += fSlotNames[o->slot];
            break;
         }
         case Piece::kIndex:
            if (fIndexSlot[piece.index] < 0) fIndexSlot[piece.index] = Slot("sphere_i" + std::to_string(piece.index));
            term->over += fSlotNames[fIndexSlot[piece.index]];
            break;
         case Piece::kIteration:
            if (fIterationSlot < 0) fIterationSlot = Slot("sphere_iteration");
            term->over += fSlotNames[fIterationSlot];
            break;
         case Piece::kLength:
            if (fLengthSlot < 0) fLengthSlot = Slot("sphere_length");
            term->over += fSlotNames[fLengthSlot];
            break;
         }
      }
      return term;
   }

   void Build()
   {
      std::map<int, Loop> loops;
      auto loop = [&](int k) -> Loop & {
         Loop &L = loops[k];
         L.index = k;
         return L;
      };
      for (auto &t : fVariables) {
         if (t->kind == Term::kLoop) {
            loop(t->loop).values.push_back(t.get());
            loop(t->loop).read.push_back(t->formula.get());
         } else if (t->kind == Term::kEntry) {
            fEntryVariables.push_back(t.get());
         } else {
            fMixedVariables.push_back(t.get());
         }
      }
      for (auto &t : fTerms) {
         if (t->kind == Term::kLoop) {
            loop(t->loop).filters.push_back(t.get());
            loop(t->loop).read.push_back(t->formula.get());
         } else if (t->kind == Term::kEntry) {
            fEntryTerms.push_back(t.get());
         }
      }
      // An operand measures its loop, is read in it by mixed terms, or both; one with a value per entry that no mixed
      // term reads was compiled to find out what it was, and goes.
      std::vector<std::unique_ptr<Operand>> kept;
      for (auto &o : fOperands) {
         if (o->loop >= 0) {
            Loop &L = loop(o->loop);
            if (o->kind == Operand::kArray) L.probes.push_back(o->formula.get());
            if (o->kind == Operand::kAlternate) L.alternates.push_back(o->formula.get());
            for (auto &p : o->probes) L.probes.push_back(p.get());
            if (o->slot >= 0) {
               L.operands.push_back(o.get());
               L.read.push_back(o->formula.get());
            }
         } else if (o->slot >= 0) {
            fEntryOperands.push_back(o.get());
         } else {
            for (size_t i = 0; i < fOnTree.size(); ++i)
               if (fOnTree[i] == o->formula.get()) fOnTree.erase(fOnTree.begin() + i--);
            continue;
         }
         kept.push_back(std::move(o));
      }
      fOperands = std::move(kept);
      for (int k = 0; k < kIndices; ++k)
         if (fIndexSlot[k] >= 0) loop(k).slot = fIndexSlot[k];
      for (auto &t : fTerms)
         if (t->kind == Term::kMixed) {
            if (t->last || t->loop < 0) fLastTerms.push_back(t.get());
            else loop(t->loop).mixed.push_back(t.get());
         }
      for (auto &entry : loops) {
         Loop &L = entry.second;
         if (L.probes.empty() && L.alternates.empty())
            throw Problem("i" + std::to_string(L.index) + "$ subscripts no array, so nothing gives it a range");
         fLoops.push_back(std::move(L));
      }
      if (!fSlotNames.empty()) {
         fSlots.reset(new double[fSlotNames.size()]());
         fValues.reset(new TTree("sphere_values", "values of a combination of loop indices", 99));
         fValues->SetDirectory(nullptr);
         for (size_t s = 0; s < fSlotNames.size(); ++s)
            fValues->Branch(fSlotNames[s].c_str(), &fSlots[s], (fSlotNames[s] + "/D").c_str());
         for (auto &t : fVariables)
            if (t->kind == Term::kMixed) t->formula = Compile(t->over, t->written, fValues.get());
         for (auto &t : fTerms)
            if (t->kind == Term::kMixed) t->formula = Compile(t->over, t->written, fValues.get());
      }
   }

   static void Cache(TTreeFormula *f, std::vector<double> &cache, const Loop &L)
   {
      f->ResetLoading();
      if (static_cast<int>(cache.size()) < L.n) cache.resize(L.n);
      for (int j : L.kept) cache[j] = f->EvalInstance(j);
   }

   template <typename Accept>
   void Nest(size_t level, Accept &accept)
   {
      if (level == fLoops.size()) {
         if (fIterationSlot >= 0) fSlots[fIterationSlot] = static_cast<double>(Combination());
         for (Term *t : fLastTerms)
            if ((t->value = t->formula->EvalInstance(0)) == 0) return;
         for (Term *t : fMixedVariables) t->value = t->formula->EvalInstance(0);
         accept(fWeight ? fWeight->value : 1.0);
         return;
      }
      Loop &L = fLoops[level];
      for (int j : L.kept) {
         fIndex[L.index] = j;
         if (L.slot >= 0) fSlots[L.slot] = j;
         for (Operand *o : L.operands) fSlots[o->slot] = o->cache[j];
         for (Term *t : L.filters) t->value = t->cache[j];
         bool keep = true;
         for (Term *t : L.mixed)
            if ((t->value = t->formula->EvalInstance(0)) == 0) {
               keep = false;
               break;
            }
         if (!keep) continue;
         for (Term *t : L.values) t->value = t->cache[j];
         Nest(level + 1, accept);
      }
   }

   TTree *fTree;
   // The values tree and its leaves' buffers outlive the formulas over them: members go in reverse order.
   std::unique_ptr<double[]> fSlots;
   std::unique_ptr<TTree> fValues;
   std::vector<std::string> fSlotNames;
   std::vector<TTreeFormula *> fOnTree; ///< every formula on the request's tree, for a chain's next file
   std::vector<std::unique_ptr<Operand>> fOperands;
   std::vector<std::unique_ptr<Term>> fVariables, fTerms;
   std::vector<Loop> fLoops;
   std::vector<Operand *> fEntryOperands;
   std::vector<Term *> fEntryTerms, fEntryVariables, fMixedVariables, fLastTerms;
   Term *fWeight = nullptr;
   int fIndexSlot[kIndices] = {-1, -1, -1, -1, -1, -1, -1, -1, -1, -1};
   int fIterationSlot = -1, fLengthSlot = -1;
   int fIndex[kIndices] = {};
};

} // namespace draw
} // namespace sphere

/// TSelectorDraw that fills with the loop indices of the request, and with exact loop lengths where ROOT's own
/// pairing would go wrong; ROOT's own otherwise.
class SphereSelectorDraw : public TSelectorDraw {
   std::unique_ptr<sphere::draw::Engine> fEngine;

   std::unique_ptr<sphere::draw::Engine> Make(TTree *tree, const std::string &varexp, const std::string &selection)
   {
      // The expressions as TSelectorDraw read them: the entry list's cut joins the selection when it is reapplied.
      TCut real(selection.c_str());
      TEntryList *list = tree->GetEntryList();
      if (list && list->GetReapplyCut()) real *= list->GetTitle();
      auto engine = std::make_unique<sphere::draw::Engine>(
         tree, sphere::draw::text::Variables(sphere::draw::text::Expressions(varexp)), real.GetTitle());
      if (static_cast<Int_t>(engine->Dimension()) != fDimension)
         throw sphere::draw::Problem("the request has " + std::to_string(engine->Dimension()) +
                                     " variables but TTree::Draw counted " + std::to_string(fDimension));
      return engine;
   }

public:
   void Begin(TTree *tree) override
   {
      fEngine.reset();
      TObject *v = fInput ? fInput->FindObject("varexp") : nullptr;
      TObject *s = fInput ? fInput->FindObject("selection") : nullptr;
      const std::string varexp = v ? v->GetTitle() : "";
      const std::string selection = s ? s->GetTitle() : "";
      std::set<int> indices;
      bool uses = false;
      try {
         uses = sphere::draw::text::UsesIndices(varexp, selection, &indices);
      } catch (const sphere::draw::Problem &p) {
         Error("TTree::Draw", "%s", p.what());
      }
      if (!uses) {
         TSelectorDraw::Begin(tree);
         // ROOT's pairing, repaired only where it can go wrong: arrays of different lengths, or an Alt$.
         if (GetAbort() != kContinue || !fMultiplicity || fObjEval || fTreeElistArray) return;
         try {
            auto engine = Make(tree, varexp, selection);
            if (engine->Repairs() && !engine->HasStrings()) fEngine = std::move(engine);
         } catch (const sphere::draw::Problem &) {
            // what the engine does not read, ROOT draws as before
         }
         return;
      }
      {
         sphere::draw::IndexAliases aliases(tree, indices);
         TSelectorDraw::Begin(tree);
      }
      if (GetAbort() != kContinue) return;
      try {
         if (fObjEval) throw sphere::draw::Problem("an object cannot be drawn with loop indices");
         if (fTreeElistArray)
            throw sphere::draw::Problem("the tree's TEntryListArray selects instances, which loop indices do not follow");
         fEngine = Make(tree, varexp, selection);
         if (fEngine->HasStrings()) throw sphere::draw::Problem("a string cannot be drawn with loop indices");
      } catch (const sphere::draw::Problem &p) {
         fEngine.reset();
         Error("TTree::Draw", "%s", p.what());
         Abort(p.what());
      }
   }

   bool Notify() override
   {
      const bool ok = TSelectorDraw::Notify();
      if (fEngine) fEngine->Notify();
      return ok;
   }

   void ProcessFill(Long64_t entry) override
   {
      if (!fEngine) {
         TSelectorDraw::ProcessFill(entry);
         return;
      }
      const Long64_t estimate = fTree->GetEstimate();
      fEngine->Run([&](double weight) {
         if (fNfill >= estimate) fNfill = 0;
         fW[fNfill] = fWeight * weight;
         for (Int_t d = 0; d < fDimension; ++d) fVal[d][fNfill] = fEngine->Value(d);
         if (fDimension == 0) fCurrentSubEntry = fEngine->Combination();
         ++fNfill;
         if (fNfill >= estimate) TakeAction();
      });
   }
};

/// The TTree player of Sphere's sessions: TTree::Draw and TTree::Scan with loop indices and exact loop lengths.
class SphereTreePlayer : public TTreePlayer {
public:
   SphereTreePlayer()
   {
      delete fSelector;
      fSelector = new SphereSelectorDraw();
      fSelector->SetInputList(fInput);
   }

   Long64_t Scan(const char *varexp, const char *selection, Option_t *option, Long64_t nentries,
                 Long64_t firstentry) override
   {
      const std::string vars = varexp ? varexp : "", cut = selection ? selection : "";
      bool uses = false;
      try {
         uses = sphere::draw::text::UsesIndices(vars, cut);
      } catch (const sphere::draw::Problem &p) {
         Error("TTree::Scan", "%s", p.what());
         return -1;
      }
      std::unique_ptr<sphere::draw::Engine> engine;
      const std::vector<std::string> names = sphere::draw::text::Variables(vars);
      if (!uses) {
         // ROOT's own Scan, unless its pairing can go wrong on this request
         if (!dynamic_cast<TEntryListArray *>(fTree->GetEntryList())) {
            try {
               engine = std::make_unique<sphere::draw::Engine>(fTree, names, cut);
               if (!engine->Repairs() || engine->HasStrings()) engine.reset();
            } catch (const sphere::draw::Problem &) {
               engine.reset();
            }
         }
         if (!engine) return TTreePlayer::Scan(varexp, selection, option, nentries, firstentry);
      } else {
         try {
            engine = std::make_unique<sphere::draw::Engine>(fTree, names, cut);
            if (engine->HasStrings()) throw sphere::draw::Problem("a string cannot be scanned with loop indices");
         } catch (const sphere::draw::Problem &p) {
            Error("TTree::Scan", "%s", p.what());
            return -1;
         }
      }
      TString opt = option ? option : "";
      int width = 9, precision = 9;
      if (opt.Contains("colsize=")) width = std::atoi(opt.Data() + opt.Index("colsize=") + 8);
      if (opt.Contains("precision=")) precision = std::atoi(opt.Data() + opt.Index("precision=") + 10);
      if (width < 4) width = 4;
      const std::vector<int> loops = engine->Loops();
      std::string head = "*    Row   ";
      if (uses) {
         for (int k : loops) head += TString::Format("* %6s ", ("i" + std::to_string(k) + "$").c_str()).Data();
      } else {
         head += "* Instance ";
      }
      for (const std::string &n : names) {
         std::string t = sphere::draw::text::Trim(n);
         if (static_cast<int>(t.size()) > width) t = t.substr(0, width);
         head += TString::Format("* %*s ", width, t.c_str()).Data();
      }
      head += "*";
      const std::string rule(head.size(), '*');
      std::printf("%s\n%s\n%s\n", rule.c_str(), head.c_str(), rule.c_str());
      Long64_t rows = 0;
      const Long64_t todo = GetEntriesToProcess(firstentry, nentries);
      Int_t tree = -1;
      for (Long64_t entry = firstentry; entry < firstentry + todo; ++entry) {
         const Long64_t number = fTree->GetEntryNumber(entry);
         if (number < 0) break;
         if (fTree->LoadTree(number) < 0) break;
         if (fTree->GetTreeNumber() != tree) {
            tree = fTree->GetTreeNumber();
            engine->Notify();
         }
         engine->Run([&](double) {
            std::string row = TString::Format("* %8lld ", number).Data();
            if (uses) {
               for (int k : loops) row += TString::Format("* %6d ", engine->Index(k)).Data();
            } else {
               row += TString::Format("* %8lld ", engine->Combination()).Data();
            }
            for (size_t d = 0; d < names.size(); ++d)
               row += TString::Format("* %*.*g ", width, precision, engine->Value(d)).Data();
            std::printf("%s*\n", row.c_str());
            ++rows;
         });
      }
      std::printf("%s\n==> %lld selected %s\n", rule.c_str(), rows, rows == 1 ? "entry" : "entries");
      return rows;
   }
};

namespace sphere {
namespace draw {

/// Every TTree made from now on draws with loop indices; true when it is on. The class is found through the
/// interpreter (TClass::New builds the player), so call it once the header is declared, not from a static initializer.
inline bool Enable()
{
   static bool on = false;
   if (on) return true;
   if (!TClass::GetClass("SphereTreePlayer")) return false;
   TVirtualTreePlayer::SetPlayer("SphereTreePlayer");
   on = true;
   return true;
}

/// A tree that had already drawn keeps ROOT's player: this hands it to Sphere's for its next Draw or Scan.
inline void Adopt(TTree *tree)
{
   if (!tree) return;
   TVirtualTreePlayer *&player = tree->*detail::TreeAccess::Player();
   if (player && dynamic_cast<SphereTreePlayer *>(player)) return;
   delete player;
   player = nullptr;
}

} // namespace draw
} // namespace sphere

#endif // SPHERE_DRAW_H
