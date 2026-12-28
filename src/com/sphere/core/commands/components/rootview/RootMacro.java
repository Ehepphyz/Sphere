package com.sphere.core.commands.components.rootview;

import com.sphere.core.commands.components.rootview.RootPadPainter.View;
import com.sphere.core.commands.components.rootview.RootScene.Axis;
import com.sphere.core.commands.components.rootview.RootScene.AxisStyle;
import com.sphere.core.commands.components.rootview.RootScene.Cloud3D;
import com.sphere.core.commands.components.rootview.RootScene.Entry;
import com.sphere.core.commands.components.rootview.RootScene.Framed;
import com.sphere.core.commands.components.rootview.RootScene.Graph;
import com.sphere.core.commands.components.rootview.RootScene.Graph2D;
import com.sphere.core.commands.components.rootview.RootScene.Group;
import com.sphere.core.commands.components.rootview.RootScene.Hist;
import com.sphere.core.commands.components.rootview.RootScene.Item;
import com.sphere.core.commands.components.rootview.RootScene.Known;
import com.sphere.core.commands.components.rootview.RootScene.Pad;
import com.sphere.core.commands.components.rootview.RootScene.Pave;
import com.sphere.core.commands.components.rootview.RootScene.Segment;
import com.sphere.core.commands.components.rootview.RootScene.Shape;
import com.sphere.core.commands.components.rootview.RootScene.Text;
import com.sphere.core.hepstats.Tabulated;

import java.awt.Color;
import java.util.Arrays;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.function.ToDoubleFunction;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A canvas written as the ROOT macro that draws it again, as
 * TCanvas::SaveAs(".C") writes one: the canvas, its pads, each object built
 * from its numbers (a histogram's bins, a graph's points, a function's
 * formula and parameters, or its values when it is C++ code), its
 * attributes, the option it was drawn with, and what Sphere's views changed
 * (zoom, log scales, grid, angles).
 *
 * The same code rebuilds a canvas in the ROOT engine, where any function of
 * a context menu Sphere does not do itself can then be called on the very
 * object the user pointed at.
 */
final class RootMacro {

    /** The macro, and the C++ variable of each object, pad and canvas written. */
    record Result(String code, Map<Object, String> names, String canvas) {
    }

    /** What a formula calls: the word before each parenthesis. */
    private static final Pattern CALLED = Pattern.compile("([A-Za-z_]\\w*(?:::\\w+)*)\\s*\\(");
    /** A formula that is C++ code as text, "[](double *x, double *p) { return ...; }": ROOT must be told its parameters. */
    private static final Pattern CODE = Pattern.compile("\\s*\\[[&=]?]\\s*\\(.*", Pattern.DOTALL);

    private static final String NUMBER = "[-+]?(\\d+\\.?\\d*|\\.\\d+)([eE][-+]?\\d+)?";

    /**
     * How a macro tells a function from its values at the points x, NAN where it has none. The polynomial is the same for a
     * whole gap, so that the curve goes through every point without a step; of two points at most, it is the straight line.
     * Plain functions of a local type, and no lambda: they leave nothing in the session that runs the macro, and ROOT, which
     * breaks off when a TF1 holds a lambda of a macro run twice, runs it again.
     */
    private static final String CURVE = """
        /* A function that is C++ code is written here by its values. Between two points it is the polynomial through the
           nearest ones, taken one at a time on the side where it bends less, as many as make its last terms the smallest. */
        struct SphereCurve {
           static Double_t at(Int_t n, const Double_t *x, const Double_t *v, Double_t t, Int_t most)
           {
              const Int_t gap = TMath::Range(0, n - 2, Int_t(TMath::BinarySearch(Long64_t(n), x, t)));
              const Double_t h = x[gap + 1] - x[gap], s = (t - x[gap]) / h, middle = s > 0 && s < 1 ? 0.5 : s;
              const Int_t near = s < 0.5 ? 0 : 1;
              if (TMath::Abs(s - near) < 1e-9) return v[gap + near];
              Int_t l = gap, r = gap + 1;
              /* the differences of the values: from the first point taken (a) and the one before it (c), to the last (b) and
                 the one after it (d) */
              Double_t a[21] = {v[l]}, b[21] = {v[r]}, c[21], d[21];
              a[1] = b[1] = b[0] - a[0];
              if (s < -1 || s > 2 || !TMath::Finite(a[1])) return NAN;
              const Double_t digits = 2e-16 * (TMath::Abs(a[0]) + TMath::Abs(b[0]));
              Double_t sum = a[0] + a[1] * s, best = sum, least = INFINITY, before = 0, last = TMath::Abs(a[1] * middle);
              Double_t here = s * (s - 1), there = middle * (middle - 1);
              for (Int_t k = 2; k < most && least > digits; ++k) {
                 c[0] = l > 0 ? v[l - 1] : NAN;
                 d[0] = r < n - 1 ? v[r + 1] : NAN;
                 const Bool_t under = TMath::Finite(c[0]), over = TMath::Finite(d[0]);
                 if (!under && !over) break;
                 for (Int_t j = 0; under && j < k; ++j) c[j + 1] = (a[j] - c[j]) * h / (x[l + j] - x[l - 1]);
                 for (Int_t j = 0; over && j < k; ++j) d[j + 1] = (d[j] - b[j]) * h / (x[r + 1] - x[r - j]);
                 Bool_t down = under;
                 if (under && over) {
                    down = x[gap] - x[l - 1] + middle * h <= x[r + 1] - x[gap] - middle * h;
                    if (4 * TMath::Abs(down ? d[k] : c[k]) < TMath::Abs(down ? c[k] : d[k])) down = !down;
                 }
                 const Double_t next = down ? c[k] : d[k], size = TMath::Abs(next * there);
                 sum += next * here;
                 if (k > 2 && size + last + before < least) {
                    least = size + last + before;
                    best = sum;
                 }
                 before = last;
                 last = size;
                 for (Int_t j = 0; j <= k; ++j) (down ? a : b)[j] = down ? c[j] : d[j];
                 (down ? b : a)[k] = next;
                 const Double_t at = (x[down ? --l : ++r] - x[gap]) / h;
                 here *= s - at;
                 there *= middle - at;
              }
              return best;
           }
        """;
    /** The same on a grid, whose lines are numbered by y. */
    private static final String SURFACE = """
           /* on a grid: along the lines next to the point, then across them */
           static Double_t at(Int_t n, const Double_t *x, Int_t m, const Double_t *y, const Double_t *v, const Double_t *t, Int_t most)
           {
              const Int_t gap = TMath::Range(0, m - 2, Int_t(TMath::BinarySearch(Long64_t(m), y, t[1])));
              const Int_t first = TMath::Max(0, gap + 1 - most), end = TMath::Min(m, gap + 1 + most);
              Double_t line[40];
              for (Int_t j = first; j < end; ++j) line[j - first] = at(n, x, v + j * n, t[0], most);
              return at(end - first, y + first, line, t[1], most);
           }
        """;
    /** How many points the polynomial of a curve takes at most, and that of a surface in each direction, where each costs a line. */
    private static final int CURVE_POINTS = 20, SURFACE_POINTS = 10;

