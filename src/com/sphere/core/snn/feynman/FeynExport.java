package com.sphere.core.snn.feynman;

import com.sphere.core.snn.feynman.FeynDiagram.Line;
import com.sphere.core.snn.feynman.FeynDiagram.Style;
import com.sphere.core.snn.feynman.FeynDiagram.Vertex;

import javax.imageio.ImageIO;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.zip.Deflater;

/**
 * Diagrams written out: as PDF (one page per diagram, or a contact sheet of them all on A4 pages, as MadGraph's
 * matrix.ps), SVG, PNG, TikZ-Feynman (LaTeX) and .feyn text. The PDF and the SVG are vectors written here, with no
 * library: the lines as paths, the labels in the PDF's standard fonts (Times, and Symbol for Greek letters).
 */
public final class FeynExport {

    private FeynExport() {
    }

    /** Points per unit of a diagram: 1.6 cm. */
    public static final double PT = 72 / 2.54 * 1.6;

    /** Writes diagrams in the format the file's extension names (pdf, svg, png, tex, feyn). */
    public static void write(Path file, List<FeynDiagram> diagrams, FeynGeometry.Options o) throws IOException {
        final String name = file.getFileName().toString().toLowerCase(Locale.ROOT);
        final Path parent = file.toAbsolutePath().getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        if (name.endsWith(".pdf")) {
            Files.write(file, pdf(diagrams, o, false));
        } else if (name.endsWith(".svg")) {
            Files.writeString(file, svg(diagrams.get(0), o), StandardCharsets.UTF_8);
        } else if (name.endsWith(".png")) {
            ImageIO.write(FeynPainter.image(FeynGeometry.of(diagrams.get(0), o), 220, false), "png", file.toFile());
        } else if (name.endsWith(".tex") || name.endsWith(".tikz")) {
            Files.writeString(file, tikzDocument(diagrams, o), StandardCharsets.UTF_8);
        } else {
            Files.writeString(file, FeynDiagram.toText(diagrams), StandardCharsets.UTF_8);
        }
    }

    // ------------------------------------------------------------------------------------------------------------------
    // PDF
    // ------------------------------------------------------------------------------------------------------------------

    /** The diagrams as a PDF: a page for each (sheet false), or several to an A4 page with their descriptions. */
    public static byte[] pdf(List<FeynDiagram> diagrams, FeynGeometry.Options o, boolean sheet) {
        final Pdf pdf = new Pdf();
        if (!sheet) {
            for (FeynDiagram d : diagrams) {
                final FeynGeometry g = FeynGeometry.of(d, o);
                final double[] b = g.bounds();
                final double margin = 18;
                final double w = (b[2] - b[0]) * PT + 2 * margin;
                final double h = (b[3] - b[1]) * PT + 2 * margin;
                final StringBuilder c = new StringBuilder();
                draw(c, g, PT, margin - b[0] * PT, margin - b[1] * PT);
                pdf.page(w, h, c.toString());
            }
        } else {
            final double pw = 595.28;
            final double ph = 841.89;
            final int cols = 3;
            final int rows = 4;
            final double top = 70;
            final double cellW = (pw - 60) / cols;
            final double cellH = (ph - top - 40) / rows;
            final int perPage = cols * rows;
            final int pages = Math.max(1, (diagrams.size() + perPage - 1) / perPage);
            for (int pg = 0; pg < pages; pg++) {
                final StringBuilder c = new StringBuilder();
                final String head = diagrams.isEmpty() ? "Feynman diagrams" : headline(diagrams);
                plainText(c, head, 30, ph - 40, 15, true);
                plainText(c, "Sphere Feynman Studio  ·  " + diagrams.size() + " diagram" + (diagrams.size() == 1 ? "" : "s")
                    + "  ·  page " + (pg + 1) + " of " + pages, 30, ph - 56, 9, false);
                for (int k = 0; k < perPage; k++) {
                    final int idx = pg * perPage + k;
                    if (idx >= diagrams.size()) {
                        break;
                    }
                    final FeynDiagram d = diagrams.get(idx);
                    final int col = k % cols;
                    final int row = k / cols;
                    final double x0 = 30 + col * cellW;
                    final double y0 = ph - top - (row + 1) * cellH;
                    c.append("0.8 0.82 0.86 RG 0.5 w [] 0 d ").append(f(x0 + 4)).append(' ').append(f(y0 + 4)).append(' ')
                        .append(f(cellW - 8)).append(' ').append(f(cellH - 8)).append(" re S\n");
                    final FeynGeometry g = FeynGeometry.of(d, o);
                    final double[] b = g.bounds();
                    final double availW = cellW - 24;
                    final double availH = cellH - 58;
                    final double scale = Math.min(PT, Math.min(availW / Math.max(0.1, b[2] - b[0]), availH / Math.max(0.1, b[3] - b[1])));
                    final double ox = x0 + (cellW - (b[2] - b[0]) * scale) / 2 - b[0] * scale;
                    final double oy = y0 + 40 + (availH - (b[3] - b[1]) * scale) / 2 - b[1] * scale;
                    draw(c, g, scale, ox, oy);
                    final String n = d.info.getOrDefault("number", Integer.toString(idx + 1));
                    plainText(c, "diagram " + n + "   " + d.info.getOrDefault("orders", ""), x0 + 10, y0 + 26, 8.5, true);
                    plainText(c, clip(d.info.getOrDefault("channels", d.note), 52), x0 + 10, y0 + 14, 7.5, false);
                }
                pdf.page(pw, ph, c.toString());
            }
        }
        return pdf.bytes(diagrams.isEmpty() ? "Feynman diagrams" : headline(diagrams));
    }

