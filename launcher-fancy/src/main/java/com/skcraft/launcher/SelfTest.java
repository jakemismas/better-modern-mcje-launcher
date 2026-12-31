/*
 * SK's Minecraft Launcher
 * Copyright (C) 2010-2014 Albert Pham <http://www.sk89q.com> and contributors
 * Please see LICENSE.txt for license information.
 */

package com.skcraft.launcher;

import com.skcraft.launcher.skin.LauncherLookAndFeel;

import javax.swing.*;
import java.awt.event.ComponentEvent;
import java.awt.event.ComponentListener;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import java.net.URL;
import java.net.URLConnection;
import java.net.URLStreamHandler;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.List;

/**
 * Builds the main window without showing it, so that the version that is running can find out whether this one would
 * open, before it puts it in place: --self-test RESULTFILE --dir EMPTYFOLDER. Exit code 0 and "ok VERSION" in the
 * file mean yes.
 *
 * <p>Launchers that are already out look for a class of this name before they start a new version. Never rename or
 * move it, or they will refuse every later update.</p>
 */
final class SelfTest {

    private static final String OPTION = "--self-test";
    private static final int TIME_LIMIT = 45000;

    private SelfTest() {
    }

    /**
     * Runs the test and ends the program, if the arguments ask for it.
     *
     * @param args the arguments of the program
     * @return false if no test was asked for
     */
    static boolean run(String[] args) {
        final List<String> list = Arrays.asList(args);
        if (!list.contains(OPTION)) {
            return false;
        }

        // Has to be set before the first window class is loaded, otherwise a Mac shows an icon in the Dock
        System.setProperty("apple.awt.UIElement", "true");
        endAfterTimeLimit();

        try {
            Launcher.setupLogger();
            forbidNetwork();
            final File result = new File(list.get(list.indexOf(OPTION) + 1));
            final File dir = new File(list.get(list.indexOf("--dir") + 1));
            if (!list.contains("--dir") || !dir.isDirectory() || dir.list().length > 0) {
                throw new IOException("The self test needs an empty folder");
            }

            SwingUtilities.invokeLater(new Runnable() {
                @Override
                public void run() {
                    // All in one event, and the end right after it: whatever the window wants to do later (load the
                    // pack list, show an error) never gets its turn
                    try {
                        String version = buildWindow(dir);
                        Files.write(result.toPath(), ("ok " + version).getBytes("UTF-8"));
                        Runtime.getRuntime().halt(0);
                    } catch (Throwable t) {
                        fail(t);
                    }
                }
            });
        } catch (Throwable t) {
            fail(t);
        }
        return true;
    }

    private static String buildWindow(File dir) throws Exception {
        FancyLauncher.setUpLookAndFeel();
        if (!(UIManager.getLookAndFeel() instanceof LauncherLookAndFeel)) {
            throw new IllegalStateException("The launcher's own look could not be loaded");
        }

        Launcher launcher = Launcher.createFromArguments(
                new String[]{"--dir", dir.getAbsolutePath(), "--bootstrap-version", "1"});
        Instance pack = new Instance();
        pack.setName("self-test");
        pack.setDir(new File(dir, "self-test"));
        launcher.getInstances().getInstances().add(pack);

        JFrame frame = new FancyLauncherFrame(launcher);
        frame.addNotify();
        frame.validate();
        // The window lays itself out when it hears of its size, which would be too late here
        for (ComponentListener listener : frame.getComponentListeners()) {
            listener.componentResized(new ComponentEvent(frame, ComponentEvent.COMPONENT_RESIZED));
        }
        frame.validate();
        frame.getRootPane().printAll(new BufferedImage(
                frame.getWidth(), frame.getHeight(), BufferedImage.TYPE_INT_RGB).createGraphics());
        return launcher.getVersion();
    }

    private static void fail(Throwable t) {
        try {
            t.printStackTrace();
        } finally {
            Runtime.getRuntime().halt(1);
        }
    }

    private static void endAfterTimeLimit() {
        Thread thread = new Thread("self-test-limit") {
            @Override
            public void run() {
                try {
                    Thread.sleep(TIME_LIMIT);
                } catch (InterruptedException ignored) {
                }
                Runtime.getRuntime().halt(2);
            }
        };
        thread.setDaemon(true);
        thread.start();
    }

    private static void forbidNetwork() {
        URL.setURLStreamHandlerFactory(protocol -> !protocol.startsWith("http") ? null : new URLStreamHandler() {
            @Override
            protected URLConnection openConnection(URL url) throws IOException {
                throw new IOException("No network in the self test: " + url);
            }
        });
    }

}
