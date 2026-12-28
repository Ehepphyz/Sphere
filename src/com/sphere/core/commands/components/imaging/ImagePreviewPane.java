package com.sphere.core.commands.components.imaging;

import javax.swing.BorderFactory;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.SwingUtilities;
import javax.swing.SwingWorker;
import javax.swing.Timer;
import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.GraphicsConfiguration;
import java.awt.event.ComponentAdapter;
import java.awt.event.ComponentEvent;
import java.awt.geom.AffineTransform;
import java.awt.image.BufferedImage;
import java.io.File;

/**
 * A quick look at an image without opening the editor: the picture on a
 * transparency ground, its size, and its weight on disk.
 *
 * Reading happens off the event thread, so hovering a folder full of large
 * files never freezes the explorer. The picture is read at the size it is shown
 * at, in the display's own pixels, and again once the pane has changed size, so
 * that the text in it stays as sharp as the room allows.
 */
public final class ImagePreviewPane extends JPanel {
    private static final long serialVersionUID = 1L;

    /** The side it asks for, and reads at until something has given it a size. */
    private static final int MAX_SIDE = 320;

    /** A picture as it was read: reduced to the room it had, and its own size. */
    private record Reading(BufferedImage image, int width, int height) {
    }

    private final Thumbnail thumbnail = new Thumbnail();
    private final JLabel caption = new JLabel();
    private final JLabel detail = new JLabel();

    private File current;
    /** Date and size of the file shown, so the same name written again is read again. */
    private String currentStamp;
    private transient SwingWorker<Reading, Void> worker;
    private transient Reading shown;
    /** Waits for a resize to end before the picture is read again. */
    private final Timer settle = new Timer(200, e -> refit());

    public ImagePreviewPane() {
        setLayout(new BorderLayout(0, 6));
        setBackground(ImagingTheme.panel());
        setBorder(BorderFactory.createEmptyBorder(8, 8, 8, 8));

        caption.setFont(ImagingTheme.uiFont(Font.BOLD, 11f));
        caption.setForeground(ImagingTheme.text());
        detail.setFont(ImagingTheme.uiFont(Font.PLAIN, 10f));
        detail.setForeground(ImagingTheme.subduedText());

        ImagingTheme.Surface labels = ImagingTheme.panelOf(new BorderLayout());
        labels.add(caption, BorderLayout.NORTH);
        labels.add(detail, BorderLayout.SOUTH);

        add(thumbnail, BorderLayout.CENTER);
        add(labels, BorderLayout.SOUTH);
        settle.setRepeats(false);
        thumbnail.addComponentListener(new ComponentAdapter() {
            @Override
            public void componentResized(ComponentEvent e) {
                settle.restart();
            }
        });
        clear();
    }

    @Override
    protected void paintComponent(java.awt.Graphics graphics) {
        java.awt.Graphics2D g = (java.awt.Graphics2D) graphics.create();
        try {
            g.setColor(ImagingTheme.panel());
            g.fillRect(0, 0, getWidth(), getHeight());
        } finally {
            g.dispose();
        }
    }

    public void clear() {
        current = null;
        currentStamp = null;
        shown = null;
        thumbnail.set(null);
        caption.setText("No image selected");
        detail.setText(" ");
        repaint();
    }

    /** Shows `file`, or clears the pane when it is not an image. */
    public void show(File file) {
        if (file == null || !ImageFileIO.isImage(file)) {
            clear();
            return;
        }
        // A ROOT canvas redrawn is written again under the same name: only the
        // same name with the same date and size is the picture already shown.
        final String stamp = file.lastModified() + ":" + file.length();
        if (file.equals(current) && stamp.equals(currentStamp)) {
            return;
        }
        current = file;
        currentStamp = stamp;
        caption.setText(file.getName());
        detail.setText("reading...");
        shown = null;
        thumbnail.set(null);
        repaint();
        read(file);
    }

    private void read(File file) {
        if (worker != null && !worker.isDone()) {
            worker.cancel(true);
        }
        final Dimension room = thumbnail.room();
        worker = new SwingWorker<>() {
            @Override
            protected Reading doInBackground() {
                return reading(file, room);
            }

            @Override
            protected void done() {
                if (isCancelled() || !file.equals(current)) {
                    return;
                }
                Reading r = null;
                try {
                    r = get();
                } catch (Exception ignored) {
                    // A file that cannot be decoded simply shows no preview.
                }
                shown = r;
                thumbnail.set(r == null ? null : r.image());
                detail.setText(describe(file, r));
                repaint();
            }
        };
        worker.execute();
    }

