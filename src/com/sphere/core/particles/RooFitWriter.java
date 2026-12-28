package com.sphere.core.particles;

import com.sphere.core.particles.SpectrumAtlas.Component;
import com.sphere.core.particles.SpectrumAtlas.Family;
import com.sphere.core.particles.SpectrumAtlas.Kind;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * The atlas as a RooFit model: a ROOT macro that builds it, fits a histogram with it (or a toy it draws from itself),
 * prints the result and draws it.
 *
 * <ul>
 *   <li>One yield per family; each component's yield is that times the catalog's ratio, times kappa per misidentified
 *       particle, times the share of the component inside the window.</li>
 *   <li>Peaks: a Gaussian or a Voigtian (natural width, resolution eps × the peak's own lever arm, the same eps for
 *       all), or for a state much wider than the resolution a relativistic Breit–Wigner whose width runs with the decay
 *       momentum, as in the atlas.</li>
 *   <li>Reflections and partly reconstructed decays: histogram templates, as the atlas generated them at the
 *       resolution of the fit (or the assumed one).</li>
 *   <li>The combinatorial background: (m − threshold)^a·exp(−b (m − threshold)/window).</li>
 * </ul>
 */
public final class RooFitWriter {

    private RooFitWriter() {
    }

    /** The macro's text. fit may be null: the model then starts from the atlas's assumptions, on the atlas's bins. */
    public static String macro(SpectrumAtlas a, SpectrumFit.Result fit) {
        final double[] e = fit != null ? fit.data.edges : a.edges();
        final int nb = e.length - 1;
        final double lo = e[0];
        final double hi = e[nb];
        final double eps = fit != null ? fit.eps : a.options().resolution;
        final double alpha = fit != null ? fit.alpha : 0;
        final double kappa = fit != null ? fit.kappa : 1;
        final String fn = "atlas_" + a.fileName();
        final boolean uniform = uniform(e);
        final StringBuilder b = new StringBuilder();
        b.append("// Atlas of the ").append(a.stateText()).append(" mass spectrum")
            .append(a.conjugateIncluded() ? ", with its charge conjugate" : "")
            .append(", written by Sphere (:root atlas) on ").append(LocalDate.now()).append(".\n");
        b.append("// One yield per family; inside a family the ratios are the catalog's fractions times the\n");
        b.append("// misidentification rates (kappa scales those). Peaks share one momentum resolution, eps.\n");
        b.append("// Reflections and partly reconstructed decays are templates Sphere generated at eps = ")
            .append(fmt(eps)).append(".\n//\n");
        b.append("//   root -l ").append(fn).append(".C                         a toy drawn from the model, fitted back\n");
        b.append("//   root -l '").append(fn).append(".C(\"data.root\", \"hmass\")'    your histogram, its axis in MeV\n");
        b.append("//   root -l '").append(fn).append(".C(\"data.root\", \"hmass\", 1000)'  its axis in GeV\n\n");
        for (String h : new String[]{"RooRealVar", "RooConstVar", "RooDataHist", "RooHistPdf", "RooGaussian",
            "RooVoigtian", "RooGenericPdf", "RooFormulaVar", "RooAddPdf", "RooArgList", "RooArgSet", "RooFitResult",
            "RooPlot", "TFile", "TH1D", "TCanvas"}) {
            b.append("#include \"").append(h).append(".h\"\n");
        }
        b.append("#include <cstdio>\n#include <vector>\n\nusing namespace RooFit;\n\n");
        b.append("void ").append(fn).append("(const char* file = nullptr, const char* name = nullptr, double unit = 1)\n{\n");
        b.append("   const int nb = ").append(nb).append(";\n");
        if (!uniform) {
            b.append("   const double edges[nb + 1] = {").append(list(e, 8)).append("};\n");
        }
        b.append("   RooRealVar m(\"m\", \"m(").append(rootText(a)).append(") [MeV]\", ").append(fmt(lo)).append(", ")
            .append(fmt(hi)).append(");\n");
        b.append("   m.setBins(nb);\n");
        b.append("   RooRealVar eps(\"eps\", \"momentum resolution #deltap/p\", ").append(fmt(eps)).append(", ")
            .append(fmt(0.1 * a.options().resolution)).append(", ").append(fmt(10 * a.options().resolution)).append(");\n");
        b.append("   RooRealVar alpha(\"alpha\", \"mass scale - 1\", ").append(fmt(alpha)).append(", -0.03, 0.03);\n");
        b.append("   RooRealVar kappa(\"kappa\", \"misidentification / assumed (").append(fmt(a.options().misid))
            .append(" for K<->pi)\", ").append(fmt(kappa)).append(", 0, 40);\n");
        if (!(fit != null ? fit.kappaFree : SpectrumFit.measuresKappa(a, e))) {
            b.append("   kappa.setConstant(true);   // no family here shows decays with fewer and with more particles\n")
                .append("                              // mistaken: nothing in this window measures it\n");
        }
        b.append("   RooArgList pdfs, yields;\n");
        b.append("   std::vector<TH1D*> templates;\n\n");
        int index = 0;
        final List<String> peakNames = new ArrayList<>();
        for (Family f : a.families()) {
            final String id = f.identifier();
            final double[] family = SpectrumAtlas.family(f, e, eps, alpha, kappa);
            if (SpectrumFit.sum(family) <= 0) {
                continue;
            }
            double start = 5000 / Math.max(1e-300, SpectrumFit.sum(family));
            if (fit != null) {
                final double y = fit.familyYield(f);
                if (!Double.isNaN(y)) {
                    start = y;
                }
            }
            b.append("   // ---- ").append(ascii(f.label)).append(": one yield, its decays whatever made them\n");
            final boolean absorbed = fit != null && fit.absorbedFamily(f);
            b.append("   RooRealVar N_").append(id).append("(\"N_").append(id).append("\", \"").append(ascii(f.label))
                .append(" decays\", ").append(fmt(absorbed ? 0 : start)).append(", 0, ")
                .append(fmt(Math.max(1e10, 100 * start))).append(");\n");
            if (absorbed) {
                b.append("   N_").append(id).append(".setConstant(true);   // its shape here is the background's: Sphere ")
                    .append("counted it in the background\n");
            }
            for (Component c : f.parts) {
                final double[] t = SpectrumAtlas.template(c, e, eps, alpha);
                final double share = SpectrumFit.sum(t);
                if (share <= 0) {
                    continue;
                }
                final String p = "pdf_" + id + "_" + (++index);
                b.append("   //   ").append(ascii(c.label)).append(" (").append(c.kind.word()).append(")\n");
                if (c.kind == Kind.PEAK) {
                    peak(b, c, p, eps);
                    peakNames.add(p);
                } else {
                    b.append("   TH1D* h_").append(index).append(" = new TH1D(\"h_").append(index).append("\", \"\", nb, ")
                        .append(uniform ? fmt(lo) + ", " + fmt(hi) : "edges").append(");\n");
                    b.append("   { const double v[nb] = {").append(list(normalized(t), 8))
                        .append("};\n     for (int i = 0; i < nb; ++i) h_").append(index)
                        .append("->SetBinContent(i + 1, v[i]); }\n");
                    b.append("   templates.push_back(h_").append(index).append(");\n");
                    b.append("   RooDataHist* d_").append(index).append(" = new RooDataHist(\"d_").append(index)
                        .append("\", \"\", RooArgList(m), h_").append(index).append(");\n");
                    b.append("   RooHistPdf* ").append(p).append(" = new RooHistPdf(\"").append(p).append("\", \"")
                        .append(ascii(c.label)).append("\", RooArgSet(m), *d_").append(index).append(", 1);\n");
                }
                final String w = fmt(c.weight * share);
                final String formula = c.misids > 0 ? "@0*" + w + "*pow(@1," + c.misids + ")" : "@0*" + w;
                b.append("   RooFormulaVar* n_").append(index).append(" = new RooFormulaVar(\"n_").append(index)
                    .append("\", \"").append(formula).append("\", RooArgList(N_").append(id)
                    .append(c.misids > 0 ? ", kappa" : "").append("));\n");
                b.append("   pdfs.add(*").append(p).append(");\n   yields.add(*n_").append(index).append(");\n");
            }
            b.append('\n');
        }
        final double t0 = a.threshold();
        final double window = hi - lo;
        b.append("   // ---- combinatorial background, from threshold (").append(fmt(t0)).append(" MeV)\n");
        b.append("   RooRealVar a(\"a\", \"background power\", ").append(fmt(fit != null ? fit.power : 1))
            .append(", 0, 8);\n");
        b.append("   RooRealVar b(\"b\", \"background slope\", ").append(fmt(fit != null ? fit.slope : 1))
            .append(", -20, 60);\n");
        b.append("   RooGenericPdf bkg(\"bkg\", \"(@0>").append(fmt(t0)).append(")*pow(TMath::Max(@0-")
            .append(fmt(t0)).append(",0.),@1)*exp(-@2*(@0-").append(fmt(t0)).append(")/").append(fmt(window))
            .append(")\", RooArgList(m, a, b));\n");
        final double nbStart = fit != null ? fit.background : 20000;
        b.append("   RooRealVar Nb(\"Nb\", \"combinatorial\", ").append(fmt(nbStart)).append(", 0, ")
            .append(fmt(Math.max(1e10, 100 * nbStart))).append(");\n");
        b.append("   pdfs.add(bkg);\n   yields.add(Nb);\n\n");
        b.append("   RooAddPdf model(\"model\", \"atlas of ").append(rootText(a)).append("\", pdfs, yields);\n\n");
        b.append("   RooDataHist* data = nullptr;\n");
        b.append("   if (file) {\n");
        b.append("      TFile f(file);\n");
        b.append("      TH1* h = name ? (TH1*) f.Get(name) : nullptr;\n");
        b.append("      if (!h) { printf(\"No histogram %s in %s\\n\", name ? name : \"(none named)\", file); return; }\n");
        b.append("      const int n = h->GetNbinsX();\n");
        b.append("      std::vector<double> x(n + 1);\n");
        b.append("      for (int i = 0; i <= n; ++i) x[i] = h->GetXaxis()->GetBinLowEdge(i + 1) * unit;\n");
        b.append("      TH1D* hs = new TH1D(\"data_MeV\", \"\", n, x.data());\n");
        b.append("      for (int i = 1; i <= n; ++i) { hs->SetBinContent(i, h->GetBinContent(i)); "
            + "hs->SetBinError(i, h->GetBinError(i)); }\n");
        b.append("      hs->SetDirectory(nullptr);\n");
        b.append("      data = new RooDataHist(\"data\", file, RooArgList(m), hs);\n");
        b.append("   } else {\n");
        b.append("      data = model.generateBinned(RooArgSet(m), Extended());\n");
        b.append("   }\n\n");
        b.append("   RooFitResult* r = model.fitTo(*data, Extended(true), Save(true), PrintLevel(-1));\n");
        b.append("   r->Print(\"v\");\n");
        b.append("   printf(\"momentum resolution %.3f %%, mass scale 1%+.1e, misidentification x %.2f\\n\",\n"
            + "          100 * eps.getVal(), alpha.getVal(), kappa.getVal());\n\n");
        b.append("   RooPlot* frame = m.frame(Title(\"").append(rootText(a)).append(" mass spectrum and its atlas\"));\n");
        b.append("   data->plotOn(frame);\n");
        b.append("   model.plotOn(frame, Components(\"bkg\"), LineStyle(kDashed), LineColor(kGray + 2));\n");
        if (!peakNames.isEmpty()) {
            b.append("   model.plotOn(frame, Components(\"").append(String.join(",", peakNames))
                .append("\"), LineStyle(kDotted), LineColor(kAzure + 2));\n");
        }
        b.append("   model.plotOn(frame, LineColor(kBlue + 1));\n");
        b.append("   TCanvas* c = new TCanvas(\"").append(fn).append("\", \"").append(rootText(a))
            .append("\", 1100, 700);\n");
        b.append("   frame->Draw();\n");
        b.append("   c->Update();\n");
        b.append("}\n");
        return b.toString();
    }

