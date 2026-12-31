/*
 * SK's Minecraft Launcher
 * Copyright (C) 2010-2014 Albert Pham <http://www.sk89q.com> and contributors
 * Please see LICENSE.txt for license information.
 */

package com.skcraft.launcher.dialog;

import com.skcraft.launcher.swing.LinedBoxPanel;
import com.skcraft.launcher.swing.SwingHelper;
import com.skcraft.launcher.util.SharedLocale;
import lombok.Getter;
import lombok.Setter;

import javax.swing.*;
import java.awt.*;
import java.awt.event.ActionEvent;
import java.awt.event.ActionListener;
import java.io.PrintWriter;
import java.util.concurrent.TimeUnit;

import static com.skcraft.launcher.util.SharedLocale.tr;

/**
 * A version of the console window that can manage a process.
 */
public class ProcessConsoleFrame extends ConsoleFrame {

    /** The game saves its world before it ends, and that can take a while. */
    private static final int KILL_GRACE_SECONDS = 30;

    private JButton killButton;
    private JButton minimizeButton;
    private TrayIcon trayIcon;
    private final JPanel endPanel = new JPanel(new BorderLayout(0, 4));
    private final JLabel endLabel = new JLabel();
    private final JLabel reportLabel = new JLabel();

    @Getter private Process process;
    @Getter @Setter private boolean killOnClose;
    @Getter private int lastExitCode = 0;
    @Getter private boolean userKilled = false;
    @Getter private boolean closed = false;
    /** Called once when the player closes the window. */
    @Setter private Runnable closeAction;

    private PrintWriter processOut;

    /**
     * Create a new instance of the frame.
     *
     * @param numLines the number of log lines
     * @param colorEnabled whether color is enabled in the log
     */
    public ProcessConsoleFrame(int numLines, boolean colorEnabled) {
        super(SharedLocale.tr("console.title"), numLines, colorEnabled);
        processOut = new PrintWriter(
                getMessageLog().getOutputStream(new Color(0, 0, 255)), true);
        initComponents();
        updateComponents();
    }

    /**
     * Track the given process.
     *
     * @param process the process
     */
    public synchronized void setProcess(Process process) {
        try {
            Process lastProcess = this.process;
            if (lastProcess != null) {
                lastExitCode = lastProcess.exitValue();
                processOut.println(tr("console.processEndCode", lastExitCode));
            }
        } catch (IllegalThreadStateException e) {
        }

        if (process != null) {
            processOut.println(SharedLocale.tr("console.attachedToProcess"));
        }

        this.process = process;

        SwingUtilities.invokeLater(new Runnable() {
            public void run() {
                updateComponents();
            }
        });
    }

    private synchronized boolean hasProcess() {
        return process != null;
    }

    @Override
    protected void performClose() {
        if (hasProcess()) {
            if (killOnClose) {
                performKill();
            }
        }

        if (trayIcon != null) {
            SystemTray.getSystemTray().remove(trayIcon);
        }

        super.performClose();
        closed = true;

        Runnable action = closeAction;
        closeAction = null;
        if (action != null) {
            action.run();
        }
    }

    /**
     * Show above the log how the game ended, and bring the window back if it
     * was hidden.
     *
     * @param message a sentence for the player
     */
    public void showEnd(String message) {
        endLabel.setText(message);
        endPanel.setVisible(true);
        closed = false;
        setExtendedState(getExtendedState() & ~ICONIFIED);
        reshow();
        toFront();
    }

    /**
     * Show what becomes of the crash report. Can be called from any thread.
     *
     * @param message a sentence for the player
     */
    public void setReportState(final String message) {
        SwingUtilities.invokeLater(() -> reportLabel.setText(message));
    }

    private void performKill() {
        // The tray menu still offers this after the game has ended
        if (!hasProcess() || !confirmKill()) {
            return;
        }

        synchronized (this) {
            if (hasProcess()) {
                // A user-requested kill exits nonzero; remember it so the crash
                // reporter does not treat a force close as a crash.
                userKilled = true;
                process.destroy();
                forceAfterGrace(process);
                setProcess(null);
            }
        }

        updateComponents();
    }

