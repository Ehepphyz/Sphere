package com.sphere.core.commands;

import com.sphere.core.commands.components.rootview.RootPlotsPanel;
import com.sphere.core.commandrouterincludes.Tokenizer;
import com.sphere.core.particles.ParticleReports;
import com.sphere.core.particles.ParticleReports.Answer;
import com.sphere.utils.AppLogger;

import java.awt.GraphicsEnvironment;
import java.io.File;
import java.util.ArrayList;
import java.util.List;

/**
 * :particle, the selection-rule reasoner of com.sphere.core.particles, at the prompt. :help lists it among the system
 * commands. Its answers are printed in the console, as those of the other commands, and its pictures go to the Plots
 * tab; without a window, to the plots folder.
 */
public final class ParticleCommands {

    /** Events read from a HepMC file when the command does not say how many. */
    private static final int EVENTS = 1000;

    /** A line wider than this goes on below, under its last column: the console is seldom narrower. */
    private static final int WIDTH = 100;

    /** The room a table row's last column keeps when its text goes on below it. */
    private static final int ROOM = 30;

    private ParticleCommands() {
    }

    public static void register() {
        CommandDefinitions.register(":particle", "Selection-rule reasoner for HEP particles: why each lives as long as "
            + "it does, how to make it, what an event did not show. Usage: :particle [name | subcommand]",
            ParticleCommands::particle);
        CommandDefinitions.register(":particle why", "Why a particle lives as long as it does: each faster interaction, "
            + "closed or forbidden, and by what. Usage: :particle why <name>",
            (in, c) -> answer(() -> ParticleReports.why(argument(in, ":particle why", "<name>"))));
        CommandDefinitions.register(":particle make", "How to make a particle: cheapest co-products, thresholds, "
            + "secondary beams, decays. Usage: :particle make <name> [from <beam> <target>]",
            (in, c) -> answer(() -> ParticleReports.make(argument(in, ":particle make", "<name> [from <beam> <target>]"))));
        CommandDefinitions.register(":particle missing", "What a reaction did not show: the particles each '?' stands "
            + "for. Usage: :particle missing \"K+ -> mu+ ?\"",
            (in, c) -> answer(() -> ParticleReports.missing(argument(in, ":particle missing", "\"K+ -> mu+ ?\""))));
        CommandDefinitions.register(":particle event", "The neutrinos of a HepMC file found again from what the seen "
            + "particles leave. Usage: :particle event <file> [events]", ParticleCommands::event);
        CommandDefinitions.register(":particle check", "Judge a decay or a reaction under every conservation law. "
            + "Usage: :particle check \"a b -> c d\"",
            (in, c) -> answer(() -> ParticleReports.check(argument(in, ":particle check", "\"a b -> c d\""))));
        CommandDefinitions.register(":particle show", "The card of a particle: mass, width, quantum numbers, quarks, "
            + "measured decays. Usage: :particle show <name>",
            (in, c) -> answer(() -> ParticleReports.show(argument(in, ":particle show", "<name>"))));
        CommandDefinitions.register(":particle list", "The particles the reasoner knows. Usage: :particle list "
            + "[baryons | mesons | leptons | bosons | charm | bottom | strange | part of a name]",
            (in, c) -> answer(() -> ParticleReports.list(unquote(Handlers.args(in, ":particle list")))));
        CommandDefinitions.register(":particle validate", "Check the reasoner against measured decays, lifetimes, "
            + "textbook cases and HepMC events. Usage: :particle validate",
            (in, c) -> {
                AppLogger.info("Checking the reasoner: a few seconds.");
                answer(ParticleReports::validate);
            });
    }

    /** ":particle" alone, or with "help", explains itself; with a name, it is :particle why. */
    private static void particle(String input, CommandExecutionContext c) {
        final String a = unquote(Handlers.args(input, ":particle"));
        if (a.isEmpty() || a.equalsIgnoreCase("help") || a.equals("?")) {
            answer(ParticleReports::help);
            return;
        }
        answer(() -> ParticleReports.why(a));
    }

    private static void event(String input, CommandExecutionContext c) {
        final List<String> words = Tokenizer.DEFAULT.tokenize(Handlers.args(input, ":particle event"));
        if (words.isEmpty()) {
            AppLogger.error("Usage: :particle event <file> [events]");
            return;
        }
        int max = EVENTS;
        if (words.size() > 1) {
            try {
                max = Math.max(1, Integer.parseInt(words.get(1)));
            } catch (NumberFormatException e) {
                AppLogger.error("The number of events is a whole number: :particle event <file> [events]");
                return;
            }
        }
        final String name = words.get(0);
        final File file = Handlers.resolve(name);
        final int events = max;
        if (file.isFile()) {
            answer(() -> ParticleReports.events(file.toPath(), events));
        } else if (ParticleReports.isReference(name)) {
            answer(() -> {
                try {
                    return ParticleReports.reference(name, events);
                } catch (java.io.IOException e) {
                    throw new IllegalArgumentException("the reference events could not be read: " + e.getMessage());
                }
            });
        } else {
            AppLogger.error("No file " + file + " (nor a HepMC3 test file of that name).");
        }
    }