    /** A peak's pdf: Gaussian, Voigtian, or running-width Breit–Wigner for a state far wider than the resolution. */
    private static void peak(StringBuilder b, Component c, String p, double eps) {
        final Particle x = c.family.particle;
        final double scale = c.scale;
        final double width = DecayGenerator.wide(x) ? x.width : 0;
        final double sigma0 = c.scale * eps;
        b.append("   RooFormulaVar* mean_").append(p).append(" = new RooFormulaVar(\"mean_").append(p).append("\", \"")
            .append(fmt(x.mass)).append("*(1+@0)\", RooArgList(alpha));\n");
        double least = Double.MAX_VALUE;
        double most = 0;
        for (double v : c.groupScale) {
            least = Math.min(least, v);
            most = Math.max(most, v);
        }
        if (width <= 0.05 * sigma0 && most > 1.1 * least) {
            // The four resolution groups Sphere fits with, a quarter of the decays each.
            final StringBuilder list = new StringBuilder();
            for (int k = 0; k < c.groupScale.length; k++) {
                final String q = p + "_" + k;
                b.append("   RooFormulaVar* sigma_").append(q).append(" = new RooFormulaVar(\"sigma_").append(q)
                    .append("\", \"@0*").append(fmt(c.groupScale[k])).append("*(1+@1)\", RooArgList(eps, alpha));\n");
                b.append("   RooGaussian* ").append(q).append(" = new RooGaussian(\"").append(q).append("\", \"\", m, *mean_")
                    .append(p).append(", *sigma_").append(q).append(");\n");
                list.append(k > 0 ? ", " : "").append('*').append(q);
            }
            final StringBuilder quarters = new StringBuilder();
            for (int k = 0; k < c.groupScale.length - 1; k++) {
                final String q = "quarter_" + p + "_" + k;
                b.append("   RooConstVar* ").append(q).append(" = new RooConstVar(\"").append(q).append("\", \"\", ")
                    .append(fmt(1.0 / c.groupScale.length)).append(");\n");
                quarters.append(k > 0 ? ", " : "").append('*').append(q);
            }
            b.append("   RooAddPdf* ").append(p).append(" = new RooAddPdf(\"").append(p).append("\", \"").append(ascii(c.label))
                .append("\", RooArgList(").append(list).append("), RooArgList(").append(quarters).append("));\n");
            return;
        }
        b.append("   RooFormulaVar* sigma_").append(p).append(" = new RooFormulaVar(\"sigma_").append(p)
            .append("\", \"@0*").append(fmt(scale)).append("*(1+@1)\", RooArgList(eps, alpha));\n");
        if (width <= 0.05 * sigma0) {
            b.append("   RooGaussian* ").append(p).append(" = new RooGaussian(\"").append(p).append("\", \"")
                .append(ascii(c.label)).append("\", m, *mean_").append(p).append(", *sigma_").append(p).append(");\n");
            return;
        }
        if (width <= 5 * sigma0 || c.tree.kids.length != 2) {
            b.append("   RooConstVar* width_").append(p).append(" = new RooConstVar(\"width_").append(p).append("\", \"\", ")
                .append(fmt(width)).append(");\n");
            b.append("   RooVoigtian* ").append(p).append(" = new RooVoigtian(\"").append(p).append("\", \"")
                .append(ascii(c.label)).append("\", m, *mean_").append(p).append(", *width_").append(p)
                .append(", *sigma_").append(p).append(");\n");
            return;
        }
        // m·Γ(m) / ((m² − M²)² + M²Γ(m)²), Γ(m) = Γ (q/q₀)^(2L+1) (M/m) B_L(q)²/B_L(q₀)².
        final DecayGenerator g = new DecayGenerator(1);
        final int l = g.orbital(c.tree);
        final double m1 = c.tree.kids[0].particle.mass;
        final double m2 = c.tree.kids[1].particle.mass;
        final double q0 = Kinematics.pStar(x.mass, m1, m2);
        final String q = "(sqrt(TMath::Max((@0*@0-" + fmt((m1 + m2) * (m1 + m2)) + ")*(@0*@0-"
            + fmt((m1 - m2) * (m1 - m2)) + "),0.))/(2*@0))";
        final String bq = barrier(l, q);
        final String bq0 = fmt(DecayGenerator.barrier(l, q0));
        final String big = "(" + fmt(x.mass) + "*(1+@1))";
        final String gamma = "(" + fmt(x.width) + "*pow(" + q + "/" + fmt(q0) + "," + (2 * l + 1) + ")*" + big
            + "/@0*" + bq + "/" + bq0 + ")";
        b.append("   RooGenericPdf* ").append(p).append(" = new RooGenericPdf(\"").append(p).append("\", \"")
            .append("(@0>").append(fmt(m1 + m2)).append(")*@0*").append(gamma).append("/(pow(@0*@0-").append(big)
            .append("*").append(big).append(",2)+").append(big).append("*").append(big).append("*pow(").append(gamma)
            .append(",2))\", RooArgList(m, alpha));\n");
    }

