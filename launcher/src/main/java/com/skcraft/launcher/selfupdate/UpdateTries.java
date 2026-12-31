/*
 * SK's Minecraft Launcher
 * Copyright (C) 2010-2014 Albert Pham <http://www.sk89q.com> and contributors
 * Please see LICENSE.txt for license information.
 */

package com.skcraft.launcher.selfupdate;

import lombok.extern.java.Log;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.Properties;
import java.util.logging.Level;

/**
 * Remembers how often each version was tried today, because a version that cannot be installed must not make the
 * launcher download and restart for ever. The file has one line per version: "4.9.1=2026-12-31 2". A file that was
 * started without opening its window has a line too, with its sha256: "e9ed...=failed 1".
 */
@Log
class UpdateTries {

    private static final int TRIES_PER_DAY = 2;
    private static final int FAILED_STARTS = 2;
    private static final String FAILED = "failed ";

    private final File file;

    UpdateTries(File file) {
        this.file = file;
    }

    /**
     * Count one more try.
     *
     * @param version the version that is about to be tried
     * @return false if this version was tried often enough today
     * @throws IOException if the try cannot be remembered, in which case there must not be one
     */
    boolean countTry(String version) throws IOException {
        String today = new SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).format(new Date());
        Properties known = read();
        Properties kept = new Properties();
        for (String name : known.stringPropertyNames()) {
            if (getFailedStarts(known, name) > 0) {
                kept.setProperty(name, known.getProperty(name));
                continue;
            }
            String[] entry = known.getProperty(name).split(" ");
            // A day in the future means that the clock was put back. The tries still count, from today on.
            if (entry.length == 2 && entry[0].matches("[0-9]{4}-[0-9]{2}-[0-9]{2}")
                    && entry[1].matches("[0-9]{1,3}") && entry[0].compareTo(today) >= 0) {
                kept.setProperty(name, today + " " + entry[1]);
            }
        }

        String entry = kept.getProperty(version);
        int tries = entry == null ? 0 : Integer.parseInt(entry.split(" ")[1]);
        boolean allowed = tries < TRIES_PER_DAY;
        if (allowed) {
            kept.setProperty(version, today + " " + (tries + 1));
        }
        write(kept);
        if (!kept.equals(read())) {
            throw new IOException("Cannot remember the update tries in " + file);
        }
        return allowed;
    }

    /**
     * Check whether there is a try left today, without counting it.
     */
    boolean canTry(String version) {
        String[] entry = read().getProperty(version, "").split(" ");
        String today = new SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).format(new Date());
        return entry.length != 2 || !entry[1].matches("[0-9]{1,3}") || entry[0].compareTo(today) < 0
                || Integer.parseInt(entry[1]) < TRIES_PER_DAY;
    }

    /**
     * Remember that a file was started and did not open its window.
     */
    void countFailedStart(String sha256) throws IOException {
        String name = sha256.toLowerCase(Locale.ROOT);
        Properties known = read();
        known.setProperty(name, FAILED + Math.min(getFailedStarts(known, name) + 1, FAILED_STARTS));
        write(known);
    }

    /**
     * Check whether a file has failed so often that it must not be installed again.
     */
    boolean hasFailed(String sha256) {
        return getFailedStarts(read(), sha256.toLowerCase(Locale.ROOT)) >= FAILED_STARTS;
    }

    private static int getFailedStarts(Properties known, String name) {
        String entry = known.getProperty(name, "");
        return name.length() == 64 && entry.matches(FAILED + "[0-9]") ? Integer.parseInt(entry.substring(FAILED.length())) : 0;
    }

    private Properties read() {
        Properties properties = new Properties();
        if (file.isFile()) {
            try (InputStream in = Files.newInputStream(file.toPath())) {
                properties.load(in);
            } catch (Exception e) {
                log.log(Level.WARNING, "Ignoring the damaged file " + file, e);
                properties.clear();
            }
        }
        return properties;
    }

    private void write(Properties properties) throws IOException {
        File temp = new File(file.getPath() + ".tmp");
        try (OutputStream out = Files.newOutputStream(temp.toPath())) {
            properties.store(out, null);
        }
        Files.move(temp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING);
    }

}
