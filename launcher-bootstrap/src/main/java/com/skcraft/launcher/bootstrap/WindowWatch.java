/*
 * SK's Minecraft Launcher
 * Copyright (C) 2010-2014 Albert Pham <http://www.sk89q.com> and contributors
 * Please see LICENSE.txt for license information.
 */

package com.skcraft.launcher.bootstrap;

import lombok.extern.java.Log;

import javax.swing.*;
import java.awt.*;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;

/**
 * Waits until the main window of the launcher is really there. Launchers before 4.9.0 do not note this themselves, so
 * without this watch a good 4.8.5 could not be told apart from a broken version.
 */
@Log
public class WindowWatch implements Runnable {

    private static final long GIVE_UP_AFTER = TimeUnit.MINUTES.toNanos(10);

    private final Runnable whenOpen;

    public WindowWatch(Runnable whenOpen) {
        this.whenOpen = whenOpen;
    }

    public void start() {
        Thread thread = new Thread(this, "Launcher window watch");
        thread.setDaemon(true);
        thread.start();
    }

    @Override
    public void run() {
        long start = System.nanoTime();
        try {
            while (System.nanoTime() - start < GIVE_UP_AFTER) {
                Thread.sleep(500);
                // Asking the event thread before a window is there would keep a launcher alive that failed to open one
                if (isWindowShowing() && isEventThreadAlive()) {
                    whenOpen.run();
                    return;
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Throwable t) {
            log.log(Level.WARNING, "Failed to watch for the launcher window", t);
        }
    }

    private static boolean isWindowShowing() {
        for (Frame frame : Frame.getFrames()) {
            if (frame.isShowing() && frame.getClass().getName().endsWith("LauncherFrame")) {
                return true;
            }
        }
        return false;
    }

    private static boolean isEventThreadAlive() throws Exception {
        final boolean[] showing = new boolean[1];
        SwingUtilities.invokeAndWait(new Runnable() {
            @Override
            public void run() {
                showing[0] = isWindowShowing();
            }
        });
        return showing[0];
    }

}
