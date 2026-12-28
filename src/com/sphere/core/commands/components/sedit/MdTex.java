package com.sphere.core.commands.components.sedit;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Markdown written in LaTeX, so that notes are typeset as well as papers are: headings, lists, tables, pictures, code,
 * formulas (those of LaTeX pass as they are), footnotes, citations. Each line made remembers the line it comes from: a
 * click in the PDF leads back to the Markdown.
 */
final class MdTex {

    /** What was made: the LaTeX, the line of the source each of its lines comes from, the pictures, where the text begins. */
    record Made(String tex, int[] lines, List<Path> pictures, String title, int documentAt) {
    }

    /** A heading: its level from 1, its words, its line from 0. */
    record Heading(int level, String title, int line, int at) {
    }

    private final Path folder;
    private final StringBuilder out = new StringBuilder();
    private final List<Integer> from = new ArrayList<>();
    private final List<Path> pictures = new ArrayList<>();
    private final Map<String, String> notes = new HashMap<>();
    private String title = "";

    private MdTex(Path folder) {
        this.folder = folder;
    }

    /** Makes the LaTeX of a Markdown text. */
    static Made make(String md, Path folder) {
        return new MdTex(folder).all(md.split("\n", -1));
    }

    static List<Heading> headings(String md) {
        final List<Heading> h = new ArrayList<>();
        final String[] l = md.split("\n", -1);
        String fence = l[0].strip().equals("---") ? "---" : null;
        int at = 0;
        for (int k = 0; k < l.length; k++) {
            final String s = l[k].strip();
            if (k == 0 && fence != null) {
                // what stands above the text: its title, its author
                if (md.indexOf("\n---", 3) < 0) {
                    fence = null;
                }
            } else if (fence != null) {
                fence = s.startsWith(fence) ? null : fence;
            } else if (s.startsWith("```") || s.startsWith("~~~")) {
                fence = s.substring(0, 3);
            } else {
                final Matcher m = HEADING.matcher(l[k]);
                if (m.matches()) {
                    h.add(new Heading(m.group(1).length(), words(m.group(2)), k, at));
                } else if (k > 0 && !l[k - 1].isBlank() && s.matches("=+|-{3,}") && !l[k - 1].strip().matches("[-#>|*].*")) {
                    h.add(new Heading(s.startsWith("=") ? 1 : 2, words(l[k - 1].strip()), k - 1, at - l[k - 1].length() - 1));
                }
            }
            at += l[k].length() + 1;
        }
        return h;
    }

    private static String words(String s) {
        return s.replaceAll("\\s+#+\\s*$", "").replaceAll("\\[([^\\]]*)\\]\\([^)]*\\)", "$1").replaceAll("[*_`]+", "").strip();
    }

    private static final Pattern HEADING = Pattern.compile("^ {0,3}(#{1,6})\\s+(.*?)\\s*$");
    private static final Pattern ITEM = Pattern.compile("^(\\s*)([-*+]|\\d{1,4}[.)])\\s+(.*)$");
    private static final Pattern PICTURE = Pattern.compile("^\\s*!\\[([^\\]]*)\\]\\(\\s*<?([^)\\s>]+)>?(?:\\s+[\"']([^\"']*)[\"'])?\\s*\\)(?:\\{([^}]*)\\})?\\s*$");

    private void put(String s, int line) {
        for (String l : s.split("\n", -1)) {
            out.append(l).append('\n');
            from.add(line);
        }
    }

