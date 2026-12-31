/*
 * SK's Minecraft Launcher
 * Copyright (C) 2010-2014 Albert Pham <http://www.sk89q.com> and contributors
 * Please see LICENSE.txt for license information.
 */

package com.skcraft.launcher.bootstrap;

import lombok.Getter;
import lombok.extern.java.Log;

import java.io.File;
import java.io.FileFilter;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.logging.Level;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Log
public class LauncherBinary implements Comparable<LauncherBinary> {

    public static final Pattern PATTERN = Pattern.compile("^([0-9]{1,18})\\.jar(\\.pack)?$");
    /** Beside the jar as soon as its window has opened once. The launcher writes it too. */
    private static final String OPENED = ".ok";
    /** Beside the jar until then: how often it was started. */
    private static final String STARTS = ".starts";
    private static final int CHANCES = 2;

    @Getter
    private final File path;
    @Getter
    private final long time;
    private final boolean packed;

    public LauncherBinary(File path) {
        this.path = path;
        String name = path.getName();
        Matcher m = PATTERN.matcher(name);
        if (!m.matches()) {
            throw new IllegalArgumentException("Invalid filename: " + path);
        }
        time = Long.parseLong(m.group(1));
        packed = m.group(2) != null;
    }

    public File getExecutableJar() throws PackedJarException {
        if (packed) {
            log.warning("Launcher binary " + path.getAbsolutePath() + " is a pack200 file, which is " +
                    "no longer supported.");

            throw new PackedJarException("Cannot unpack .jar.pack files!");
        } else {
            return path;
        }
    }

    @Override
    public int compareTo(LauncherBinary o) {
        if (time > o.time) {
            return -1;
        } else if (time < o.time) {
            return 1;
        } else {
            if (packed && !o.packed) {
                return 1;
            } else if (!packed && o.packed) {
                return -1;
            } else {
                return 0;
            }
        }
    }

    public void remove() {
        if (path.delete()) {
            beside(OPENED).delete();
            beside(STARTS).delete();
        }
    }

    private File beside(String extension) {
        return new File(path.getParentFile(), path.getName() + extension);
    }

    public boolean hasOpened() {
        return beside(OPENED).isFile();
    }

    public void markOpened() {
        if (!hasOpened()) {
            write(OPENED, "opened");
        }
        if (hasOpened()) {
            beside(STARTS).delete();
        }
    }

    /** Whether it has had its chances and no window was seen. That is a reason to try another one, not to delete it. */
    public boolean hasFailed() {
        return !hasOpened() && getStarts() >= CHANCES;
    }

    public void countStart() {
        if (!hasOpened()) {
            write(STARTS, String.valueOf(Math.min(getStarts(), CHANCES) + 1));
        }
    }

    private int getStarts() {
        File file = beside(STARTS);
        if (file.exists()) {
            try {
                return Math.max(0, Integer.parseInt(BootstrapUtils.readFile(file).trim()));
            } catch (IOException e) {
                log.log(Level.WARNING, "Failed to read " + file, e);
            } catch (NumberFormatException e) {
                log.warning("Ignoring the damaged " + file);
            }
        }
        return 0;
    }

    private void write(String extension, String text) {
        try {
            BootstrapUtils.writeFile(beside(extension), text);
        } catch (IOException e) {
            // Read-only or full disk: without the files the newest launcher is started, as it always was
            log.log(Level.WARNING, "Failed to write " + beside(extension), e);
        }
    }

    /**
     * The order in which to try them: the newest, unless it has failed. Then the newest one that has opened before,
     * then those that still have a chance, then the failed ones.
     */
    public static List<LauncherBinary> inStartOrder(List<LauncherBinary> binaries) {
        List<LauncherBinary> order = new ArrayList<LauncherBinary>(binaries);
        Collections.sort(order);
        if (order.isEmpty()) {
            return order;
        }

        LauncherBinary newest = order.get(0);
        List<LauncherBinary> failed = new ArrayList<LauncherBinary>();
        List<LauncherBinary> opened = new ArrayList<LauncherBinary>();
        for (LauncherBinary binary : order) {
            if (binary.hasOpened()) {
                opened.add(binary);
            } else if (binary.hasFailed()) {
                failed.add(binary);
            }
        }

        order.removeAll(opened);
        order.removeAll(failed);
        order.addAll(0, opened);
        order.addAll(failed);

        if (!failed.contains(newest)) {
            order.remove(newest);
            order.add(0, newest);
        }
        return order;
    }

    public static class Filter implements FileFilter {
        @Override
        public boolean accept(File file) {
            return file.isFile() && LauncherBinary.PATTERN.matcher(file.getName()).matches();
        }
    }

    public static class PackedJarException extends Exception {
        public PackedJarException(String message) {
            super(message);
        }
    }
}
