/*
 * SK's Minecraft Launcher
 * Copyright (C) 2010-2014 Albert Pham <http://www.sk89q.com> and contributors
 * Please see LICENSE.txt for license information.
 */

package com.skcraft.launcher.ui;

import javax.swing.*;
import java.awt.*;
import java.awt.event.ActionListener;

/**
 * One line of text on a dark bar, with a button if there is something to do.
 */
public class NoticeBar extends JPanel {

    private static final Color BACKGROUND = new Color(30, 30, 30, 230);
    private static final Color BORDER = new Color(100, 100, 100, 230);

    private final JLabel label = new JLabel();
    private final MinecraftPlayButton button;

    public NoticeBar(String buttonText, ActionListener action) {
        super(new FlowLayout(FlowLayout.LEFT, 12, 6));
        setOpaque(false);
        setVisible(false);

        label.setForeground(Color.WHITE);
        label.setFont(UIFontManager.getUIFont(Font.PLAIN, 14f));
        add(label);

        button = new MinecraftPlayButton(buttonText) {
            @Override
            public Dimension getPreferredSize() {
                return new Dimension(getFontMetrics(getFont()).stringWidth(getText()) + 32, 32);
            }
        };
        button.setFont(UIFontManager.getUIFont(Font.BOLD, 14f));
        button.addActionListener(action);
        add(button);
    }

    /**
     * Change what the bar says.
     *
     * @param text the text, or null to hide the bar
     * @param withButton true to offer the button
     */
    public void setNotice(String text, boolean withButton) {
        label.setText(text);
        button.setVisible(withButton);
        setVisible(text != null);
    }

    @Override
    protected void paintComponent(Graphics g) {
        g.setColor(BACKGROUND);
        g.fillRect(0, 0, getWidth(), getHeight());
        g.setColor(BORDER);
        g.drawRect(0, 0, getWidth() - 1, getHeight() - 1);
    }

}