    private Made all(String[] l) {
        int k = 0;
        String author = "", date = "", bib = "";
        if (l.length > 2 && l[0].strip().equals("---")) {
            int e = 1;
            while (e < l.length && !l[e].strip().matches("---|\\.\\.\\.")) {
                e++;
            }
            if (e < l.length) {
                for (int i = 1; i < e; i++) {
                    final Matcher m = Pattern.compile("^\\s*([A-Za-z]+)\\s*:\\s*[\"']?(.*?)[\"']?\\s*$").matcher(l[i]);
                    if (m.matches()) {
                        switch (m.group(1).toLowerCase(Locale.ROOT)) {
                            case "title" -> title = m.group(2);
                            case "author", "authors" -> author = m.group(2).replaceAll("^\\[|\\]$", "");
                            case "date" -> date = m.group(2);
                            case "bibliography" -> bib = m.group(2).replaceAll("\\.bib$", "");
                            default -> {
                                // what else it says is for other programs
                            }
                        }
                    }
                }
                k = e + 1;
            }
        }
        // one heading of the first level, at the top, is the title of the document
        int ones = 0, first = -1;
        for (Heading h : headings(String.join("\n", l))) {
            ones += h.level == 1 ? 1 : 0;
            first = first < 0 ? h.level == 1 ? h.line : -2 : first;
        }
        final boolean top = title.isEmpty() && ones == 1 && first >= 0;
        final int raise = top || ones == 0 ? 1 : 0;
        for (int i = k; i < l.length; i++) {
            final Matcher n = Pattern.compile("^\\[\\^([^\\]]+)\\]:\\s*(.*)$").matcher(l[i]);
            if (n.matches()) {
                final StringBuilder b = new StringBuilder(n.group(2));
                l[i] = "";
                while (i + 1 < l.length && l[i + 1].startsWith("  ") && !l[i + 1].isBlank()) {
                    b.append(' ').append(l[++i].strip());
                    l[i] = "";
                }
                notes.put(n.group(1), b.toString());
            }
        }
        for (String s : new String[] {"\\documentclass[11pt]{article}", "\\usepackage[utf8]{inputenc}", "\\usepackage[T1]{fontenc}", "\\usepackage{lmodern}",
            "\\usepackage[a4paper,margin=25mm]{geometry}", "\\usepackage{amsmath,amssymb}", "\\usepackage{graphicx,booktabs,float,xcolor,fancyvrb}",
            "\\usepackage[normalem]{ulem}", "\\usepackage[colorlinks,allcolors=blue!60!black]{hyperref}", "\\setlength{\\parindent}{0pt}",
            "\\setlength{\\parskip}{6pt plus 2pt minus 1pt}", "\\setcounter{secnumdepth}{0}", "\\newcommand{\\task}[1]{\\item[#1]}"}) {
            put(s, 0);
        }
        final int begin = out.length();
        put("\\begin{document}", 0);
        if (!title.isEmpty() || top) {
            final String t = top ? inline(HEADING.matcher(l[first]).matches() ? group(HEADING.matcher(l[first]), 2) : l[first].strip()) : inline(title);
            title = top ? words(l[first].replaceFirst("^\\s*#+\\s*", "")) : title;
            put("{\\centering\\LARGE\\bfseries " + t + "\\par}", Math.max(0, first));
            if (!author.isEmpty() || !date.isEmpty()) {
                put("{\\centering\\medskip " + inline(author) + (author.isEmpty() || date.isEmpty() ? "" : "\\\\[2pt] ") + inline(date) + "\\par}", 0);
            }
            put("\\bigskip", 0);
            if (top) {
                final boolean under = !HEADING.matcher(l[first]).matches();
                l[first] = "";
                if (under) {
                    l[first + 1] = "";
                }
            }
        }
        blocks(l, k, l.length, raise);
        if (!bib.isEmpty()) {
            put("\\bibliographystyle{unsrt}\n\\bibliography{" + bib + "}", 0);
        }
        put("\\end{document}", Math.max(0, l.length - 1));
        return new Made(out.toString(), from.stream().mapToInt(Integer::intValue).toArray(), pictures, title, begin);
    }

    private static String group(Matcher m, int g) {
        return m.matches() ? m.group(g) : "";
    }

    private static final String[] SECTIONS = {"section", "section", "subsection", "subsubsection", "paragraph", "subparagraph", "subparagraph"};