    private static String headline(List<FeynDiagram> diagrams) {
        final FeynDiagram d = diagrams.get(0);
        final String p = !d.process.isBlank() ? d.process : d.title;
        final boolean same = diagrams.stream().allMatch(x -> x.process.equals(d.process));
        return same ? p : p + "  and others";
    }

    private static String clip(String s, int n) {
        return s == null ? "" : s.length() <= n ? s : s.substring(0, n - 1) + "…";
    }

    /** A geometry as PDF operators, one unit 'scale' points, the diagram's (0, 0) at (ox, oy). */
    private static void draw(StringBuilder c, FeynGeometry g, double scale, double ox, double oy) {
        c.append("1 J 1 j\n");
        for (Object it : g.items) {
            switch (it) {
                case FeynGeometry.Stroke s -> {
                    c.append(rgb(s.rgb())).append(" RG ").append(f(s.width() * scale)).append(" w ");
                    if (s.dash() != null) {
                        c.append('[').append(f(Math.max(0.01, s.dash()[0] * scale))).append(' ').append(f(s.dash()[1] * scale)).append("] 0 d ");
                    } else {
                        c.append("[] 0 d ");
                    }
                    path(c, s.xy(), scale, ox, oy);
                    c.append("S\n");
                }
                case FeynGeometry.Fill fl -> {
                    c.append(rgb(fl.rgb())).append(" rg ");
                    path(c, fl.xy(), scale, ox, oy);
                    c.append("h f\n");
                }
                case FeynGeometry.Text t -> text(c, t, scale, ox, oy);
                default -> {
                }
            }
        }
    }

    private static void path(StringBuilder c, double[] xy, double scale, double ox, double oy) {
        for (int i = 0; i + 1 < xy.length; i += 2) {
            c.append(f(ox + xy[i] * scale)).append(' ').append(f(oy + xy[i + 1] * scale)).append(i == 0 ? " m " : " l ");
        }
    }