    /** Whether the axes of the pad being written are logarithmic. */
    private boolean logx, logy;
    private final StringBuilder b = new StringBuilder(8192);
    private final Map<Object, String> names = new IdentityHashMap<>();
    private final Function<Pad, View> views;
    private final RootScene scene;
    /** Run in a session that has functions of its own, which keep their names there. */
    private final boolean session;
    /** Whether a function is written by its values, with CURVE, and one of x and y, with SURFACE. */
    private boolean curves;
    private boolean surfaces;
    private int counter;

    private RootMacro(RootScene scene, Function<Pad, View> views, boolean session) {
        this.scene = scene;
        this.views = views;
        this.session = session;
    }

    /**
     * The statements that draw the scene again (no braces around them): a
     * canvas named canvasName, every object created with new and owned by its
     * pad (kCanDelete), so that deleting the canvas frees all.
     */
    static Result canvas(RootScene scene, Function<Pad, View> views, String canvasName) {
        return canvas(scene, views, canvasName, true);
    }

    private static Result canvas(RootScene scene, Function<Pad, View> views, String canvasName, boolean session) {
        final RootMacro m = new RootMacro(scene, views, session);
        m.write(canvasName);
        final String curve = !m.curves ? "" : CURVE + (m.surfaces ? SURFACE : "") + "};\n";
        return new Result(curve + m.b, m.names, "c_sphere");
    }

    /** A whole macro file, as SaveAs(".C") writes: a function named after the file. */
    static String file(RootScene scene, Function<Pad, View> views, String function) {
        final Result r = canvas(scene, views, scene.name == null || scene.name.isBlank() ? "c1" : scene.name, false);
        return "// Written by Sphere from the canvas " + (scene.name == null ? "" : scene.name) + "\n"
            + "// Run it with: root " + function + ".C\n\n"
            + "#include \"TCanvas.h\"\n#include \"TH1.h\"\n#include \"TH2.h\"\n#include \"TH3.h\"\n#include \"TProfile.h\"\n"
            + "#include \"TProfile2D.h\"\n#include \"TF1.h\"\n#include \"TF2.h\"\n#include \"TGraph.h\"\n#include \"TGraphErrors.h\"\n"
            + "#include \"TGraphAsymmErrors.h\"\n#include \"TGraph2D.h\"\n#include \"THStack.h\"\n#include \"TMultiGraph.h\"\n"
            + "#include \"TLatex.h\"\n#include \"TLegend.h\"\n#include \"TPaveText.h\"\n#include \"TPaveLabel.h\"\n#include \"TLine.h\"\n"
            + "#include \"TArrow.h\"\n#include \"TBox.h\"\n#include \"TWbox.h\"\n#include \"TEllipse.h\"\n#include \"TMarker.h\"\n"
            + "#include \"TPolyLine.h\"\n#include \"TPolyMarker.h\"\n#include \"TPolyMarker3D.h\"\n#include \"TPolyLine3D.h\"\n"
            + "#include \"TColor.h\"\n#include \"TStyle.h\"\n#include \"TDirectory.h\"\n#include \"TMath.h\"\n"
            + "#include \"TLegendEntry.h\"\n#include \"TROOT.h\"\n#include \"TClass.h\"\n#include <cmath>\n\n"
            + "void " + function + "()\n{\n" + indent(r.code()) + "}\n";
    }

    private static String indent(String code) {
        final StringBuilder out = new StringBuilder();
        for (String line : code.split("\n", -1)) {
            if (!line.isEmpty()) out.append("   ").append(line);
            out.append('\n');
        }
        return out.toString().stripTrailing() + "\n";
    }

    /* ------------------------------------------------------------------ */

    private void line(String s) {
        b.append(s).append('\n');
    }

    private String var(String prefix) {
        return prefix + "_" + (++counter);
    }

    private View view(Pad p) {
        return views == null ? null : views.apply(p);
    }

    private void write(String canvasName) {
        line("TDirectory::TContext sphere_context(nullptr); /* the objects belong to their pads, not to a file */");
        if (session) line("const Bool_t sphere_listed = TF1::DefaultAddToGlobalList(kFALSE); /* the session keeps its functions of the same names */");
        line("gStyle->SetOptStat(" + scene.optStat + ");");
        line("gStyle->SetOptTitle(" + scene.optTitle + ");");
        line("gStyle->SetOptFit(" + scene.optFit + ");");
        line("gStyle->SetStatFormat(" + q(scene.statFormat) + ");");
        line("gStyle->SetFitFormat(" + q(scene.fitFormat) + ");");
        // ROOT is told the size of the window, which is 4 x 28 pixels larger than the canvas in it.
        line("TCanvas *c_sphere = new TCanvas(" + q(canvasName) + ", " + q(scene.title) + ", " + (scene.width + 4) + ", "
            + (scene.height + 28) + ");");
        if (scene.grayscale) line("c_sphere->SetGrayscale(kTRUE);");
        if (scene.fixedAspect) line("c_sphere->SetFixedAspectRatio(kTRUE);");
        names.put(scene, "c_sphere");
        names.put(scene.pad, "c_sphere");
        pad(scene.pad, "c_sphere");
        if (session) line("TF1::DefaultAddToGlobalList(sphere_listed);");
        line("c_sphere->cd();");
        line("c_sphere->Update();");
    }

    private void pad(Pad p, String v) {
        final View view = view(p);
        if (p.fill != null) line(v + "->SetFillColor(" + color(p.fill) + ");");
        line(String.format(Locale.ROOT, "%s->SetMargin(%s, %s, %s, %s);", v, n(p.lm), n(p.rm), n(p.bm), n(p.tm)));
        logx = view != null && view.logx != null ? view.logx : p.logx;
        logy = view != null && view.logy != null ? view.logy : p.logy;
        final boolean logz = view != null && view.logz != null ? view.logz : p.logz;
        final boolean gridx = view != null && view.gridx != null ? view.gridx : p.gridx;
        final boolean gridy = view != null && view.gridy != null ? view.gridy : p.gridy;
        if (logx) line(v + "->SetLogx(1);");
        if (logy) line(v + "->SetLogy(1);");
        if (logz) line(v + "->SetLogz(1);");
        if (gridx) line(v + "->SetGridx(1);");
        if (gridy) line(v + "->SetGridy(1);");
        if (p.tickx != 0) line(v + "->SetTickx(" + p.tickx + ");");
        if (p.ticky != 0) line(v + "->SetTicky(" + p.ticky + ");");
        if (p.borderMode != 0) line(v + "->SetBorderMode(" + p.borderMode + ");");
        if (p.borderSize != 2) line(v + "->SetBorderSize(" + p.borderSize + ");");
        if (p.crosshair) line(v + "->SetCrosshair(1);");
        if (p.fixedAspect) line(v + "->SetFixedAspectRatio(kTRUE);");
        final double theta = view != null && Double.isFinite(view.theta) ? view.theta : p.theta;
        final double phi = view != null && Double.isFinite(view.phi) ? view.phi : p.phi;
        if (theta != 30) line(v + "->SetTheta(" + n(theta) + ");");
        if (phi != 30) line(v + "->SetPhi(" + n(phi) + ");");
        if (p.main() == null && p.hasUserRange()) {
            line(v + "->Range(" + n(p.ux1) + ", " + n(p.uy1) + ", " + n(p.ux2) + ", " + n(p.uy2) + ");");
        }
        final Item main = p.main();
        boolean first = true;
        for (Item i : p.items) {
            String option = i.option == null ? "" : i.option;
            if (i == main && view != null && view.option != null) option = view.option;
            if (i instanceof Pave pv && pv.isTitle()) continue;
            final String iv = item(i);
            if (iv == null) continue;
            line(v + "->cd();");
            final boolean alone = i instanceof Hist h && outlined(h, option);
            line(iv + "->Draw(" + q(drawn(i, alone ? "HIST " + option : option, first)) + ");");
            if (alone && !((Hist) i).fits.isEmpty()) line(iv + "->Draw(\"FUNC SAME\"); /* what is fitted to it, which HIST leaves out */");
            if (i == main) {
                after(i, iv, p, view);
                first = false;
            }
        }
        for (Pad sub : p.pads) {
            final String sv = var("pad");
            names.put(sub, sv);
            line(v + "->cd();");
            line("TPad *" + sv + " = new TPad(" + q(sub.name) + ", " + q(sub.title) + ", " + n(sub.px) + ", " + n(sub.py)
                + ", " + n(sub.px + sub.pw) + ", " + n(sub.py + sub.ph) + ");");
            line(sv + "->SetBit(kCanDelete);");
            line(sv + "->Draw();");
            line(sv + "->cd();");
            pad(sub, sv);
        }
    }