    private static String barrier(int l, String q) {
        final String z = "pow(" + q + "*" + fmt(DecayGenerator.RADIUS) + ",2)";
        return switch (l) {
            case 0 -> "1";
            case 1 -> "(1/(1+" + z + "))";
            case 2 -> "(1/(" + z + "*" + z + "+3*" + z + "+9))";
            default -> "(1/(pow(" + z + ",3)+6*" + z + "*" + z + "+45*" + z + "+225))";
        };
    }

    private static boolean uniform(double[] e) {
        final double d = (e[e.length - 1] - e[0]) / (e.length - 1);
        for (int i = 1; i < e.length; i++) {
            if (Math.abs(e[i] - e[i - 1] - d) > 1e-6 * Math.abs(d)) {
                return false;
            }
        }
        return true;
    }

    private static double[] normalized(double[] t) {
        final double s = SpectrumFit.sum(t);
        final double[] out = new double[t.length];
        for (int i = 0; i < t.length; i++) {
            out[i] = s > 0 ? t[i] / s : 0;
        }
        return out;
    }

    private static String list(double[] v, int perLine) {
        final StringBuilder b = new StringBuilder();
        for (int i = 0; i < v.length; i++) {
            if (i > 0) {
                b.append(i % perLine == 0 ? ",\n      " : ", ");
            }
            b.append(fmt(v[i]));
        }
        return b.toString();
    }