    /** Writes the blocks of some lines. */
    private void blocks(String[] l, int from0, int to, int raise) {
        final List<int[]> lists = new ArrayList<>();
        int k = from0;
        while (k < to) {
            final String s = l[k], t = s.strip();
            final Matcher item = ITEM.matcher(s);
            final boolean isItem = item.matches() && !t.matches("([-*_])(\\s*\\1){2,}");
            final int in = s.length() - s.stripLeading().length();
            if (!lists.isEmpty() && !t.isEmpty() && !isItem) {
                // a line set back to the margin after an empty one ends the lists
                while (!lists.isEmpty() && in < lists.get(lists.size() - 1)[0] + 2 && (k == 0 || l[k - 1].isBlank())) {
                    close(lists, k);
                }
            }
            if (t.isEmpty()) {
                put("", k);
                k++;
            } else if (t.startsWith("```") || t.startsWith("~~~")) {
                k = code(l, k, to, in);
            } else if (t.startsWith("$$") || t.startsWith("\\[") || t.startsWith("\\begin{")) {
                k = raw(l, k, to);
            } else if (HEADING.matcher(s).matches() && lists.isEmpty()) {
                final Matcher h = HEADING.matcher(s);
                h.matches();
                final int level = Math.max(1, Math.min(6, h.group(1).length() - raise + (raise > 0 && h.group(1).length() == 1 ? 1 : 0)));
                put("\\" + SECTIONS[level] + "{" + inline(h.group(2).replaceAll("\\s+#+$", "")) + "}", k);
                k++;
            } else if (k + 1 < to && lists.isEmpty() && l[k + 1].strip().matches("=+|-{3,}") && !t.startsWith("|") && !t.startsWith(">") && !isItem) {
                put("\\" + SECTIONS[l[k + 1].strip().startsWith("=") ? 1 : 2 - raise] + "{" + inline(t) + "}", k);
                k += 2;
            } else if (t.matches("([-*_])(\\s*\\1){2,}")) {
                put("\\par\\noindent{\\color{gray!60}\\rule{\\linewidth}{0.4pt}}\\par", k);
                k++;
            } else if (isItem) {
                k = item(l, k, item, lists);
            } else if (t.startsWith(">")) {
                int e = k;
                final List<String> inner = new ArrayList<>();
                while (e < to && (l[e].strip().startsWith(">") || !l[e].isBlank() && e > k)) {
                    inner.add(l[e].replaceFirst("^\\s*>\\s?", ""));
                    e++;
                }
                put("\\begin{quote}\\color{black!70}", k);
                final String[] all = new String[k + inner.size()];
                for (int i = 0; i < inner.size(); i++) {
                    all[k + i] = inner.get(i);
                }
                for (int i = 0; i < k; i++) {
                    all[i] = "";
                }
                blocks(all, k, all.length, raise);
                put("\\end{quote}", e - 1);
                k = e;
            } else if (t.contains("|") && k + 1 < to && l[k + 1].strip().matches("\\|?\\s*:?-+:?\\s*(\\|\\s*:?-+:?\\s*)*\\|?") && l[k + 1].contains("-") && l[k + 1]
                .contains("|")) {
                k = table(l, k, to);
            } else if (PICTURE.matcher(s).matches()) {
                picture(s, k);
                k++;
            } else if (t.startsWith("<!--")) {
                while (k < to && !l[k].contains("-->")) {
                    put("", k);
                    k++;
                }
                put("", k);
                k++;
            } else {
                put((lists.isEmpty() ? "" : "  ".repeat(lists.size())) + inline(t) + (s.endsWith("  ") && k + 1 < to && !l[k + 1].isBlank() ? "\\\\" : ""), k);
                k++;
            }
        }
        while (!lists.isEmpty()) {
            close(lists, to - 1);
        }
    }

    private void close(List<int[]> lists, int line) {
        final int[] last = lists.remove(lists.size() - 1);
        put("  ".repeat(lists.size()) + "\\end{" + (last[1] == 1 ? "enumerate" : "itemize") + "}", Math.max(0, line));
    }