    /** The option to draw an object with: the axes come with the first one, the others go over them. */
    private static String drawn(Item i, String option, boolean first) {
        if (i instanceof Pave || i instanceof Text || i instanceof Segment || i instanceof Shape) return option;
        // the colors taken from a palette are known by now, and written
        String o = option.replaceAll("(?i)PFC|PLC|PMC", "");
        if (!o.equals(option)) o = o.strip();
        final boolean many = i instanceof Group g && "mgraph".equals(g.kind);
        // a space before "SAME" and nothing else would draw only the axes
        if (!many && !(i instanceof Graph)) return first || o.toUpperCase(Locale.ROOT).contains("SAME") ? o : o.isEmpty() ? "SAME" : o + " SAME";
        o = o.replaceAll("(?i)SAMES?", "").strip();
        if (o.isEmpty()) o = "L";
        if (first) return o.toUpperCase(Locale.ROOT).contains("A") ? o : "A" + o;
        // TMultiGraph::Draw clears the pad for any "a", even the one of "same", without which it goes over the rest anyway
        return many ? o.replaceAll("(?i)A", "") : o + " SAME";
    }

    /**
     * The least value an object shows, when it was asked.
     *
     * @param frames whether ROOT would draw nothing on a logarithmic axis asked to begin at 0 or below: it finds where then
     */
    private void least(String v, double min, boolean frames) {
        if (!Double.isNaN(min) && !(logy && frames && min <= 0)) line(v + "->SetMinimum(" + n(min) + ");");
    }

    /** Whether a histogram must be told to keep its outline: given errors, which Sphere does not show, ROOT would draw them. */
    private static boolean outlined(Hist h, String option) {
        return h.dim == 1 && !h.isFunction() && !h.sumw2 && errors(h) && !option.toUpperCase(Locale.ROOT).contains("HIST")
            && !RootOption.of(h, option).errors();
    }

    /** Whether the errors of a histogram say more than its contents do. */
    private static boolean errors(Hist h) {
        return h.err != null && (h.className.startsWith("TProfile") || h.dim > 1 || h.weighted());
    }

    /** What is set on the axes once the main object is drawn: their style, the range of the frame, Sphere's zoom and titles. */
    private void after(Item main, String v, Pad p, View view) {
        final String[] axes = {"GetXaxis()", "GetYaxis()", "GetZaxis()"};
        final boolean hasZ = main instanceof Hist h && h.dim >= 2 || main instanceof Graph2D;
        for (int a = 0; a < 3; a++) {
            if (a == 2 && !hasZ) continue;
            style(v + "->" + axes[a], p.axes[a]);
        }
        final Group stack = main instanceof Group g && "stack".equals(g.kind) ? g : null;
        final double[] xr = view != null && view.xr != null ? RootFrame.positive(view.xr, logx)
            : main instanceof Framed f && RootFrame.set(f.lo, f.hi) ? new double[]{f.lo, f.hi} : null;
        final String option = RootPadPainter.option(p, view);
        if (logy && main instanceof Hist h && h.dim == 1 && h.min <= 0) {
            line(v + "->SetMinimum(" + n(RootFrame.y(p, option, view != null ? view.xr : null, true)[0]) + "); /* asked at " + n(h.min)
                + ", where ROOT would draw nothing on a logarithmic axis */");
        }
        if (xr != null && stack != null) {
            final int[] bins = RootFrame.bins(stack, xr[0], xr[1]);
            line(v + "->GetXaxis()->SetRange(" + bins[0] + ", " + bins[1] + ");");
        } else if (xr != null) {
            line(v + "->GetXaxis()->" + (main instanceof Framed ? "SetLimits(" : "SetRangeUser(") + n(xr[0]) + ", " + n(xr[1]) + ");");
        }
        if (view == null) return;
        if (view.yr != null) {
            if (main instanceof Hist h && h.dim >= 2) {
                line(v + "->GetYaxis()->SetRangeUser(" + n(view.yr[0]) + ", " + n(view.yr[1]) + ");");
            } else {
                final double[] seen = RootFrame.positive(view.yr, logy);
                final double[] yr = RootFrame.moves(main, option, logy) ? RootFrame.asked(seen[0], seen[1]) : seen;
                line(v + "->SetMinimum(" + n(yr[0]) + ");");
                line(v + "->SetMaximum(" + n(yr[1]) + ");");
            }
        }
        if (view.zr != null && hasZ) {
            line(v + "->SetMinimum(" + n(view.zr[0]) + ");");
            line(v + "->SetMaximum(" + n(view.zr[1]) + ");");
        }
        if (stack != null && (view.xTitle != null || view.yTitle != null)) {
            // the axes of a stack have the titles of the stack, each time it is painted
            line(v + "->SetTitle(" + q(RootFrame.titles(stack.title, view.xTitle != null ? view.xTitle : stack.xTitle,
                view.yTitle != null ? view.yTitle : stack.yTitle)) + ");");
            return;
        }
        if (view.xTitle != null) line(v + "->GetXaxis()->SetTitle(" + q(view.xTitle) + ");");
        if (view.yTitle != null) line(v + "->GetYaxis()->SetTitle(" + q(view.yTitle) + ");");
        if (view.zTitle != null && hasZ) line(v + "->GetZaxis()->SetTitle(" + q(view.zTitle) + ");");
        if (view.statsOff && main instanceof Hist) line(v + "->SetStats(0);");
    }

