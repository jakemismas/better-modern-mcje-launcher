/*
 * SK's Minecraft Launcher
 * Copyright (C) 2010-2014 Albert Pham <http://www.sk89q.com> and contributors
 * Please see LICENSE.txt for license information.
 */

package com.skcraft.launcher.selfupdate;

import com.skcraft.launcher.Launcher;
import lombok.extern.java.Log;

import java.awt.Window;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.io.File;
import java.nio.file.Files;
import java.util.Map;
import java.util.TreeMap;
import java.util.logging.Level;

/**
 * The file "1767000000000.jar.ok" beside "1767000000000.jar". It says that this version has really shown its window
 * on this computer. The start program and a launcher that hands over to a newer version rely on it.
 */
@Log
public final class OpenMark {

    private static final String SUFFIX = ".ok";
    /** Written by start programs from 4.9.0 on: how often this version was started without a window being seen. */
    private static final String STARTS_SUFFIX = ".starts";
    private static final int CHANCES = 2;
    /** Names a file in which a restarted launcher writes which version has opened its window. */
    static final String ANSWER_VARIABLE = "MCJE_RESTART_ANSWER";

    private OpenMark() {
    }

    /**
     * Get the file this launcher runs from.
     *
     * @param binariesDir the folder the start program picks launchers from
     * @return the file, or null if this launcher does not run from a numbered file in that folder
     */
    public static File getOwnFile(File binariesDir) {
        try {
            File file = new File(OpenMark.class.getProtectionDomain().getCodeSource().getLocation().toURI())
                    .getCanonicalFile();
            if (file.getName().matches("[0-9]+\\.jar") && file.getParentFile().equals(binariesDir.getCanonicalFile())) {
                return file;
            }
        } catch (Exception e) {
            log.log(Level.WARNING, "Cannot tell which file the launcher runs from", e);
        }
        return null;
    }

    /**
     * Check whether the version in the given file has ever opened its window on this computer.
     */
    static boolean isWritten(File jar) {
        return new File(jar.getPath() + SUFFIX).exists();
    }

    /**
     * Check whether the start program has given up on the version in the given file.
     */
    static boolean hasFailed(File jar) {
        File starts = new File(jar.getPath() + STARTS_SUFFIX);
        try {
            return !isWritten(jar) && starts.isFile()
                    && Integer.parseInt(new String(Files.readAllBytes(starts.toPath()), "UTF-8").trim()) >= CHANCES;
        } catch (Exception e) {
            log.log(Level.WARNING, "Ignoring the damaged file " + starts, e);
            return false;
        }
    }

    static void deleteStarts(File jar) {
        new File(jar.getPath() + STARTS_SUFFIX).delete();
    }

    public static void writeWhenOpened(Window window, final Launcher launcher) {
        window.addWindowListener(new WindowAdapter() {
            @Override
            public void windowOpened(WindowEvent e) {
                write(launcher.getLauncherBinariesDir(), launcher.getVersion());
            }
        });
    }

    private static void write(File binariesDir, String version) {
        File own = getOwnFile(binariesDir);
        if (own == null) {
            return;
        }

        String answer = System.getenv(ANSWER_VARIABLE);
        if (answer != null) {
            try {
                Files.write(new File(answer).toPath(), own.getName().getBytes("UTF-8"));
            } catch (Exception e) {
                log.log(Level.WARNING, "Cannot answer the launcher that has started this one", e);
            }
        }

        try {
            for (String name : list(binariesDir).keySet()) {
                File jar = new File(binariesDir, name.substring(0, name.length() - SUFFIX.length()));
                if (!jar.exists()) {
                    new File(binariesDir, name).delete();
                }
            }
            Files.write(new File(binariesDir, own.getName() + SUFFIX).toPath(), version.getBytes("UTF-8"));
        } catch (Exception e) {
            log.log(Level.WARNING, "Cannot note that the window has opened", e);
        }
    }

    /**
     * List the marks of the versions above the running one with the time each was written, to notice when one of them
     * has opened its window.
     */
    public static Map<String, Long> listNewer(File binariesDir) {
        Map<String, Long> marks = list(binariesDir);
        File own = getOwnFile(binariesDir);
        if (own != null) {
            for (String name : list(binariesDir).keySet()) {
                if (SelfUpdater.getNumber(name.substring(0, name.length() - SUFFIX.length()))
                        <= SelfUpdater.getNumber(own.getName())) {
                    marks.remove(name);
                }
            }
        }
        return marks;
    }

    private static Map<String, Long> list(File binariesDir) {
        Map<String, Long> marks = new TreeMap<String, Long>();
        File[] files = binariesDir.listFiles();
        if (files != null) {
            for (File file : files) {
                if (file.getName().matches("[0-9]+\\.jar\\" + SUFFIX)) {
                    marks.put(file.getName(), file.lastModified());
                }
            }
        }
        return marks;
    }

}