    private int item(String[] l, int k, Matcher m, List<int[]> lists) {
        final int in = m.group(1).replace("\t", "    ").length(), kind = Character.isDigit(m.group(2).charAt(0)) ? 1 : 0;
        while (!lists.isEmpty() && in < lists.get(lists.size() - 1)[0]) {
            close(lists, k);
        }
        if (!lists.isEmpty() && in < lists.get(lists.size() - 1)[0] + 2 && lists.get(lists.size() - 1)[1] != kind) {
            close(lists, k);
        }
        if (lists.isEmpty() || in >= lists.get(lists.size() - 1)[0] + 2) {
            if (lists.size() < 4) {
                put("  ".repeat(lists.size()) + "\\begin{" + (kind == 1 ? "enumerate" : "itemize") + "}", k);
                lists.add(new int[] {in, kind});
            }
        }
        String t = m.group(3);
        String mark = "\\item ";
        final Matcher todo = Pattern.compile("^\\[([ xX])\\]\\s+(.*)$").matcher(t);
        if (todo.matches()) {
            mark = todo.group(1).isBlank() ? "\\task{$\\square$} " : "\\task{$\\boxtimes$} ";
            t = todo.group(2);
        }
        put("  ".repeat(lists.size()) + mark + (t.startsWith("[") ? "{}" : "") + inline(t), k);
        return k + 1;
    }

    private int code(String[] l, int k, int to, int in) {
        final String fence = l[k].strip().substring(0, 3), language = l[k].strip().substring(3).strip();
        if (language.equalsIgnoreCase("math") || language.equalsIgnoreCase("latex")) {
            put(language.equalsIgnoreCase("math") ? "\\[" : "", k);
            k++;
            while (k < to && !l[k].strip().startsWith(fence)) {
                if (!l[k].isBlank() || language.equalsIgnoreCase("latex")) {
                    put(l[k], k);
                }
                k++;
            }
            put(language.equalsIgnoreCase("math") ? "\\]" : "", Math.min(k, to - 1));
            return k + 1;
        }
        put("\\begin{Verbatim}[commandchars=\\\\\\{\\},fontsize=\\small,frame=leftline,framerule=2pt,framesep=8pt,rulecolor=\\color{gray!40}]", k);
        k++;
        while (k < to && !l[k].strip().startsWith(fence)) {
            String s = l[k].replace("\t", "    ");
            s = s.substring(Math.min(in, s.length() - s.stripLeading().length()));
            // a line longer than the page goes on below
            while (s.length() > 92) {
                int cut = s.lastIndexOf(' ', 92);
                cut = cut < 40 ? 92 : cut;
                put(verbatim(s.substring(0, cut)) + "\\textcolor{gray}{\\,\\ensuremath{\\hookleftarrow}}", k);
                s = "    " + s.substring(cut).stripLeading();
            }
            put(verbatim(s), k);
            k++;
        }
        put("\\end{Verbatim}", Math.min(k, to - 1));
        return k + 1;
    }

    private static String verbatim(String s) {
        final StringBuilder b = new StringBuilder();
        s.codePoints().forEach(c -> b.append(c == '\\' ? "\\textbackslash{}" : c == '{' ? "\\{" : c == '}' ? "\\}" : c < 128 ? Character.toString(c) : sign(c)));
        return b.toString();
    }