    /** An axis's style, only where it differs from ROOT's defaults. */
    private void style(String a, AxisStyle s) {
        final AxisStyle d = new AxisStyle();
        if (s.ndivisions != d.ndivisions || s.optimize != d.optimize) {
            line(a + "->SetNdivisions(" + s.ndivisions + ", " + (s.optimize ? "kTRUE" : "kFALSE") + ");");
        }
        if (s.axisColor != null) line(a + "->SetAxisColor(" + color(s.axisColor) + ");");
        if (s.labelColor != null) line(a + "->SetLabelColor(" + color(s.labelColor) + ");");
        if (s.labelFont != d.labelFont) line(a + "->SetLabelFont(" + s.labelFont + ");");
        if (s.labelOffset != d.labelOffset) line(a + "->SetLabelOffset(" + n(s.labelOffset) + ");");
        if (s.labelSize != d.labelSize) line(a + "->SetLabelSize(" + n(s.labelSize) + ");");
        if (s.tickLength != d.tickLength) line(a + "->SetTickLength(" + n(s.tickLength) + ");");
        if (s.titleOffset != d.titleOffset) line(a + "->SetTitleOffset(" + n(s.titleOffset) + ");");
        if (s.titleSize != d.titleSize) line(a + "->SetTitleSize(" + n(s.titleSize) + ");");
        if (s.titleColor != null) line(a + "->SetTitleColor(" + color(s.titleColor) + ");");
        if (s.titleFont != d.titleFont) line(a + "->SetTitleFont(" + s.titleFont + ");");
        if (s.maxDigits != d.maxDigits) line(a + "->SetMaxDigits(" + s.maxDigits + ");");
        if (s.moreLogLabels) line(a + "->SetMoreLogLabels(kTRUE);");
        if (s.noExponent) line(a + "->SetNoExponent(kTRUE);");
        if (s.decimals) line(a + "->SetDecimals(kTRUE);");
        if (s.timeDisplay) line(a + "->SetTimeDisplay(1);");
        if (s.timeFormat != null && !s.timeFormat.isBlank()) line(a + "->SetTimeFormat(" + q(s.timeFormat) + ");");
        if (s.rotateTitle) line(a + "->RotateTitle(kTRUE);");
        if (s.centerTitle) line(a + "->CenterTitle(kTRUE);");
        if (s.centerLabels) line(a + "->CenterLabels(kTRUE);");
        if (!"+".equals(s.ticks)) line(a + "->SetTicks(" + q(s.ticks) + ");");
        if (!"h".equals(s.labelsOption)) line(a + "->LabelsOption(" + q(s.labelsOption) + ");");
    }

    /* ------------------------------------------------------------------ */
    /* Objects                                                             */
    /* ------------------------------------------------------------------ */

    /** Creates an object; answers its variable, or null for what ROOT cannot be given back from numbers. */
    private String item(Item i) {
        final String v;
        if (i instanceof Hist h) v = histOrFunction(h);
        else if (i instanceof Graph g) v = graph(g);
        else if (i instanceof Graph2D g) v = graph2D(g);
        else if (i instanceof Group g) v = group(g);
        else if (i instanceof Text t) v = text(t);
        else if (i instanceof Pave p) v = pave(p);
        else if (i instanceof Segment s) v = segment(s);
        else if (i instanceof Shape s) v = shape(s);
        else if (i instanceof Cloud3D c) v = cloud(c);
        else {
            line("/* " + plain(i.className + " " + i.name) + ": not written, Sphere only names it */");
            return null;
        }
        if (v == null) return null;
        names.put(i, v);
        line(v + "->SetBit(kCanDelete);");
        return v;
    }

    private void attributes(String v, Item i, boolean line, boolean fill, boolean marker) {
        if (line) {
            if (i.line != null) line(v + "->SetLineColor(" + color(i.line) + ");");
            if (i.lineWidth != 1) line(v + "->SetLineWidth(" + n(i.lineWidth) + ");");
            if (i.lineStyle != 1) line(v + "->SetLineStyle(" + i.lineStyle + ");");
        }
        if (fill) {
            if (i.fill != null) line(v + "->SetFillColor(" + color(i.fill) + ");");
            // Only a function is hollow unless told otherwise.
            if (i.fillStyle != 0 || !(i instanceof Hist h && h.isFunction())) line(v + "->SetFillStyle(" + i.fillStyle + ");");
        }
        if (marker) {
            if (i.marker != null) line(v + "->SetMarkerColor(" + color(i.marker) + ");");
            if (i.markerStyle != 1) line(v + "->SetMarkerStyle(" + i.markerStyle + ");");
            if (i.markerSize != 1) line(v + "->SetMarkerSize(" + n(i.markerSize) + ");");
        }
    }

    private String histOrFunction(Hist h) {
        final String v = h.isFunction() ? function(h) : null;
        if (v == null) return hist(h);
        if (session) line("if (gROOT->GetListOfFunctions()->FindObject(" + q(h.name) + ") == nullptr) " + v + "->AddToGlobalList();");
        return v;
    }

    private static boolean canFormula(Hist f) {
        if (f.formula == null || f.formula.isBlank()) return false;
        try {
            final RootFormula rf = RootFormula.parse(f.formula);
            return rf.parameters() == 0 || f.parameters != null && f.parameters.length >= rf.parameters();
        } catch (RuntimeException e) {
            return f.parameters != null || f.formula.indexOf('[') < 0 || CODE.matcher(f.formula).matches();
        }
    }

    /**
     * A function: by its formula, or by its values when it is C++ code. When its formula calls what the session that runs
     * the macro may not have, by the formula if it has it, else by the values. Null when neither says enough.
     */
    private String function(Hist f) {
        final boolean formula = canFormula(f);
        final Points values = formula && f.known == null ? null : points(f);
        if (!formula && values == null) return null;
        final String v = var("f");
        final String cls = f.dim == 2 ? "TF2" : "TF1";
        final String range = ", " + n(f.x.lo) + ", " + n(f.x.hi) + (f.dim == 2 ? ", " + n(f.y.lo) + ", " + n(f.y.hi) : "");
        final int np = f.parameters == null ? 0 : f.parameters.length;
        final String text = formula ? numbered(f) : f.name;
        final String made = "new " + cls + "(" + q(f.name) + ", ";
        final String byValues = made + v + "_code::value" + range + ", " + np + ");";
        if (values != null) code(v, values);
        if (formula) {
            final boolean code = CODE.matcher(f.formula).matches();
            final String there = values == null || code ? "" : present(f.formula);
            line(cls + " *" + v + " = " + (there.isEmpty() ? "" : there + " ? ") + made + q(text) + range + (code ? ", " + np : "") + ")"
                + (there.isEmpty() ? ";" : " : nullptr;"));
            if (values != null) {
                line("if (" + (there.isEmpty() ? "" : v + " == nullptr || ") + "!" + v + "->IsValid()) { /* what it calls is not known here: by its values */");
                line("   delete " + v + ";");
                line("   " + v + " = " + byValues);
                line("}");
            }
        } else {
            line(cls + " *" + v + " = " + byValues + (np > 0 ? " /* its parameters no longer change it */" : ""));
        }
        if (f.dim == 2) line(v + "->SetNpy(" + f.ny() + ");");
        line(v + "->SetNpx(" + Math.max(4, f.nx()) + ");");
        for (int k = 0; k < np; k++) {
            final String name = f.parameterNames != null && k < f.parameterNames.length ? f.parameterNames[k] : "p" + k;
            if (!name.equals("p" + k)) line(v + "->SetParName(" + k + ", " + q(name) + ");");
            line(v + "->SetParameter(" + k + ", " + n(f.parameters[k]) + ");");
        }
        final String title = trimmed(title(f));
        if (!title.equals(text) || formula && values != null) line(v + "->SetTitle(" + q(title) + ");");
        least(v, f.min, f.dim == 1);
        if (!Double.isNaN(f.max)) line(v + "->SetMaximum(" + n(f.max) + ");");
        if (f.x.first > 0) line(v + "->GetXaxis()->SetRange(" + f.x.first + ", " + f.x.last + ");");
        attributes(v, f, true, true, true);
        if (f.lineWidth == 1) line(v + "->SetLineWidth(1);");
        return v;
    }