    private static void text(StringBuilder c, FeynGeometry.Text t, double scale, double ox, double oy) {
        final FeynMarkup.Layout lay = FeynGeometry.layout(t);
        final double[] base = FeynGeometry.baseline(t, lay);
        c.append(rgb(t.rgb())).append(" rg\n");
        for (FeynMarkup.Piece p : lay.pieces()) {
            double x = ox + (base[0] + p.x()) * scale;
            final double y = oy + (base[1] + p.y()) * scale;
            final double size = p.size() * scale;
            // characters each in the font that has them
            final StringBuilder run = new StringBuilder();
            String runFont = null;
            for (char ch : p.text().toCharArray()) {
                final String[] fc = pdfChar(ch, p.kind(), p.upright() || t.plain());
                if (runFont != null && !runFont.equals(fc[0])) {
                    c.append("BT /").append(runFont).append(' ').append(f(size)).append(" Tf 1 0 0 1 ").append(f(x)).append(' ')
                        .append(f(y)).append(" Tm (").append(run).append(") Tj ET\n");
                    x += FeynMarkup.TIMES.width(plainOf(run.toString(), runFont), p.kind(), p.upright(), size);
                    run.setLength(0);
                }
                runFont = fc[0];
                run.append(fc[1]);
            }
            if (runFont != null && !run.isEmpty()) {
                c.append("BT /").append(runFont).append(' ').append(f(size)).append(" Tf 1 0 0 1 ").append(f(x)).append(' ')
                    .append(f(y)).append(" Tm (").append(run).append(") Tj ET\n");
            }
        }
        for (FeynMarkup.Mark m : lay.marks()) {
            final double y = oy + (base[1] + m.y()) * scale;
            final double x0 = ox + (base[0] + m.x0()) * scale;
            final double x1 = ox + (base[0] + m.x1()) * scale;
            c.append(rgb(t.rgb())).append(" RG ").append(f(Math.max(0.4, 0.055 * m.size() * scale))).append(" w [] 0 d ");
            switch (m.type()) {
                case "tilde" -> {
                    for (int i = 0; i <= 12; i++) {
                        final double x = x0 + (x1 - x0) * i / 12;
                        final double yy = y + Math.sin(2 * Math.PI * i / 12) * 0.06 * m.size() * scale;
                        c.append(f(x)).append(' ').append(f(yy)).append(i == 0 ? " m " : " l ");
                    }
                    c.append("S\n");
                }
                case "hat" -> {
                    final double h = 0.12 * m.size() * scale;
                    c.append(f(x0)).append(' ').append(f(y - 0.2 * h)).append(" m ").append(f((x0 + x1) / 2)).append(' ').append(f(y + h))
                        .append(" l ").append(f(x1)).append(' ').append(f(y - 0.2 * h)).append(" l S\n");
                }
                default -> c.append(f(x0)).append(' ').append(f(y)).append(" m ").append(f(x1)).append(' ').append(f(y)).append(" l S\n");
            }
        }
    }

    /** The text a run of PDF characters stands for, to measure it. */
    private static String plainOf(String escaped, String font) {
        final String s = escaped.replace("\\(", "(").replace("\\)", ")").replace("\\\\", "\\").replaceAll("\\\\\\d{3}", "o");
        return "SY".equals(font) ? "m".repeat(Math.max(1, s.length())) : s;
    }

    private static final java.awt.Font ARIAL = new java.awt.Font("Arial", java.awt.Font.PLAIN, 100);
    private static final java.awt.Font ARIAL_BOLD = new java.awt.Font("Arial", java.awt.Font.BOLD, 100);
    private static final java.awt.font.FontRenderContext FRC = new java.awt.font.FontRenderContext(null, true, true);