    private int raw(String[] l, int k, int to) {
        final String t = l[k].strip();
        final String end;
        if (t.startsWith("$$")) {
            if (t.length() > 4 && t.endsWith("$$")) {
                put("\\[" + t.substring(2, t.length() - 2) + "\\]", k);
                return k + 1;
            }
            put("\\[" + t.substring(2), k);
            k++;
            while (k < to && !l[k].contains("$$")) {
                put(l[k].isBlank() ? "%" : l[k], k);
                k++;
            }
            if (k < to) {
                put(l[k].replace("$$", "\\]"), k);
            }
            return k + 1;
        } else if (t.startsWith("\\[")) {
            end = "\\]";
        } else {
            end = "\\end{" + t.substring(7, Math.max(7, t.indexOf('}') < 0 ? t.length() : t.indexOf('}'))) + "}";
        }
        while (k < to && !l[k].contains(end)) {
            put(l[k], k);
            k++;
        }
        if (k < to) {
            put(l[k], k);
        }
        return k + 1;
    }

    private int table(String[] l, int k, int to) {
        int e = k;
        final StringBuilder b = new StringBuilder();
        while (e < to && l[e].contains("|") && !l[e].isBlank()) {
            e++;
        }
        final String[] spec = l[k + 1].strip().replaceAll("^\\||\\|$", "").split("\\|", -1);
        for (String c : spec) {
            b.append(c.strip().endsWith(":") ? c.strip().startsWith(":") ? 'c' : 'r' : 'l');
        }
        put("\\begin{center}\n\\begin{tabular}{" + b + "}\n\\toprule", k);
        for (int r = k; r < e; r++) {
            if (r == k + 1) {
                put("\\midrule", r);
                continue;
            }
            final String[] c = l[r].strip().replaceAll("^\\||(?<!\\\\)\\|$", "").split("(?<!\\\\)\\|", -1);
            final StringBuilder row = new StringBuilder();
            for (int i = 0; i < spec.length; i++) {
                final String v = i < c.length ? inline(c[i].strip().replace("\\|", "|")) : "";
                row.append(i == 0 ? "" : " & ").append(r == k && !v.isEmpty() ? "\\textbf{" + v + "}" : v);
            }
            put(row + " \\\\", r);
        }
        put("\\bottomrule\n\\end{tabular}\n\\end{center}", e - 1);
        return e;
    }

    private void picture(String s, int line) {
        final Matcher m = PICTURE.matcher(s);
        m.matches();
        final String caption = m.group(3) != null && !m.group(3).isBlank() ? m.group(3) : m.group(1);
        final Matcher w = Pattern.compile("width\\s*=\\s*([\\d.]+)\\s*(%|cm|mm|in)?").matcher(m.group(4) == null ? "" : m.group(4));
        final String width = !w.find() ? "0.8\\linewidth" : "%".equals(w.group(2)) ? Double.parseDouble(w.group(1)) / 100 + "\\linewidth" : w.group(1) + (w.group(2)
            == null ? "cm" : w.group(2));
        final String file = take(m.group(2));
        if (file == null) {
            put("\\begin{center}\\fbox{" + inline(m.group(1).isBlank() ? m.group(2) : m.group(1)) + "}\\end{center}", line);
            return;
        }
        put("\\begin{figure}[H]\n\\centering\n\\includegraphics[width=" + width + "]{" + file + "}" + (caption.isBlank() ? "" : "\n\\caption*{}\n").replace(
            "\\caption*{}", "{\\par\\medskip\\small " + inline(caption).replace("$", "$") + "\\par}") + "\n\\end{figure}", line);
    }

    /** A picture LaTeX can read, as it is named beside the document; null for one that is not there. */
    private String take(String name) {
        if (name.matches("(?i)^[a-z]+://.*") || folder == null || !name.matches("(?i).*\\.(?:png|jpe?g|pdf|eps)")) {
            return null;
        }
        try {
            final Path p = folder.resolve(name.replace("%20", " ")).normalize();
            if (!Files.isRegularFile(p)) {
                return null;
            }
            if (!pictures.contains(p)) {
                pictures.add(p);
            }
            return name.replace("%20", " ");
        } catch (RuntimeException e) {
            return null;
        }
    }

    // ------------------------------------------------------------------
    // Within a line
    // ------------------------------------------------------------------