    /* ---- answering ---------------------------------------------------------- */

    private interface Question {
        Answer ask();
    }

    /** Asks, and shows the answer: its text in the console, its picture in the Plots tab. */
    private static void answer(Question q) {
        final Answer a;
        try {
            a = q.ask();
        } catch (IllegalArgumentException e) {
            AppLogger.error(e.getMessage());
            return;
        } catch (RuntimeException e) {
            AppLogger.error(":particle failed: " + e);
            return;
        }
        for (String line : wrap(a.lines(), WIDTH)) {
            AppLogger.result(line);
        }
        if (a.picture() == null) {
            return;
        }
        if (GraphicsEnvironment.isHeadless()) {
            final File f = RootPlotsPanel.plotsFolder()
                .resolve(a.pictureName().replaceAll("[^A-Za-z0-9._+-]", "_") + ".png").toFile();
            try {
                javax.imageio.ImageIO.write(a.picture(), "png", f);
                AppLogger.info("Picture: " + f);
            } catch (java.io.IOException e) {
                AppLogger.error("Could not write the picture " + f + ": " + e.getMessage());
            }
            return;
        }
        final File f = RootPlotsPanel.showRendered(a.picture(), a.pictureName());
        if (f != null) {
            AppLogger.info("Picture in the Plots tab: " + f.getName());
        }
    }

    /* ---- the console's width ------------------------------------------------ */

    /**
     * Lines wider than the console go on below, so a table keeps its columns: a row goes on under its last column
     * (when that leaves it room), a sentence under its first word.
     */
    static List<String> wrap(List<String> lines, int width) {
        final List<String> out = new ArrayList<>();
        for (String line : lines) {
            String rest = line;
            final int hang = hang(line, width);
            while (columns(rest) > width) {
                final int edge = index(rest, width);
                int cut = rest.lastIndexOf(' ', edge);
                if (cut <= index(rest, hang)) {
                    // A word wider than the room left: it stays whole and overflows.
                    cut = rest.indexOf(' ', edge);
                    if (cut < 0) {
                        break;
                    }
                }
                out.add(rest.substring(0, cut).stripTrailing());
                final String tail = rest.substring(cut + 1).stripLeading();
                if (tail.isEmpty()) {
                    rest = null;
                    break;
                }
                rest = " ".repeat(hang) + tail;
            }
            if (rest != null) {
                out.add(rest);
            }
        }
        return out;
    }

    /** The column a line goes on at: its last column, its first word, or after its arrow. */
    static int hang(String line, int width) {
        int lead = 0;
        while (lead < line.length() && line.charAt(lead) == ' ') {
            lead++;
        }
        if (line.startsWith("→ ", lead)) {
            return lead + 2;
        }
        int at = -1;
        for (int i = lead; i + 2 < line.length(); i++) {
            if (line.charAt(i) == ' ' && line.charAt(i + 1) == ' ' && line.charAt(i + 2) != ' ') {
                at = i + 2;
            }
        }
        if (at < 0) {
            return lead;
        }
        final int column = columns(line.substring(0, at));
        return column <= width - ROOM ? column : lead;
    }

    /** How many columns a text takes: a combining mark (the bar of an antiparticle) takes none. */
    static int columns(String s) {
        int n = 0;
        for (int i = 0; i < s.length(); ) {
            final int cp = s.codePointAt(i);
            if (Character.getType(cp) != Character.NON_SPACING_MARK) {
                n++;
            }
            i += Character.charCount(cp);
        }
        return n;
    }

    /** Where in the text a column starts, or its length when the text is narrower. */
    static int index(String s, int column) {
        int n = 0;
        for (int i = 0; i < s.length(); ) {
            final int cp = s.codePointAt(i);
            if (Character.getType(cp) != Character.NON_SPACING_MARK) {
                if (n == column) {
                    return i;
                }
                n++;
            }
            i += Character.charCount(cp);
        }
        return s.length();
    }

    /** The text after the command, without the quotes around it; an IllegalArgumentException with the usage if none. */
    private static String argument(String input, String command, String usage) {
        final String a = unquote(Handlers.args(input, command));
        if (a.isEmpty()) {
            throw new IllegalArgumentException("Usage: " + command + " " + usage);
        }
        return a;
    }

    private static String unquote(String s) {
        final String t = s == null ? "" : s.strip();
        if (t.length() >= 2 && (t.startsWith("\"") && t.endsWith("\"") || t.startsWith("'") && t.endsWith("'"))) {
            return t.substring(1, t.length() - 1).strip();
        }
        return t;
    }
}