    /** A caption in Helvetica, its Greek letters and symbols in Symbol. */
    private static void plainText(StringBuilder c, String s, double x, double y, double size, boolean bold) {
        c.append("0.15 0.17 0.2 rg\n");
        int i = 0;
        double at = x;
        while (i < s.length()) {
            final boolean sym = SYMBOL.containsKey(s.charAt(i)) && s.charAt(i) != '−';
            int e = i + 1;
            while (e < s.length() && (SYMBOL.containsKey(s.charAt(e)) && s.charAt(e) != '−') == sym) {
                e++;
            }
            final String part = s.substring(i, e);
            final StringBuilder run = new StringBuilder();
            for (char ch : part.toCharArray()) {
                run.append(sym ? esc(SYMBOL.get(ch)) : winAnsi(ch));
            }
            c.append("BT /").append(sym ? "SY" : bold ? "HB" : "HV").append(' ').append(f(size)).append(" Tf 1 0 0 1 ").append(f(at))
                .append(' ').append(f(y)).append(" Tm (").append(run).append(") Tj ET\n");
            final String measured = sym ? "o".repeat(part.length()) : part.replaceAll("[^\\x20-\\xFF]", "?");
            at += (bold ? ARIAL_BOLD : ARIAL).getStringBounds(measured, FRC).getWidth() * size / 100.0;
            i = e;
        }
    }

    /** The font (TI Times-Italic, TR Times-Roman, SY Symbol) and the PDF string text of a character. */
    private static String[] pdfChar(char ch, FeynMarkup.Kind kind, boolean upright) {
        final Character sym = SYMBOL.get(ch);
        if (sym != null && (kind == FeynMarkup.Kind.GREEK || kind == FeynMarkup.Kind.SYMBOL || ch == '−')) {
            return new String[]{"SY", esc(sym)};
        }
        if (ch == 'ℓ') {
            return new String[]{"TI", "l"};
        }
        if (kind == FeynMarkup.Kind.LETTER && !upright) {
            return new String[]{"TI", winAnsi(ch)};
        }
        return new String[]{"TR", winAnsi(ch)};
    }

    private static final Map<Character, Character> SYMBOL = new HashMap<>();

    static {
        final String greek = "αβχδεφγηιϕκλμνοπθρστυϖωξψζΑΒΧΔΕΦΓΗΙΚΛΜΝΟΠΘΡΣΤΥΩΞΨΖϑ";
        final String codes = "abcdefghijklmnopqrstuvwxyzABCDEFGHIKLMNOPQRSTUWXYZJ";
        for (int i = 0; i < Math.min(greek.length(), codes.length()); i++) {
            SYMBOL.put(greek.charAt(i), codes.charAt(i));
        }
        SYMBOL.put('ς', 'V');
        SYMBOL.put('−', '-');
        SYMBOL.put('→', (char) 0xAE);
        SYMBOL.put('←', (char) 0xAC);
        SYMBOL.put('±', (char) 0xB1);
        SYMBOL.put('′', (char) 0xA2);
        SYMBOL.put('∞', (char) 0xA5);
        SYMBOL.put('×', (char) 0xB4);
        SYMBOL.put('·', (char) 0xD7);
        SYMBOL.put('∗', '*');
        SYMBOL.put('⋆', '*');
        SYMBOL.put('∂', (char) 0xB6);
        SYMBOL.put('≤', (char) 0xA3);
        SYMBOL.put('≥', (char) 0xB3);
        SYMBOL.put('≈', (char) 0xBB);
        SYMBOL.put('∼', '~');
        SYMBOL.put('⊗', (char) 0xC4);
        SYMBOL.put('⊕', (char) 0xC5);
        SYMBOL.put('≠', (char) 0xB9);
    }

    private static String winAnsi(char ch) {
        if (ch == '−') {
            return "-";
        }
        if (ch < 0x80) {
            return esc(ch);
        }
        final byte[] b = String.valueOf(ch).getBytes(java.nio.charset.Charset.forName("windows-1252"));
        if (b.length == 1 && b[0] != '?') {
            return esc((char) (b[0] & 0xFF));
        }
        return "?";
    }

    private static String esc(char c) {
        if (c == '(' || c == ')' || c == '\\') {
            return "\\" + c;
        }
        if (c < 32 || c > 126) {
            return String.format(Locale.ROOT, "\\%03o", (int) c & 0xFF);
        }
        return String.valueOf(c);
    }

    private static String rgb(int rgb) {
        return f(((rgb >> 16) & 0xFF) / 255.0) + " " + f(((rgb >> 8) & 0xFF) / 255.0) + " " + f((rgb & 0xFF) / 255.0);
    }