    static String fmt(double v) {
        if (v == 0) {
            return "0";
        }
        return String.format(Locale.ROOT, "%.8g", v).replaceAll("(\\.\\d*?)0+(e|$)", "$1$2").replace(".e", "e")
            .replaceAll("\\.$", "");
    }

    /** The final state in ROOT's TLatex: "K^{-}#pi^{+}". */
    static String rootText(SpectrumAtlas a) {
        final StringBuilder b = new StringBuilder();
        for (Particle p : a.finalState()) {
            b.append(latex(p.name));
        }
        return b.toString();
    }

    private static String latex(String name) {
        String s = name;
        String charge = "";
        if (s.endsWith("+") || s.endsWith("-") || s.endsWith("0")) {
            charge = s.substring(s.length() - 1);
            s = s.substring(0, s.length() - 1);
        }
        final boolean bar = s.endsWith("bar");
        if (bar) {
            s = s.substring(0, s.length() - 3);
        }
        s = switch (s) {
            case "pi" -> "#pi";
            case "mu" -> "#mu";
            case "eta" -> "#eta";
            case "gamma" -> "#gamma";
            case "Lambda" -> "#Lambda";
            case "Sigma" -> "#Sigma";
            case "Xi" -> "#Xi";
            case "Omega" -> "#Omega";
            case "phi" -> "#phi";
            case "J/psi" -> "J/#psi";
            case "K_S" -> "K^{0}_{S}";
            default -> s;
        };
        if (bar) {
            s = "#bar{" + s + "}";
        }
        return charge.isEmpty() || s.startsWith("K^{0}") ? s : s + "^{" + charge + "}";
    }