    private static final char KEPT = '\uE000', BOLD = '\uF001', ITALIC = '\uF002', STRUCK = '\uF003', SHUT = '\uF004';
    private static final Pattern INLINE = Pattern.compile("(`+)(.+?)(?<!`)\\1(?!`)" // code
        + "|(?<!\\\\)\\$(?=\\S)((?:[^$\\\\]|\\\\.)+?)(?<=\\S)\\$(?!\\d)|\\\\\\((.+?)\\\\\\)" // formulas
        + "|!\\[([^\\]]*)\\]\\(\\s*<?([^)\\s>]+)>?[^)]*\\)" // pictures
        + "|\\[((?:[^\\[\\]]|\\[[^\\]]*\\])*)\\]\\(\\s*<?([^)\\s>]+)>?[^)]*\\)" // links
        + "|\\[\\^([^\\]]+)\\]|\\[(@[^\\]]+)\\]" // notes, citations
        + "|<((?:https?|ftp|mailto)[^>\\s]+)>|\\b((?:https?|ftp)://[^\\s<>()]+[^\\s<>().,;:!?'\"])" // addresses
        + "|</?(br|sub|sup|b|strong|i|em|code|kbd|u|s|del|span|div|p|a|img|details|summary|center|small)\\b[^>]*>" // tags
        + "|\\\\([\\\\`*_{}\\[\\]()#+.!|~$<>-])" // escaped
        + "|&(nbsp|lt|gt|amp|quot|times|plusmn|rarr|larr|deg|micro|mu);"
        + "|\\\\(?:cite[a-z]*|ref|eqref|label|footnote|textbf|textit|emph|texttt|SI|si|num|qty|unit)\\*?(?:\\[[^\\]]*\\])*\\{[^{}]*\\}(?:\\{[^{}]*\\})?");