    /** Values a function is written by, and how many of them the curve between two takes at most. */
    private record Points(Known known, int most) {
    }

    /** The C++ function that has these values, which ROOT makes a TF1 or a TF2 of. */
    private void code(String v, Points p) {
        final Known k = p.known();
        final boolean surface = k.y() != null;
        line("struct " + v + "_code {");
        line("   static Double_t value(Double_t *at, Double_t *)");
        line("   {");
        line("      static const Double_t x[] = " + array(k.x()) + ";");
        if (surface) line("      static const Double_t y[] = " + array(k.y()) + ";");
        line("      static const Double_t v[] = " + array(k.values()) + ";");
        line("      return SphereCurve::at(" + k.x().length + ", x, " + (surface ? k.y().length + ", y, v, at, " : "v, at[0], ")
            + p.most() + ");");
        line("   }");
        line("};");
        curves = true;
        surfaces |= surface;
    }

    /**
     * What a function that is code is written with, so that the macro draws what is seen here: the values ROOT asked it for,
     * joined by polynomials, or by straight lines when ROOT has no more of it either (it was read from a file); else the
     * values drawn, joined by lines. Null when too few are known.
     */
    private static Points points(Hist f) {
        final Known drawn = f.drawn();
        final Known known = f.known != null ? f.known : drawn;
        final Tabulated smooth = known == null || known.values().length < known.x().length ? null : known.function();
        if (smooth == null) return null;
        if (known == drawn || gives(known, smooth, drawn)) return new Points(known, f.dim == 2 ? SURFACE_POINTS : CURVE_POINTS);
        return new Points(gives(known, at -> lines(known, at), drawn) ? known : drawn, 2);
    }

    /** Whether points, and the curve between them, have the values drawn, to the digits these are kept with: a surface's are floats. */
    private static boolean gives(Known points, ToDoubleFunction<double[]> curve, Known drawn) {
        final int n = drawn.x().length;
        double top = 0;
        for (double v : drawn.values()) if (Double.isFinite(v)) top = Math.max(top, Math.abs(v));
        for (int i = 0; i < drawn.values().length; i++) {
            final double v = drawn.values()[i];
            if (!Double.isFinite(v)) continue;
            final double x = drawn.x()[i % n];
            final double y = drawn.y() == null ? 0 : drawn.y()[i / n];
            final int ix = at(points.x(), x);
            final int iy = points.y() == null ? 0 : at(points.y(), y);
            final double told = ix >= 0 && iy >= 0 ? points.values()[iy * points.x().length + ix] : curve.applyAsDouble(new double[]{x, y});
            if (!(Math.abs(told - v) <= 1e-6 * Math.abs(v) + 1e-12 * top)) return false;
        }
        return true;
    }

    /** The number of the point that is at a place, -1 when there is none. */
    private static int at(double[] points, double t) {
        final int gap = gap(points, t);
        final double s = (t - points[gap]) / (points[gap + 1] - points[gap]);
        return Math.abs(s) < 1e-9 ? gap : Math.abs(s - 1) < 1e-9 ? gap + 1 : -1;
    }

    /** The straight lines between values, along x, then along y. */
    private static double lines(Known k, double[] at) {
        final double[] x = k.x();
        final double[] y = k.y();
        final double[] v = k.values();
        final int i = gap(x, at[0]);
        final int j = y == null ? 0 : gap(y, at[1]);
        final double s = (at[0] - x[i]) / (x[i + 1] - x[i]);
        final int first = j * x.length + i;
        final double line = v[first] + s * (v[first + 1] - v[first]);
        if (y == null) return line;
        final int next = first + x.length;
        return line + (at[1] - y[j]) / (y[j + 1] - y[j]) * (v[next] + s * (v[next + 1] - v[next]) - line);
    }

    /** The number of the point before a place, among points in order that have another after it. */
    private static int gap(double[] points, double t) {
        final int found = Arrays.binarySearch(points, t);
        return Math.clamp(found >= 0 ? found : -found - 2, 0, points.length - 2);
    }

    /**
     * A formula with its parameters by their numbers. ROOT numbers again, by their names in alphabetical order, those that
     * have one: the mean of a crystal ball would take the place of its power.
     */
    private static String numbered(Hist f) {
        String text = f.formula;
        final List<String> named = f.parameterNames == null ? List.of() : List.of(f.parameterNames);
        if (CODE.matcher(text).matches() || named.size() != new HashSet<>(named).size()) return text;
        for (int k = 0; k < named.size(); k++) text = text.replace("[" + named.get(k) + "]", "[" + k + "]");
        return text;
    }

    /** The C++ that says whether the session has what a formula calls and Sphere does not know; "" when there is none. */
    private static String present(String formula) {
        final Set<String> all = new LinkedHashSet<>();
        final Matcher m = CALLED.matcher(formula);
        while (m.find()) {
            final String name = m.group(1);
            final int colons = name.lastIndexOf("::");
            if (colons < 0) {
                try {
                    RootFormula.parse(name + "(x)");
                } catch (RuntimeException unknown) {
                    all.add("gROOT->GetGlobalFunction(" + q(name) + ")");
                }
            } else if (!name.matches("(TMath|ROOT|std)::.*")) {
                final String scope = "TClass::GetClass(" + q(name.substring(0, colons)) + ")";
                all.add(scope + " && " + scope + "->GetMethodAny(" + q(name.substring(colons + 2)) + ")");
            }
        }
        return String.join(" && ", all);
    }

    /**
     * The functions fitted to an object, drawn with it, with what the statistics box shows of a fit: the errors of the
     * parameters, the chi2 and the degrees of freedom.
     */
    private void fits(String v, List<Hist> fits) {
        for (Hist f : fits) {
            final String fv = function(f);
            if (fv == null) continue;
            names.put(f, fv);
            for (int k = 0; k < f.fitResults.size(); k++) {
                final String[] row = f.fitResults.get(k);
                if (row.length < 3 || !row[1].matches(NUMBER) || !row[2].matches(NUMBER)) continue;
                if (row[0].equals("#chi2")) {
                    line(fv + "->SetChisquare(" + row[1] + ");");
                    line(fv + "->SetNDF(" + row[2] + ");");
                } else if (f.parameters != null && k < f.parameters.length) {
                    line(fv + "->SetParError(" + k + ", " + row[2] + ");");
                }
            }
            // It goes with its object, as after a fit: in ROOT's own list, it would be deleted under it when the session ends.
            line(fv + "->AddToGlobalList(kFALSE);");
            line(fv + "->SetParent(" + v + ");");
            line(v + "->GetListOfFunctions()->Add(" + fv + ");");
        }
    }