    /** Text for a C++ string or comment: the Greek and the superscripts spelled out. */
    static String ascii(String s) {
        final StringBuilder b = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            final char ch = s.charAt(i);
            final String r = switch (ch) {
                case '⁺' -> "+";
                case '⁻' -> "-";
                case '⁰' -> "0";
                case '¹' -> "1";
                case '²' -> "2";
                case '³' -> "3";
                case 'π' -> "pi";
                case 'μ' -> "mu";
                case 'ν' -> "nu";
                case 'γ' -> "gamma";
                case 'η' -> "eta";
                case 'ρ' -> "rho";
                case 'ω' -> "omega";
                case 'φ' -> "phi";
                case 'ψ' -> "psi";
                case 'χ' -> "chi";
                case 'τ' -> "tau";
                case 'Λ' -> "Lambda";
                case 'Σ' -> "Sigma";
                case 'Ξ' -> "Xi";
                case 'Ω' -> "Omega";
                case 'Δ' -> "Delta";
                case 'Υ' -> "Upsilon";
                case '→' -> "->";
                case '↔' -> "<->";
                case '\u0304' -> "bar";
                case 'ₑ' -> "e";
                case 'ₛ', 'ₗ' -> "";
                case '"' -> "'";
                case '\\' -> "/";
                default -> ch < 128 ? String.valueOf(ch) : "?";
            };
            b.append(r);
        }
        return b.toString();
    }
}