    /** The words of a line in LaTeX. */
    private String inline(String words) {
        final String s = powers(words);
        final List<String> kept = new ArrayList<>();
        final Matcher m = INLINE.matcher(s);
        final StringBuilder b = new StringBuilder();
        int at = 0;
        while (m.find()) {
            b.append(s, at, m.start());
            at = m.end();
            final String k;
            if (m.group(2) != null) {
                k = "\\texttt{" + plain(m.group(2).strip()) + "}";
            } else if (m.group(3) != null) {
                k = "$" + m.group(3) + "$";
            } else if (m.group(4) != null) {
                k = "$" + m.group(4) + "$";
            } else if (m.group(6) != null) {
                final String f = take(m.group(6));
                k = f == null ? plain(m.group(5)) : "\\includegraphics[height=2.2ex]{" + f + "}";
            } else if (m.group(8) != null) {
                k = m.group(8).startsWith("#") ? inline(m.group(7)) : "\\href{" + m.group(8).replace("%", "\\%").replace("#", "\\#").replace("&", "\\&") + "}{"
                    + inline(m.group(7)) + "}";
            } else if (m.group(9) != null) {
                final String n = notes.get(m.group(9));
                k = n == null ? "" : "\\footnote{" + inline(n) + "}";
            } else if (m.group(10) != null) {
                final StringBuilder c = new StringBuilder();
                for (String one : m.group(10).split("[;,]\\s*")) {
                    c.append(c.isEmpty() ? "" : ",").append(one.strip().replaceFirst("^@", ""));
                }
                k = "\\cite{" + c + "}";
            } else if (m.group(11) != null || m.group(12) != null) {
                k = "\\url{" + (m.group(11) != null ? m.group(11) : m.group(12)).replace("%", "\\%").replace("#", "\\#") + "}";
            } else if (m.group(13) != null) {
                final boolean shut = m.group().startsWith("</");
                k = switch (m.group(13).toLowerCase(Locale.ROOT)) {
                    case "br" -> "\\newline ";
                    case "sub" -> shut ? "}" : "\\textsubscript{";
                    case "sup" -> shut ? "}" : "\\textsuperscript{";
                    case "b", "strong" -> shut ? "}" : "\\textbf{";
                    case "i", "em" -> shut ? "}" : "\\textit{";
                    case "code", "kbd" -> shut ? "}" : "\\texttt{";
                    case "u" -> shut ? "}" : "\\uline{";
                    case "s", "del" -> shut ? "}" : "\\sout{";
                    default -> "";
                };
            } else if (m.group(14) != null) {
                k = plain(m.group(14));
            } else if (m.group(15) != null) {
                k = switch (m.group(15)) {
                    case "nbsp" -> "~";
                    case "lt" -> "\\textless{}";
                    case "gt" -> "\\textgreater{}";
                    case "amp" -> "\\&";
                    case "quot" -> "\"";
                    case "times" -> "$\\times$";
                    case "plusmn" -> "$\\pm$";
                    case "rarr" -> "$\\to$";
                    case "larr" -> "$\\leftarrow$";
                    case "deg" -> "$^\\circ$";
                    default -> "$\\mu$";
                };
            } else {
                k = m.group();
            }
            b.append(KEPT).append((char) ('\u4E00' + kept.size()));
            kept.add(k);
        }
        b.append(s.substring(at));
        String t = b.toString();
        t = t.replaceAll("\\*\\*(?=\\S)(.+?)(?<=\\S)\\*\\*", BOLD + "$1" + SHUT).replaceAll("(?<!\\w)__(?=\\S)(.+?)(?<=\\S)__(?!\\w)", BOLD + "$1" + SHUT);
        t = t.replaceAll("\\*(?=[^\\s*])([^*]+?)(?<=\\S)\\*", ITALIC + "$1" + SHUT).replaceAll("(?<!\\w)_(?=[^\\s_])([^_]+?)(?<=\\S)_(?!\\w)", ITALIC + "$1" + SHUT);
        t = t.replaceAll("~~(?=\\S)(.+?)(?<=\\S)~~", STRUCK + "$1" + SHUT);
        final StringBuilder o = new StringBuilder();
        boolean open = true;
        for (int i = 0; i < t.length(); i++) {
            final char c = t.charAt(i);
            switch (c) {
                case KEPT -> {
                    o.append(kept.get(t.charAt(i + 1) - '\u4E00'));
                    i++;
                }
                case BOLD -> o.append("\\textbf{");
                case ITALIC -> o.append("\\textit{");
                case STRUCK -> o.append("\\sout{");
                case SHUT -> o.append('}');
                case '"' -> o.append(i == 0 || Character.isWhitespace(t.charAt(i - 1)) || "([{".indexOf(t.charAt(i - 1)) >= 0 ? "``" : "''");
                default -> {
                    if (Character.isHighSurrogate(c) && i + 1 < t.length()) {
                        o.append(sign(t.codePointAt(i)));
                        i++;
                    } else {
                        o.append(plain(String.valueOf(c)));
                    }
                }
            }
            open = c == ' ';
        }
        return open ? o.toString().stripTrailing() : o.toString();
    }

    private static final String UP = "\u2070\u00b9\u00b2\u00b3\u2074\u2075\u2076\u2077\u2078\u2079\u207b\u207a", DOWN = "\u2080\u2081\u2082\u2083\u2084\u2085\u2086\u2087\u2088\u2089\u208b\u208a";

    /** Small figures written one by one, as in fb⁻¹, brought together; a root and what stands under it. */
    private static String powers(String s) {
        String t = Pattern.compile("[" + UP + "]{2,}").matcher(s).replaceAll(m -> Matcher.quoteReplacement("$^{" + figures(m.group(), UP) + "}$"));
        t = Pattern.compile("[" + DOWN + "]{2,}").matcher(t).replaceAll(m -> Matcher.quoteReplacement("$_{" + figures(m.group(), DOWN) + "}$"));
        return Pattern.compile("\u221a(?:\\(([^()]+)\\)|([A-Za-z0-9]+))").matcher(t).replaceAll(m -> Matcher.quoteReplacement("$\\sqrt{" + (m.group(1) != null ? m
            .group(1) : m.group(2)) + "}$"));
    }