    private String hist(Hist h) {
        final String v = var("h");
        final boolean profile = h.className.startsWith("TProfile");
        final String cls = profile ? (h.dim == 1 ? "TProfile" : h.dim == 2 ? "TProfile2D" : "TProfile3D")
            : h.dim == 1 ? "TH1D" : h.dim == 2 ? "TH2D" : "TH3D";
        final StringBuilder ctor = new StringBuilder(cls + " *" + v + " = new " + cls + "(" + q(h.name) + ", " + q(title(h)));
        final Axis[] axes = {h.x, h.y, h.z};
        for (int a = 0; a < h.dim; a++) {
            final Axis ax = axes[a];
            if (ax.edges != null && ax.edges.length == ax.n + 1) {
                final String e = v + "_e" + "xyz".charAt(a);
                line("Double_t " + e + "[] = " + array(ax.edges) + ";");
                ctor.append(", ").append(ax.n).append(", ").append(e);
            } else {
                ctor.append(", ").append(ax.n).append(", ").append(n(ax.lo)).append(", ").append(n(ax.hi));
            }
        }
        if (profile && h.dim == 1 && h.x.edges != null) ctor.append(", \"").append(h.errorOption).append('"');
        line(ctor + ");");
        // A histogram with errors of its own is drawn by ROOT with error bars: they are given when they say more than sqrt(N).
        final boolean errors = errors(h);
        line("{");
        line("   Double_t v[] = " + array(h.v) + ";");
        if (errors) line("   Double_t e[] = " + array(h.err) + ";");
        if (profile && h.binEntries != null) line("   Double_t w[] = " + array(h.binEntries) + ";");
        final String loop = h.dim == 1 ? "for (Int_t i = 0; i < " + h.nx() + "; ++i) { const Int_t k = i, bin = i + 1;"
            : h.dim == 2 ? "for (Int_t j = 0; j < " + h.ny() + "; ++j) for (Int_t i = 0; i < " + h.nx()
                + "; ++i) { const Int_t k = j * " + h.nx() + " + i, bin = " + v + "->GetBin(i + 1, j + 1);"
            : "for (Int_t l = 0; l < " + h.nz() + "; ++l) for (Int_t j = 0; j < " + h.ny() + "; ++j) for (Int_t i = 0; i < "
                + h.nx() + "; ++i) { const Int_t k = (l * " + h.ny() + " + j) * " + h.nx() + " + i, bin = " + v
                + "->GetBin(i + 1, j + 1, l + 1);";
        line("   " + loop);
        if (profile) {
            // A profile keeps sums: the entries, the sum of the values, the sum of their squares.
            line("      const Double_t n = " + (h.binEntries != null ? "w[k]" : "1") + ";");
            line("      " + v + "->SetBinEntries(bin, n);");
            line("      " + v + "->SetBinContent(bin, v[k] * n);");
            if (errors) {
                final String spread = h.errorOption != null && h.errorOption.contains("s") ? "e[k]" : "e[k] * TMath::Sqrt(n)";
                line("      (*" + v + "->GetSumw2())[bin] = n * (" + spread + " * " + spread + " + v[k] * v[k]);");
            }
        } else {
            line("      " + v + "->SetBinContent(bin, v[k]);");
            if (errors) line("      " + v + "->SetBinError(bin, e[k]);");
        }
        line("   }");
        line("}");
        if (h.dim == 1 && !profile) {
            if (h.underflow != 0) line(v + "->SetBinContent(0, " + n(h.underflow) + ");");
            if (h.overflow != 0) line(v + "->SetBinContent(" + (h.nx() + 1) + ", " + n(h.overflow) + ");");
            if (h.sumw2 && !errors) line(v + "->Sumw2();");
        }
        // Of an axis shown in part, ROOT takes them again from the bins.
        if (h.dim < 3 && h.std > 0 && h.x.first <= 0 && (h.dim == 1 || h.stdY > 0 && h.y.first <= 0)) {
            final String s = v + "_s";
            line("Double_t " + s + "[TH1::kNstat]; /* the mean and the deviation of what was filled, which the bins no longer give */");
            line(v + "->GetStats(" + s + ");");
            if (h.dim == 2) {
                line(s + "[6] += " + s + "[0] * " + n(h.mean * h.meanY) + " - " + s + "[2] * " + s + "[4] / " + s + "[0];");
                line(s + "[4] = " + s + "[0] * " + n(h.meanY) + ", " + s + "[5] = " + s + "[0] * " + n(h.meanY * h.meanY + h.stdY * h.stdY) + ";");
            }
            line(s + "[2] = " + s + "[0] * " + n(h.mean) + ", " + s + "[3] = " + s + "[0] * " + n(h.mean * h.mean + h.std * h.std) + ";");
            line(v + "->PutStats(" + s + ");");
        }
        if (h.entries > 0) line(v + "->SetEntries(" + n(h.entries) + ");");
        if (profile && h.errorOption != null && !h.errorOption.isBlank()) line(v + "->SetErrorOption(" + q(h.errorOption) + ");");
        for (int a = 0; a < h.dim; a++) {
            final Axis ax = axes[a];
            final String get = v + "->Get" + "XYZ".charAt(a) + "axis()";
            if (ax.labels != null) {
                for (int k = 0; k < ax.labels.length && k < ax.n; k++) {
                    if (ax.labels[k] != null && !ax.labels[k].isEmpty()) line(get + "->SetBinLabel(" + (k + 1) + ", " + q(ax.labels[k]) + ");");
                }
            }
            if (ax.first > 0) line(get + "->SetRange(" + ax.first + ", " + ax.last + ");");
        }
        least(v, h.min, h.dim == 1);
        if (!Double.isNaN(h.max)) line(v + "->SetMaximum(" + n(h.max) + ");");
        if (!h.stats) line(v + "->SetStats(0);");
        if (h.barOffset != 0) line(v + "->SetBarOffset(" + n(h.barOffset) + ");");
        if (h.barWidth != 1) line(v + "->SetBarWidth(" + n(h.barWidth) + ");");
        attributes(v, h, true, true, true);
        fits(v, h.fits);
        return v;
    }

    private static String title(Hist h) {
        return RootFrame.titles(h.title, h.x == null ? "" : h.x.title, h.dim == 1 ? h.yTitle : h.y == null ? "" : h.y.title,
            h.dim == 3 && h.z != null ? h.z.title : h.zTitle);
    }

    /** Titles without the signs that follow the last one there is. */
    private static String trimmed(String titles) {
        return titles.replaceAll("(?<!#);+$", "");
    }