    /**
     * On a Mac destroy() only asks politely, and a game that hangs while it shuts down never answers.
     */
    private static void forceAfterGrace(final Process process) {
        Thread thread = new Thread(() -> {
            try {
                if (!process.waitFor(KILL_GRACE_SECONDS, TimeUnit.SECONDS)) {
                    process.destroyForcibly();
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }, "MCJE-ForceClose");
        thread.setDaemon(true);
        thread.start();
    }

    protected void initComponents() {
        killButton = new JButton(SharedLocale.tr("console.forceClose"));
        minimizeButton = new JButton(); // Text set later

        LinedBoxPanel buttonsPanel = getButtonsPanel();
        buttonsPanel.addGlue();
        buttonsPanel.addElement(killButton);
        buttonsPanel.addElement(minimizeButton);

        endLabel.setFont(endLabel.getFont().deriveFont(Font.BOLD, 16f));
        endLabel.setForeground(new Color(0xFF7F00));
        endPanel.setBorder(BorderFactory.createEmptyBorder(2, 10, 10, 10));
        endPanel.add(endLabel, BorderLayout.NORTH);
        endPanel.add(reportLabel, BorderLayout.CENTER);
        endPanel.setVisible(false);

        JPanel topPanel = new JPanel(new BorderLayout());
        topPanel.add(buttonsPanel, BorderLayout.NORTH);
        topPanel.add(endPanel, BorderLayout.CENTER);
        add(topPanel, BorderLayout.NORTH);

        killButton.addActionListener(new ActionListener() {
            @Override
            public void actionPerformed(ActionEvent e) {
                performKill();
            }
        });

        minimizeButton.addActionListener(new ActionListener() {
            @Override
            public void actionPerformed(ActionEvent e) {
                contextualClose();
            }
        });
        
        if (!setupTrayIcon()) {
            minimizeButton.setEnabled(true);
        }
    }

    private boolean setupTrayIcon() {
        if (!SystemTray.isSupported()) {
            return false;
        }

        trayIcon = new TrayIcon(getTrayRunningIcon());
        trayIcon.setImageAutoSize(true);
        trayIcon.setToolTip(SharedLocale.tr("console.trayTooltip"));

        trayIcon.addActionListener(new ActionListener() {
            @Override
            public void actionPerformed(ActionEvent e) {
                reshow();
            }
        });
       
        PopupMenu popup = new PopupMenu();
        MenuItem item;

        popup.add(item = new MenuItem(SharedLocale.tr("console.trayTitle")));
        item.setEnabled(false);

        popup.add(item = new MenuItem(SharedLocale.tr("console.tray.showWindow")));
        item.addActionListener(new ActionListener() {
            @Override
            public void actionPerformed(ActionEvent e) {
                reshow();
            }
        });

        popup.add(item = new MenuItem(SharedLocale.tr("console.tray.forceClose")));
        item.addActionListener(new ActionListener() {
            @Override
            public void actionPerformed(ActionEvent e) {
                performKill();
            }
        });
       
        trayIcon.setPopupMenu(popup);
       
        try {
            SystemTray tray = SystemTray.getSystemTray();
            tray.add(trayIcon);
            return true;
        } catch (AWTException e) {
        }
        
        return false;
    }

    private synchronized void updateComponents() {
        Image icon = hasProcess() ? getTrayRunningIcon() : getTrayClosedIcon();

        killButton.setEnabled(hasProcess());

        if (!hasProcess() || trayIcon == null) {
            minimizeButton.setText(SharedLocale.tr("console.closeWindow"));
        } else {
            minimizeButton.setText(SharedLocale.tr("console.hideWindow"));
        }

        if (trayIcon != null) {
            trayIcon.setImage(icon);
        }

        setIconImage(icon);
    }

    private synchronized void contextualClose() {
        if (!hasProcess() || trayIcon == null) {
            performClose();
        } else {
            minimize();
        }

        updateComponents();
    }

    private boolean confirmKill() {
        if (System.getProperty("skcraftLauncher.killWithoutConfirm", "false").equalsIgnoreCase("true")) {
            return true;
        } else {
            return SwingHelper.confirmDialog(this,  SharedLocale.tr("console.confirmKill"), SharedLocale.tr("console.confirmKillTitle"));
        }
    }

    private void minimize() {
        setVisible(false);
    }

    private void reshow() {
        setVisible(true);
        requestFocus();
    }

}