    private static String figures(String s, String row) {
        final StringBuilder b = new StringBuilder();
        s.chars().forEach(c -> b.append("0123456789-+".charAt(row.indexOf(c))));
        return b.toString();
    }

    private static String plain(String s) {
        final StringBuilder b = new StringBuilder();
        s.codePoints().forEach(c -> b.append(switch (c) {
            case '\\' -> "\\textbackslash{}";
            case '%', '&', '#', '_', '$', '{', '}' -> "\\" + (char) c;
            case '~' -> "\\textasciitilde{}";
            case '^' -> "\\textasciicircum{}";
            case '<' -> "\\textless{}";
            case '>' -> "\\textgreater{}";
            case '|' -> "\\textbar{}";
            default -> c < 128 ? Character.toString(c) : sign(c);
        }));
        return b.toString();
    }

    private static final Map<Integer, String> SIGNS = new HashMap<>();

    static {
        for (TexWords.Symbol s : TexWords.symbols().values()) {
            if (s.pkg().isEmpty() || s.pkg().contains("amssymb") || s.pkg().contains("amsmath")) {
                SIGNS.putIfAbsent(s.code(), "\\ensuremath{\\" + s.name() + "}");
            }
        }
        final String[][] more = {{"\u2013", "--"}, {"\u2014", "---"}, {"\u2018", "`"}, {"\u2019", "'"}, {"\u201c", "``"}, {"\u201d", "''"}, {"\u2026", "\\dots{}"},
            {"\u00a0", "~"}, {"\u2022", "\\textbullet{}"}, {"\u2713", "\\ensuremath{\\checkmark}"}, {"\u2705", "\\ensuremath{\\checkmark}"}, {"\u2714",
            "\\ensuremath{\\checkmark}"}, {"\u2717", "\\ensuremath{\\times}"}, {"\u274c", "\\ensuremath{\\times}"}, {"\u00b2", "\\textsuperscript{2}"}, {"\u00b3",
            "\\textsuperscript{3}"}, {"\u00b9", "\\textsuperscript{1}"}, {"\u207b", "\\textsuperscript{-}"}, {"\u2212", "\\ensuremath{-}"}, {"\u221a",
            "\\ensuremath{\\surd}"}, {"\u0304", ""}, {"\ufe0f", ""}, {"\u200b", ""}, {"\u00b5", "\\ensuremath{\\mu}"}, {"\u00b0", "\\ensuremath{^\\circ}"}, {"\u2500",
            "-"}, {"\u2502", "\\textbar{}"}, {"\u2514", "+"}, {"\u251c", "+"}, {"\u2510", "+"}, {"\u250c", "+"}, {"\u2518", "+"}, {"\u2524", "+"}, {"\u252c", "+"},
            {"\u2534", "+"}, {"\u253c", "+"}, {"\u2588", "\\rule{1ex}{1.5ex}"}, {"\u25b6", "\\ensuremath{\\triangleright}"}, {"\u20ac", "EUR"}, {"\u2080",
            "\\textsubscript{0}"}, {"\u2081", "\\textsubscript{1}"}, {"\u2082", "\\textsubscript{2}"}, {"\u2083", "\\textsubscript{3}"}};
        for (String[] m : more) {
            SIGNS.put(m[0].codePointAt(0), m[1]);
        }
        for (int k = 4; k < 10; k++) {
            SIGNS.put(0x2070 + k, "\\textsuperscript{" + k + "}");
        }
    }

    /** A character beyond those of the keyboard: a sign of formulas, a letter of Europe as it is, nothing for a drawing. */
    private static String sign(int c) {
        final String s = SIGNS.get(c);
        return s != null ? s : c >= 0xa1 && c <= 0x17f ? Character.toString(c) : Character.isLetterOrDigit(c) ? "?" : "";
    }
}