    private String graph(Graph g) {
        final String v = var("g");
        final int n = g.x.length;
        final String x = v + "_x";
        final String y = v + "_y";
        line("Double_t " + x + "[] = " + array(g.x) + ";");
        line("Double_t " + y + "[] = " + array(g.y) + ";");
        final boolean asym = g.className.contains("Asymm") || g.exl != null && g.exh != null && !same(g.exl, g.exh)
            || g.eyl != null && g.eyh != null && !same(g.eyl, g.eyh);
        if (asym) {
            final String[] e = {v + "_exl", v + "_exh", v + "_eyl", v + "_eyh"};
            final double[][] d = {g.exl, g.exh, g.eyl, g.eyh};
            for (int k = 0; k < 4; k++) line("Double_t " + e[k] + "[] = " + array(d[k] == null ? new double[n] : d[k]) + ";");
            line("TGraphAsymmErrors *" + v + " = new TGraphAsymmErrors(" + n + ", " + x + ", " + y + ", " + e[0] + ", " + e[1]
                + ", " + e[2] + ", " + e[3] + ");");
        } else if (g.eyl != null || g.exl != null) {
            line("Double_t " + v + "_ex[] = " + array(g.exl == null ? new double[n] : g.exl) + ";");
            line("Double_t " + v + "_ey[] = " + array(g.eyl == null ? new double[n] : g.eyl) + ";");
            line("TGraphErrors *" + v + " = new TGraphErrors(" + n + ", " + x + ", " + y + ", " + v + "_ex, " + v + "_ey);");
        } else {
            line("TGraph *" + v + " = new TGraph(" + n + ", " + x + ", " + y + ");");
        }
        line(v + "->SetName(" + q(g.name) + ");");
        final String title = g.title == null ? "" : g.title;
        line(v + "->SetTitle(" + q(title.isEmpty() ? "" : trimmed(RootFrame.titles(title, g.xTitle, g.yTitle))) + ");");
        if (title.isEmpty() && !g.xTitle.isEmpty()) line(v + "->GetXaxis()->SetTitle(" + q(g.xTitle) + ");");
        if (title.isEmpty() && !g.yTitle.isEmpty()) line(v + "->GetYaxis()->SetTitle(" + q(g.yTitle) + ");");
        if (!Double.isNaN(g.min)) line(v + "->SetMinimum(" + n(g.min) + ");");
        if (!Double.isNaN(g.max)) line(v + "->SetMaximum(" + n(g.max) + ");");
        if (g.editable) line(v + "->SetEditable(kTRUE);");
        attributes(v, g, true, true, true);
        fits(v, g.fits);
        return v;
    }

    private static boolean same(double[] a, double[] b) {
        return Arrays.equals(a, b);
    }

    private String graph2D(Graph2D g) {
        final String v = var("g2");
        line("Double_t " + v + "_x[] = " + array(g.x) + ";");
        line("Double_t " + v + "_y[] = " + array(g.y) + ";");
        line("Double_t " + v + "_z[] = " + array(g.z) + ";");
        line("TGraph2D *" + v + " = new TGraph2D(" + g.x.length + ", " + v + "_x, " + v + "_y, " + v + "_z);");
        line(v + "->SetName(" + q(g.name) + ");");
        line(v + "->SetTitle(" + q(RootFrame.titles(g.title, g.xTitle, g.yTitle, g.zTitle)) + ");");
        line(v + "->SetNpx(" + g.npx + ");");
        line(v + "->SetNpy(" + g.npy + ");");
        if (g.margin != 0.1) line(v + "->SetMargin(" + n(g.margin) + ");");
        if (g.marginZ != 0) line(v + "->SetMarginBinsContent(" + n(g.marginZ) + ");");
        if (!Double.isNaN(g.min)) line(v + "->SetMinimum(" + n(g.min) + ");");
        if (!Double.isNaN(g.max)) line(v + "->SetMaximum(" + n(g.max) + ");");
        attributes(v, g, true, true, true);
        return v;
    }

    private String group(Group g) {
        final boolean stack = "stack".equals(g.kind);
        final String v = var(stack ? "hs" : "mg");
        line((stack ? "THStack *" : "TMultiGraph *") + v + " = new " + (stack ? "THStack" : "TMultiGraph") + "(" + q(g.name)
            + ", " + q(trimmed(RootFrame.titles(g.title, g.xTitle, g.yTitle))) + ");");
        for (Item m : g.items) {
            final String mv = m instanceof Hist h ? hist(h) : m instanceof Graph gr ? graph(gr) : null;
            if (mv == null) continue;
            names.put(m, mv);
            final String own = m.option == null ? "" : m.option;
            final String option = m instanceof Hist h && outlined(h, g.opt() + " " + own) ? "HIST " + own : own;
            line(v + "->Add(" + mv + (option.isBlank() ? "" : ", " + q(option.strip())) + ");");
        }
        least(v, g.min, stack);
        if (!Double.isNaN(g.max)) line(v + "->SetMaximum(" + n(g.max) + ");");
        if (!stack) fits(v, g.fits);
        return v;
    }

    private String text(Text t) {
        final String v = var("tex");
        line("TLatex *" + v + " = new TLatex(" + n(t.x) + ", " + n(t.y) + ", " + q(t.text) + ");");
        if (t.ndc) line(v + "->SetNDC();");
        line(v + "->SetTextSize(" + n(t.size) + ");");
        if (t.color != null) line(v + "->SetTextColor(" + color(t.color) + ");");
        if (t.align != 11) line(v + "->SetTextAlign(" + t.align + ");");
        if (t.angle != 0) line(v + "->SetTextAngle(" + n(t.angle) + ");");
        if (t.font != 42) line(v + "->SetTextFont(" + t.font + ");");
        return v;
    }

    private String pave(Pave p) {
        final String corners = n(p.x1) + ", " + n(p.y1) + ", " + n(p.x2) + ", " + n(p.y2);
        final String v;
        if (p.isLegend()) {
            v = var("leg");
            line("TLegend *" + v + " = new TLegend(" + corners + ");");
            if (p.header != null && !p.header.isBlank()) line(v + "->SetHeader(" + q(p.header) + ", " + q(p.headerOption) + ");");
            if (p.nColumns > 1) line(v + "->SetNColumns(" + p.nColumns + ");");
            if (p.margin != 0.05) line(v + "->SetMargin(" + n(p.margin) + ");");
            for (Entry e : p.lines) {
                final String ev = var("entry");
                line("TLegendEntry *" + ev + " = " + v + "->AddEntry((TObject *)nullptr, " + q(e.text) + ", " + q(e.option) + ");");
                if (e.line != null) line(ev + "->SetLineColor(" + color(e.line) + ");");
                if (e.lineWidth != 1) line(ev + "->SetLineWidth(" + n(e.lineWidth) + ");");
                if (e.lineStyle != 1) line(ev + "->SetLineStyle(" + e.lineStyle + ");");
                if (e.fill != null) line(ev + "->SetFillColor(" + color(e.fill) + ");");
                if (e.fillStyle != 0) line(ev + "->SetFillStyle(" + e.fillStyle + ");");
                if (e.marker != null) line(ev + "->SetMarkerColor(" + color(e.marker) + ");");
                if (e.markerStyle != 21) line(ev + "->SetMarkerStyle(" + e.markerStyle + ");");
                if (e.color != null) line(ev + "->SetTextColor(" + color(e.color) + ");");
            }
        } else if (p.isLabel()) {
            v = var("pl");
            line("TPaveLabel *" + v + " = new TPaveLabel(" + corners + ", " + q(p.lines.isEmpty() ? "" : p.lines.get(0).text)
                + ", \"NDC\");");
        } else {
            v = var("pt");
            line("TPaveText *" + v + " = new TPaveText(" + corners + ", \"NDC\");");
            if (p.label != null && !p.label.isBlank()) line(v + "->SetLabel(" + q(p.label) + ");");
            if (p.margin != 0.05) line(v + "->SetMargin(" + n(p.margin) + ");");
            for (Entry e : p.lines) {
                if (e.separator) {
                    line(v + "->AddLine();");
                    continue;
                }
                final String tv = var("t");
                line("TText *" + tv + " = " + v + "->AddText(" + q(e.text) + ");");
                if (e.color != null) line(tv + "->SetTextColor(" + color(e.color) + ");");
                if (e.font != 0) line(tv + "->SetTextFont(" + e.font + ");");
                if (e.size != 0) line(tv + "->SetTextSize(" + n(e.size) + ");");
                if (e.align != 0) line(tv + "->SetTextAlign(" + e.align + ");");
            }
        }
        line(v + "->SetBorderSize(" + p.border + ");");
        if (p.cornerRadius != 0) line(v + "->SetCornerRadius(" + n(p.cornerRadius) + ");");
        if (p.shadowColor != null) line(v + "->SetShadowColor(" + color(p.shadowColor) + ");");
        if (p.textFont != 42) line(v + "->SetTextFont(" + p.textFont + ");");
        if (p.textSize != 0) line(v + "->SetTextSize(" + n(p.textSize) + ");");
        if (p.textAlign != (p.isLegend() ? 12 : 22)) line(v + "->SetTextAlign(" + p.textAlign + ");");
        line(v + "->SetName(" + q(p.name) + ");");
        attributes(v, p, true, true, false);
        return v;
    }