    static String f(double v) {
        if (Math.abs(v) < 0.0005) {
            return "0";
        }
        String s = String.format(Locale.ROOT, "%.3f", v);
        s = s.replaceAll("0+$", "");
        return s.endsWith(".") ? s.substring(0, s.length() - 1) : s;
    }

    /** A PDF written by hand: a catalog, its pages, the five standard fonts used, the content streams compressed. */
    private static final class Pdf {
        private final List<double[]> sizes = new ArrayList<>();
        private final List<String> contents = new ArrayList<>();

        void page(double w, double h, String content) {
            sizes.add(new double[]{w, h});
            contents.add(content);
        }

        byte[] bytes(String title) {
            final ByteArrayOutputStream out = new ByteArrayOutputStream();
            final List<Integer> offsets = new ArrayList<>();
            write(out, "%PDF-1.4\n%\u00E2\u00E3\u00CF\u00D3\n");
            final int n = contents.size();
            // 1 catalog, 2 pages, 3..7 fonts, 8 info, then a page and its content for each
            final int first = 9;
            obj(out, offsets, 1, "<< /Type /Catalog /Pages 2 0 R >>");
            final StringBuilder kids = new StringBuilder();
            for (int i = 0; i < n; i++) {
                kids.append(first + 2 * i).append(" 0 R ");
            }
            obj(out, offsets, 2, "<< /Type /Pages /Kids [" + kids.toString().trim() + "] /Count " + n + " >>");
            obj(out, offsets, 3, "<< /Type /Font /Subtype /Type1 /BaseFont /Times-Italic /Encoding /WinAnsiEncoding >>");
            obj(out, offsets, 4, "<< /Type /Font /Subtype /Type1 /BaseFont /Times-Roman /Encoding /WinAnsiEncoding >>");
            obj(out, offsets, 5, "<< /Type /Font /Subtype /Type1 /BaseFont /Symbol >>");
            obj(out, offsets, 6, "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica /Encoding /WinAnsiEncoding >>");
            obj(out, offsets, 7, "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica-Bold /Encoding /WinAnsiEncoding >>");
            final String date = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMddHHmmss"));
            final StringBuilder t = new StringBuilder();
            for (char ch : title.toCharArray()) {
                t.append(winAnsi(ch));
            }
            obj(out, offsets, 8, "<< /Title (" + t + ") /Producer (Sphere Feynman Studio) /Creator (Sphere) /CreationDate (D:" + date + ") >>");
            for (int i = 0; i < n; i++) {
                final int pageObj = first + 2 * i;
                final double[] s = sizes.get(i);
                obj(out, offsets, pageObj, "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 " + f(s[0]) + " " + f(s[1]) + "] "
                    + "/Resources << /Font << /TI 3 0 R /TR 4 0 R /SY 5 0 R /HV 6 0 R /HB 7 0 R >> >> /Contents " + (pageObj + 1) + " 0 R >>");
                final byte[] raw = contents.get(i).getBytes(StandardCharsets.ISO_8859_1);
                final byte[] z = deflate(raw);
                while (offsets.size() < pageObj + 2) {
                    offsets.add(0);
                }
                offsets.set(pageObj + 1, out.size());
                write(out, (pageObj + 1) + " 0 obj\n<< /Length " + z.length + " /Filter /FlateDecode >>\nstream\n");
                out.writeBytes(z);
                write(out, "\nendstream\nendobj\n");
            }
            final int xref = out.size();
            final int count = first + 2 * n;
            write(out, "xref\n0 " + count + "\n0000000000 65535 f \n");
            for (int i = 1; i < count; i++) {
                write(out, String.format(Locale.ROOT, "%010d 00000 n \n", offsets.get(i)));
            }
            write(out, "trailer\n<< /Size " + count + " /Root 1 0 R /Info 8 0 R >>\nstartxref\n" + xref + "\n%%EOF\n");
            return out.toByteArray();
        }