    /** The picture reduced to a room in pixels; a drawing in vectors is drawn at that size. */
    private static Reading reading(File file, Dimension room) {
        final BufferedImage whole = ImageFileIO.readPreview(file,
            vector(file) ? Math.max(room.width, room.height) : Integer.MAX_VALUE);
        if (whole == null) {
            return null;
        }
        final int w = whole.getWidth();
        final int h = whole.getHeight();
        final double fit = Math.min(1, Math.min((double) room.width / w, (double) room.height / h));
        return new Reading(ImageFileIO.scaleToFit(whole, Math.max(1, (int) Math.round(fit * Math.max(w, h)))), w, h);
    }

    /** Reads the picture again when the room it has now asks for another size of it. */
    private void refit() {
        if (current == null || shown == null) {
            return;
        }
        final Dimension room = thumbnail.room();
        final double fit = Math.min((double) room.width / shown.width(), (double) room.height / shown.height());
        final double wanted = shown.width() * (vector(current) ? fit : Math.min(1, fit));
        if (Math.abs(wanted - shown.image().getWidth()) > 1.5) {
            read(current);
        }
    }

    private static boolean vector(File file) {
        return "svg".equals(ImageFileIO.extension(file.getName()));
    }

    private static String describe(File file, Reading image) {
        StringBuilder sb = new StringBuilder();
        if (image != null) {
            sb.append(image.width()).append(" x ").append(image.height());
            if (vector(file)) {
                sb.append(" preview, vector");
            }
            sb.append("   ");
        }
        final long bytes = file.length();
        if (bytes < 1024) {
            sb.append(bytes).append(" B");
        } else if (bytes < 1024 * 1024) {
            sb.append(Math.round(bytes / 1024.0)).append(" KB");
        } else {
            sb.append(String.format(java.util.Locale.ROOT, "%.1f MB", bytes / 1048576.0));
        }
        return sb.toString();
    }

    /** Opens the shown file in the full editor. */
    public void openInEditor() {
        if (current != null) {
            SwingUtilities.invokeLater(() -> com.sphere.ui.ImageEditorFrame.show(current));
        }
    }

    public File getFile() {
        return current;
    }

    private static final class Thumbnail extends JComponent {
        private static final long serialVersionUID = 1L;

        private transient BufferedImage image;

        Thumbnail() {
            setPreferredSize(new Dimension(MAX_SIDE, MAX_SIDE));
        }

        void set(BufferedImage image) {
            this.image = image;
            repaint();
        }

        /** The room a picture has, in the display's pixels: 1.25 of them to a unit on a display at 125 %. */
        Dimension room() {
            if (getWidth() <= 8 || getHeight() <= 8) {
                return new Dimension(MAX_SIDE, MAX_SIDE);
            }
            final GraphicsConfiguration gc = getGraphicsConfiguration();
            final AffineTransform t = gc == null ? new AffineTransform() : gc.getDefaultTransform();
            return new Dimension(Math.max(1, (int) Math.round((getWidth() - 8) * t.getScaleX())),
                                 Math.max(1, (int) Math.round((getHeight() - 8) * t.getScaleY())));
        }

        @Override
        protected void paintComponent(Graphics graphics) {
            Graphics2D g = (Graphics2D) graphics.create();
            try {
                final int w = getWidth();
                final int h = getHeight();
                g.setColor(ImagingTheme.canvasGround());
                g.fillRect(0, 0, w, h);

                if (image != null) {
                    final double scale = Math.min((double) (w - 8) / image.getWidth(),
                                                  (double) (h - 8) / image.getHeight());
                    final int dw = Math.max(1, (int) Math.round(image.getWidth() * scale));
                    final int dh = Math.max(1, (int) Math.round(image.getHeight() * scale));
                    final int x = (w - dw) / 2;
                    final int y = (h - dh) / 2;

                    Graphics2D ground = (Graphics2D) g.create(x, y, dw, dh);
                    try {
                        ImageDocument.paintChecker(ground, dw, dh, 10);
                    } finally {
                        ground.dispose();
                    }
                    ImageDocument.applyQuality(g);
                    final AffineTransform t = g.getTransform();
                    if (Math.abs(dw * t.getScaleX() - image.getWidth()) < 2
                        && Math.abs(dh * t.getScaleY() - image.getHeight()) < 2) {
                        // Read at this very size: pixel on pixel, nothing blurred.
                        g.setTransform(new AffineTransform());
                        g.drawImage(image, (int) Math.round(t.getTranslateX() + x * t.getScaleX()),
                                    (int) Math.round(t.getTranslateY() + y * t.getScaleY()), null);
                        g.setTransform(t);
                    } else {
                        g.drawImage(image, x, y, dw, dh, null);
                    }
                    g.setColor(ImagingTheme.border());
                    g.drawRect(x, y, dw - 1, dh - 1);
                }
                g.setColor(ImagingTheme.border());
                g.drawRect(0, 0, w - 1, h - 1);
            } finally {
                g.dispose();
            }
        }
    }
}