    private String segment(Segment s) {
        final String v = var("line");
        line("TLine *" + v + " = new TLine(" + n(s.x1) + ", " + n(s.y1) + ", " + n(s.x2) + ", " + n(s.y2) + ");");
        if (s.ndc) line(v + "->SetNDC();");
        attributes(v, s, true, false, false);
        return v;
    }

    private String shape(Shape s) {
        final String v;
        switch (s.kind) {
            case "box" -> {
                final boolean wbox = "TWbox".equals(s.className);
                v = var(wbox ? "wbox" : "box");
                line((wbox ? "TWbox *" : "TBox *") + v + " = new " + (wbox ? "TWbox" : "TBox") + "(" + n(s.x1) + ", " + n(s.y1)
                    + ", " + n(s.x2) + ", " + n(s.y2) + ");");
                if (wbox) {
                    line(v + "->SetBorderMode(" + s.borderMode + ");");
                    line(v + "->SetBorderSize(" + s.borderSize + ");");
                }
            }
            case "ellipse" -> {
                v = var("ell");
                line("TEllipse *" + v + " = new TEllipse(" + n(s.x1) + ", " + n(s.y1) + ", " + n(s.r1) + ", " + n(s.r2) + ", "
                    + n(s.phimin) + ", " + n(s.phimax) + ", " + n(s.theta) + ");");
                if (s.noEdges) line(v + "->SetNoEdges(kTRUE);");
            }
            case "arrow" -> {
                v = var("arrow");
                line("TArrow *" + v + " = new TArrow(" + n(s.x1) + ", " + n(s.y1) + ", " + n(s.x2) + ", " + n(s.y2) + ", "
                    + n(s.arrowSize) + ", " + q(s.arrowOption) + ");");
                if (s.arrowAngle != 60) line(v + "->SetAngle(" + n(s.arrowAngle) + ");");
            }
            case "marker" -> {
                v = var("mk");
                line("TMarker *" + v + " = new TMarker(" + n(s.x1) + ", " + n(s.y1) + ", " + s.markerStyle + ");");
            }
            case "polyline", "pm" -> {
                final boolean marks = "pm".equals(s.kind);
                v = var(marks ? "pm" : "pl");
                line("Double_t " + v + "_x[] = " + array(s.xs) + ";");
                line("Double_t " + v + "_y[] = " + array(s.ys) + ";");
                line((marks ? "TPolyMarker *" : "TPolyLine *") + v + " = new " + (marks ? "TPolyMarker" : "TPolyLine") + "("
                    + Math.min(s.xs.length, s.ys.length) + ", " + v + "_x, " + v + "_y);");
            }
            default -> {
                line("/* " + plain(s.className + " " + s.name) + ": not written */");
                return null;
            }
        }
        if (s.ndc && !"ellipse".equals(s.kind) && !"pm".equals(s.kind) && !"polyline".equals(s.kind)) {
            line("/* drawn in NDC in the original */");
        }
        // TMarker and TPolyMarker have no line and no fill, the others have no marker.
        final boolean marks = "marker".equals(s.kind) || "pm".equals(s.kind);
        attributes(v, s, !marks, !marks, marks);
        return v;
    }

    private String cloud(Cloud3D c) {
        final String v = var(c.isLine() ? "pl3" : "pm3");
        final double[] p = new double[c.p.length];
        for (int k = 0; k < p.length; k++) p[k] = c.p[k];
        line("Double_t " + v + "_p[] = " + array(p) + ";");
        line((c.isLine() ? "TPolyLine3D *" : "TPolyMarker3D *") + v + " = new " + (c.isLine() ? "TPolyLine3D" : "TPolyMarker3D")
            + "(" + c.size() + ", " + v + "_p);");
        attributes(v, c, true, false, true);
        return v;
    }

    /* ------------------------------------------------------------------ */
    /* C++ literals                                                        */
    /* ------------------------------------------------------------------ */

    /** A name in a comment: no quote in it, not even an apostrophe, for which ROOT's prompt would wait for the closing one. */
    static String plain(String s) {
        return s.replaceAll("['\"\\\\*/\\s]+", " ").strip();
    }

    static String q(String s) {
        if (s == null) return "\"\"";
        final StringBuilder b = new StringBuilder(s.length() + 2).append('"');
        for (char c : s.toCharArray()) {
            switch (c) {
                case '"' -> b.append("\\\"");
                case '\\' -> b.append("\\\\");
                case '\n' -> b.append("\\n");
                case '\r' -> b.append("\\r");
                case '\t' -> b.append("\\t");
                default -> {
                    if (c < 0x20) b.append(String.format("\\x%02x", (int) c));
                    else b.append(c);
                }
            }
        }
        return b.append('"').toString();
    }

    static String n(double v) {
        if (Double.isNaN(v)) return "TMath::QuietNaN()";
        if (Double.isInfinite(v)) return v > 0 ? "TMath::Infinity()" : "-TMath::Infinity()";
        if (v == Math.rint(v) && Math.abs(v) < 1e15) return Long.toString((long) v);
        return String.format(Locale.ROOT, "%.17g", v).replaceAll("0+e", "e").replaceAll("(\\.\\d*?)0+$", "$1");
    }

    static String array(double[] a) {
        if (a == null || a.length == 0) return "{0}";
        final StringBuilder b = new StringBuilder(a.length * 10 + 2).append('{');
        for (int k = 0; k < a.length; k++) {
            if (k > 0) b.append(k % 12 == 0 ? ",\n      " : ", ");
            b.append(Double.isNaN(a[k]) ? "NAN" : Double.isInfinite(a[k]) ? a[k] > 0 ? "INFINITY" : "-INFINITY" : n(a[k]));
        }
        return b.append('}').toString();
    }

    /** A color as ROOT knows it: its index when it is one of ROOT's, else TColor::GetColor. */
    static String color(Color c) {
        if (c == null) return "1";
        final int index = RootColors.index(c);
        final String base = index >= 0 && RootColors.defined(index) && RootColors.color(index).getRGB() == (c.getRGB() | 0xFF000000)
            ? Integer.toString(index) : String.format("TColor::GetColor(\"#%06x\")", c.getRGB() & 0xFFFFFF);
        return c.getAlpha() == 255 ? base : "TColor::GetColorTransparent(" + base + ", " + n(c.getAlpha() / 255.0) + ")";
    }
}