        private static void obj(ByteArrayOutputStream out, List<Integer> offsets, int id, String body) {
            while (offsets.size() < id + 2) {
                offsets.add(0);
            }
            offsets.set(id, out.size());
            write(out, id + " 0 obj\n" + body + "\nendobj\n");
        }

        private static void write(ByteArrayOutputStream out, String s) {
            out.writeBytes(s.getBytes(StandardCharsets.ISO_8859_1));
        }

        private static byte[] deflate(byte[] raw) {
            final ByteArrayOutputStream b = new ByteArrayOutputStream();
            final byte[] buf = new byte[8192];
            try (Deflater z = new Deflater(Deflater.BEST_COMPRESSION)) {
                z.setInput(raw);
                z.finish();
                while (!z.finished()) {
                    final int k = z.deflate(buf);
                    b.write(buf, 0, k);
                }
            }
            return b.toByteArray();
        }
    }

    // ------------------------------------------------------------------------------------------------------------------
    // SVG
    // ------------------------------------------------------------------------------------------------------------------

    public static String svg(FeynDiagram d, FeynGeometry.Options o) {
        final FeynGeometry g = FeynGeometry.of(d, o);
        final double[] b = g.bounds();
        final double s = PT * 1.25;          // in CSS pixels: 96 per inch
        final double m = 20;
        final double w = (b[2] - b[0]) * s + 2 * m;
        final double h = (b[3] - b[1]) * s + 2 * m;
        final StringBuilder x = new StringBuilder();
        x.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n");
        x.append("<!-- ").append(xml(d.title)).append(" (Sphere Feynman Studio) -->\n");
        x.append("<svg xmlns=\"http://www.w3.org/2000/svg\" width=\"").append(f(w)).append("\" height=\"").append(f(h))
            .append("\" viewBox=\"0 0 ").append(f(w)).append(' ').append(f(h)).append("\">\n");
        x.append("<rect width=\"100%\" height=\"100%\" fill=\"white\"/>\n");
        final double ox = m - b[0] * s;
        final double oy = m + b[3] * s;
        for (Object it : g.items) {
            switch (it) {
                case FeynGeometry.Stroke st -> {
                    x.append("<path d=\"").append(svgPath(st.xy(), s, ox, oy, false)).append("\" fill=\"none\" stroke=\"").append(hex(st.rgb()))
                        .append("\" stroke-width=\"").append(f(st.width() * s)).append("\" stroke-linecap=\"round\" stroke-linejoin=\"round\"");
                    if (st.dash() != null) {
                        x.append(" stroke-dasharray=\"").append(f(Math.max(0.01, st.dash()[0] * s))).append(' ').append(f(st.dash()[1] * s)).append('"');
                    }
                    x.append("/>\n");
                }
                case FeynGeometry.Fill fl -> x.append("<path d=\"").append(svgPath(fl.xy(), s, ox, oy, true)).append("\" fill=\"")
                    .append(hex(fl.rgb())).append("\"/>\n");
                case FeynGeometry.Text t -> {
                    final FeynMarkup.Layout lay = FeynGeometry.layout(t);
                    final double[] base = FeynGeometry.baseline(t, lay);
                    for (FeynMarkup.Piece p : lay.pieces()) {
                        final boolean italic = p.kind() == FeynMarkup.Kind.LETTER && !p.upright() && !t.plain()
                            || p.kind() == FeynMarkup.Kind.GREEK && !p.text().isEmpty() && Character.isLowerCase(p.text().charAt(0));
                        x.append("<text x=\"").append(f(ox + (base[0] + p.x()) * s)).append("\" y=\"").append(f(oy - (base[1] + p.y()) * s))
                            .append("\" font-family=\"").append(t.plain() ? "Helvetica, Arial, sans-serif" : "'Times New Roman', Times, serif")
                            .append("\" font-size=\"").append(f(p.size() * s)).append('"').append(italic ? " font-style=\"italic\"" : "")
                            .append(" fill=\"").append(hex(t.rgb())).append("\">").append(xml(p.text())).append("</text>\n");
                    }
                    for (FeynMarkup.Mark mk : lay.marks()) {
                        final double y = oy - (base[1] + mk.y()) * s;
                        x.append("<line x1=\"").append(f(ox + (base[0] + mk.x0()) * s)).append("\" y1=\"").append(f(y)).append("\" x2=\"")
                            .append(f(ox + (base[0] + mk.x1()) * s)).append("\" y2=\"").append(f(y)).append("\" stroke=\"").append(hex(t.rgb()))
                            .append("\" stroke-width=\"").append(f(Math.max(0.5, 0.055 * mk.size() * s))).append("\" stroke-linecap=\"round\"/>\n");
                    }
                }
                default -> {
                }
            }
        }
        x.append("</svg>\n");
        return x.toString();
    }

