package com.sphere.core.snn.graph;

import com.sphere.core.snn.Snn;
import com.sphere.core.snn.feynman.FeynCheck;
import com.sphere.core.snn.feynman.FeynDiagram;
import com.sphere.core.snn.feynman.FeynGenerator;
import com.sphere.core.snn.feynman.FeynGeometry;
import com.sphere.core.snn.feynman.FeynPainter;
import com.sphere.core.snn.feynman.FeynTemplates;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.GraphicsEnvironment;
import java.awt.Toolkit;
import java.awt.font.TextLayout;
import java.awt.geom.AffineTransform;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Feynman Studio sooner. A few seconds after Sphere starts, when the studio was used before, a quiet thread of its own does
 * ahead of time what the studio's first build would otherwise do on the event thread, without any window:
 * <ul>
 * <li>the physics engine started on what the studio opens on (the diagrams left last time, or e+ e- &gt; mu+ mu-), with
 * their checks, their pictures and the templates;</li>
 * <li>its fonts drawn once, as Swing measures them (unscaled) and paints them (at the screen's scale);</li>
 * <li>the layout of letters with a mark on them (ν̄, ū), which Java does the slow way the first time (half a second, later,
 * when a menu or the "In hand" label first shows an antiparticle).</li>
 * </ul>
 * Measured, the studio's first build then takes about 1.4 s instead of 2.2 s, for about 2 s of the quiet thread's time. As
 * soon as the studio opens, this stops where it is: done beside the build, it slows it down (measured too).
 * <p>
 * It is safe beside the event thread. It makes no component, and the classes it starts never wait on one the event thread
 * may be starting: their static initializers form no cycle, which was checked class by class.
 */
public final class FeynWarmUp {

    /** Once a session. */
    private static final AtomicBoolean STARTED = new AtomicBoolean();

    /** The studio is being built: no more of this. */
    private static volatile boolean opening;

    /** The glyphs of the studio's labels: letters, digits, signs, and the few symbols its first screen shows. */
    private static final String GLYPHS = "ABCDEFGHIJKLMNOPQRSTUVWXYZ abcdefghijklmnopqrstuvwxyz 0123456789"
        + " ()[]{}<>+-=*/\\|:;,.!?'\"_%&#@~^ → · … × ⁺ ⁻ ⁰ ₑ μ ν γ τ";

    /** Letters with a mark set on them, as the studio names antiparticles. */
    private static final String MARKED = "ν̄ₑ ν̄_μ ū d̄ s̄ c̄ b̄ t̄";

    private FeynWarmUp() {
    }

    /**
     * When Sphere starts: if the studio was used before (diagrams left last time, or recent files), it is made ready a few
     * seconds later, slowly, so that ':feyn' opens it sooner. Not in tests, nor with -Dsphere.feyn.warmup=false.
     */
    public static void ahead() {
        if (Boolean.getBoolean("sphere.test") || "false".equalsIgnoreCase(System.getProperty("sphere.feyn.warmup"))
            || GraphicsEnvironment.isHeadless() || STARTED.getAndSet(true)) {
            return;
        }
        final Thread t = new Thread(() -> {
            try {
                Thread.sleep(8_000);
                if (!opening && used()) {
                    run();
                }
            } catch (InterruptedException stop) {
                Thread.currentThread().interrupt();
            } catch (RuntimeException | LinkageError lost) {
                // only time lost: the studio does all of it again when it opens
            }
        }, "feynman-warm-up");
        t.setDaemon(true);
        t.setPriority(Thread.MIN_PRIORITY);
        t.start();
    }

    /** The studio is being built: whatever is left is not done (the build does it, alone, faster). */
    static void opening() {
        opening = true;
    }

    /** All of it, the most useful first, stopping as soon as the studio opens. */
    static void run() {
        engine();
        if (!opening) {
            fonts();
        }
        if (!opening) {
            marked();
        }
    }

    /** Whether the studio was used before: it left diagrams, or remembers files. */
    private static boolean used() {
        final Path f = folder();
        return Files.isRegularFile(f.resolve("last.feyn")) || Files.isRegularFile(f.resolve("recent.txt"));
    }

    /** The studio's folder, as {@code FeynStudio.folder()} has it, without making it. */
    private static Path folder() {
        try {
            return Snn.folder().resolve("feynman");
        } catch (RuntimeException | LinkageError e) {
            return Path.of(System.getProperty("user.home"), ".sphere", "feynman");
        }
    }

    /** The engine started on what the studio opens on, and the pictures, checks and templates it shows. */
    static void engine() {
        List<FeynDiagram> ds;
        try {
            ds = FeynGenerator.generate("e+ e- > mu+ mu-").diagrams();
        } catch (FeynGenerator.ProcessException | RuntimeException e) {
            ds = List.of();
        }
        final Path last = folder().resolve("last.feyn");
        try {
            if (Files.isRegularFile(last) && Files.size(last) < 4_000_000) {
                final List<FeynDiagram> left = FeynDiagram.parse(Files.readString(last, StandardCharsets.UTF_8));
                if (!left.isEmpty()) {
                    ds = left;
                }
            }
        } catch (IOException | FeynDiagram.ParseException | RuntimeException unreadable) {
            // the studio says so when it opens
        }
        FeynDiagram.toText(ds);
        for (FeynDiagram d : ds.subList(0, Math.min(ds.size(), 24))) {
            if (opening) {
                return;
            }
            FeynCheck.analyze(d);
            FeynPainter.image(FeynGeometry.of(d), 60, false);
        }
        FeynTemplates.all();
    }

    /** The fonts of the studio's first screen drawn once, as Swing measures and paints them on this screen. */
    static void fonts() {
        for (AffineTransform t : scales()) {
            final Graphics2D g = screenLike(t);
            try {
                for (Font f : List.of(CreoLook.ui(11f, false), CreoLook.ui(12f, false), CreoLook.ui(12f, true),
                    CreoLook.ui(13f, false), CreoLook.ui(13f, true), new Font(Font.MONOSPACED, Font.PLAIN, 12))) {
                    if (opening) {
                        return;
                    }
                    g.setFont(f);
                    g.drawString(GLYPHS, 0, 30);
                }
            } finally {
                g.dispose();
            }
        }
    }

    /** Letters with a mark on them laid out once: Java's complex-text layout, slow the first time only. */
    static void marked() {
        for (AffineTransform t : scales()) {
            final Graphics2D g = screenLike(t);
            try {
                final Font small = CreoLook.ui(11f, false);
                new TextLayout(MARKED, small, g.getFontRenderContext()).draw(g, 0, 30);
                g.setFont(small);
                g.drawString(MARKED, 0, 30);
            } finally {
                g.dispose();
            }
        }
    }

    /**
     * The scales Swing draws text at here: unscaled, as it measures text for layout, and the screen's own when the screen is
     * scaled (125 %, 150 %...), as it paints it. Each its own glyphs.
     */
    private static List<AffineTransform> scales() {
        final AffineTransform screen = GraphicsEnvironment.getLocalGraphicsEnvironment().getDefaultScreenDevice()
            .getDefaultConfiguration().getDefaultTransform();
        return screen.isIdentity() ? List.of(new AffineTransform()) : List.of(new AffineTransform(), screen);
    }

    /** Somewhere to draw as Swing does here: with the screen's antialiasing of text (LCD needs an opaque image), at a scale. */
    private static Graphics2D screenLike(AffineTransform scale) {
        final Graphics2D g = new BufferedImage(1600, 64, BufferedImage.TYPE_INT_RGB).createGraphics();
        if (Toolkit.getDefaultToolkit().getDesktopProperty("awt.font.desktophints") instanceof Map<?, ?> hints) {
            g.addRenderingHints(hints);
        }
        g.transform(scale);
        return g;
    }
}
