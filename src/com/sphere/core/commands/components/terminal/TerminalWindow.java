package com.sphere.core.commands.components.terminal;

import javax.swing.*;
import java.awt.*;

public final class TerminalWindow extends JFrame {
    private static final long serialVersionUID = 1L;

    public TerminalWindow(String shellCommand) {
        super("Terminal Window");
        com.sphere.utils.IconManager.applyAppIcon(this);

        setDefaultCloseOperation(JFrame.DISPOSE_ON_CLOSE);
        setSize(900, 600);
        setLocationRelativeTo(null);

        // CRITICAL: ensure full stretch
        setLayout(new BorderLayout());

        TerminalPanel panel = new TerminalPanel(shellCommand);
        add(panel, BorderLayout.CENTER);

        // Clean shutdown
        addWindowListener(new java.awt.event.WindowAdapter() {
            @Override
            public void windowClosed(java.awt.event.WindowEvent e) {
                panel.getEngine().stop();
            }
        });
    }
}