    private static String svgPath(double[] xy, double s, double ox, double oy, boolean close) {
        final StringBuilder b = new StringBuilder();
        for (int i = 0; i + 1 < xy.length; i += 2) {
            b.append(i == 0 ? 'M' : 'L').append(f(ox + xy[i] * s)).append(' ').append(f(oy - xy[i + 1] * s));
        }
        if (close) {
            b.append('Z');
        }
        return b.toString();
    }

    private static String hex(int rgb) {
        return String.format(Locale.ROOT, "#%06x", rgb & 0xFFFFFF);
    }

    static String xml(String s) {
        return s == null ? "" : s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
    }

    // ------------------------------------------------------------------------------------------------------------------
    // TikZ-Feynman
    // ------------------------------------------------------------------------------------------------------------------

    /** A standalone LaTeX document drawing the diagrams with TikZ-Feynman (pdflatex or lualatex), a page each. */
    public static String tikzDocument(List<FeynDiagram> diagrams, FeynGeometry.Options o) {
        final StringBuilder b = new StringBuilder();
        b.append("% Feynman diagrams written by Sphere Feynman Studio\n");
        b.append("% Build: lualatex this.tex  (or pdflatex: positions are given, no automatic layout is needed)\n");
        b.append("\\documentclass[tikz,border=6pt]{standalone}\n\\usepackage[compat=1.1.0]{tikz-feynman}\n\\begin{document}\n");
        for (FeynDiagram d : diagrams) {
            b.append(tikz(d, o)).append('\n');
        }
        b.append("\\end{document}\n");
        return b.toString();
    }

    /** One diagram as a tikzpicture, its vertices where the studio has them. */
    public static String tikz(FeynDiagram d, FeynGeometry.Options o) {
        final FeynGeometry g = FeynGeometry.of(d, o);
        final StringBuilder b = new StringBuilder();
        if (!d.title.isBlank()) {
            b.append("% ").append(d.title.replace('\n', ' ')).append('\n');
        }
        if (!d.note.isBlank()) {
            b.append("% ").append(d.note.replace('\n', ' ')).append('\n');
        }
        b.append("\\begin{tikzpicture}[x=1.6cm, y=1.6cm]\n\\begin{feynman}\n");
        for (Vertex v : d.vertices) {
            final List<String> opts = new ArrayList<>();
            switch (v.marker) {
                case "dot" -> opts.add("dot");
                case "blob" -> opts.add("blob");
                case "cross" -> opts.add("crossed dot");
                case "empty" -> opts.add("empty dot");
                case "square" -> opts.add("square dot");
                default -> {
                }
            }
            if (!FeynMarkup.blank(v.label)) {
                final double ang = labelAngle(d, v);
                opts.add("label={" + Math.round(ang) + ":\\(" + FeynMarkup.toTex(v.label) + "\\)}");
            }
            b.append("  \\vertex ").append(opts.isEmpty() ? "" : "[" + String.join(", ", opts) + "] ").append('(').append(tid(v.id))
                .append(") at (").append(f(v.x)).append(", ").append(f(v.y)).append(");\n");
        }
        b.append("  \\diagram* {\n");
        for (int i = 0; i < d.lines.size(); i++) {
            final Line l = d.lines.get(i);
            final List<String> opts = new ArrayList<>();
            opts.add(tikzStyle(l));
            if (l.color != 0) {
                opts.add(String.format(Locale.ROOT, "color={rgb,255:red,%d;green,%d;blue,%d}", (l.color >> 16) & 0xFF, (l.color >> 8) & 0xFF,
                    l.color & 0xFF));
            }
            if (l.loop()) {
                opts.add("out=" + Math.round(l.loopAngle + 50) + ", in=" + Math.round(l.loopAngle - 50) + ", loop, min distance="
                    + f(2.2 * (l.bend > 0.05 ? l.bend : 0.42) * 1.6) + "cm");
            } else if (Math.abs(l.bend) > 1e-6) {
                final double ang = Math.toDegrees(2 * Math.atan(2 * Math.abs(l.bend)));
                opts.add((l.bend > 0 ? "bend left=" : "bend right=") + Math.round(ang));
            }
            final int side = g.sides.getOrDefault(l.id, 1);
            if (o.labels() && !FeynMarkup.blank(l.label)) {
                opts.add((side > 0 ? "edge label=" : "edge label'=") + "\\(" + FeynMarkup.toTex(l.label) + "\\)");
            }
            if (o.momenta() && !FeynMarkup.blank(l.momentum) && !l.loop()) {
                final String key = (l.momentumDir < 0 ? "reversed momentum" : "momentum") + (side > 0 ? "'" : "");
                opts.add(key + "=\\(" + FeynMarkup.toTex(l.momentum) + "\\)");
            }
            b.append("    (").append(tid(l.from)).append(") -- [").append(String.join(", ", opts)).append("] (").append(tid(l.to)).append(')')
                .append(i + 1 < d.lines.size() ? ",\n" : ",\n");
        }
        b.append("  };\n\\end{feynman}\n\\end{tikzpicture}\n");
        return b.toString();
    }

    private static String tid(String id) {
        return id.replaceAll("[^A-Za-z0-9]", "");
    }

    static String tikzStyle(Line l) {
        final int a = l.arrow;
        return switch (l.style) {
            case FERMION -> a > 0 ? "fermion" : a < 0 ? "anti fermion" : "plain";
            case PHOTON -> "photon";
            case BOSON -> a > 0 ? "charged boson" : a < 0 ? "anti charged boson" : "boson";
            case GLUON -> "gluon";
            case SCALAR, CHARGED_SCALAR -> a > 0 ? "charged scalar" : a < 0 ? "anti charged scalar" : "scalar";
            case GHOST -> a > 0 ? "charged ghost" : a < 0 ? "anti charged ghost" : "ghost";
            case MAJORANA -> "majorana";
            case DOUBLE -> a > 0 ? "fermion, double, double distance=1.5pt" : a < 0 ? "anti fermion, double, double distance=1.5pt"
                : "plain, double, double distance=1.5pt";
            case PLAIN -> a > 0 ? "fermion" : a < 0 ? "anti fermion" : "plain";
        };
    }

    /** The direction (degrees) away from the lines at a vertex, where its label goes. */
    static double labelAngle(FeynDiagram d, Vertex v) {
        double sx = 0;
        double sy = 0;
        for (Line l : d.lines) {
            Vertex o = null;
            if (l.from.equals(v.id)) {
                o = d.vertex(l.to);
            } else if (l.to.equals(v.id)) {
                o = d.vertex(l.from);
            }
            if (o != null && o != v) {
                final double len = Math.hypot(o.x - v.x, o.y - v.y);
                if (len > 1e-9) {
                    sx += (o.x - v.x) / len;
                    sy += (o.y - v.y) / len;
                }
            }
        }
        if (Math.hypot(sx, sy) < 1e-6) {
            return 90;
        }
        return Math.toDegrees(Math.atan2(-sy, -sx));
    }

    /** The style a line of a given particle's kind takes in TikZ-Feynman, for the help text. */
    public static String tikzName(Style s) {
        final Line l = new Line("x", "a", "b", s);
        return tikzStyle(l);
    }
}
