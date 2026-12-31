/*
 * SK's Minecraft Launcher
 * Copyright (C) 2010-2014 Albert Pham <http://www.sk89q.com> and contributors
 * Please see LICENSE.txt for license information.
 */

package com.skcraft.launcher.persistence;

import com.google.common.io.ByteSink;
import com.google.common.io.Files;
import lombok.extern.java.Log;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.StandardCopyOption;
import java.util.logging.Level;

/**
 * Replaces a file only once the new contents are completely on the disk, so that a crash
 * leaves either the old or the new file, but never a damaged one.
 */
@Log
class SafeFileSink extends ByteSink {

    private static final String BACKUP_SUFFIX = ".bak";
    private static final String TEMP_SUFFIX = ".new";
    private static final long OLD_TEMP_AGE = 1000 * 60 * 10;
    private static final int TRIES = 10;
    private static final int PAUSE = 50;

    private final File file;
    private final boolean keepBackup;

    /**
     * @param file the file
     * @param keepBackup true to write the same contents to a second file as well
     */
    SafeFileSink(File file, boolean keepBackup) {
        this.file = file.getAbsoluteFile();
        this.keepBackup = keepBackup;
    }

    /**
     * Get the file that holds the second copy.
     */
    static File getBackup(File file) {
        return new File(file.getAbsoluteFile().getParentFile(), file.getName() + BACKUP_SUFFIX);
    }

    @Override
    public OutputStream openStream() throws IOException {
        return new ByteArrayOutputStream() {
            private boolean closed;

            @Override
            public void close() throws IOException {
                if (!closed) {
                    closed = true;
                    save(toByteArray());
                }
            }
        };
    }

    private void save(byte[] data) throws IOException {
        synchronized (SafeFileSink.class) {
            file.getParentFile().mkdirs();
            deleteOldTemps();

            if (replace(file, data)) {
                if (keepBackup) {
                    saveBackup(data);
                }
            } else {
                // Something holds on to the file. The backup goes first, because
                // from here on a crash can damage the file itself.
                if (keepBackup) {
                    saveBackup(data);
                }
                Files.write(data, file);
            }
        }
    }

    private void saveBackup(byte[] data) {
        File backup = getBackup(file);
        try {
            if (!replace(backup, data)) {
                Files.write(data, backup);
            }
        } catch (IOException e) {
            // Better no backup than one that still knows what the player has removed
            backup.delete();
            log.log(Level.WARNING, "Failed to write " + backup, e);
        }
    }

    /**
     * @return false if the file cannot be replaced
     */
    private static boolean replace(File target, byte[] data) throws IOException {
        File temp;
        try {
            // A second launcher may be saving at the same time
            temp = File.createTempFile(target.getName() + ".", TEMP_SUFFIX, target.getParentFile());
        } catch (IOException e) {
            log.log(Level.WARNING, "Failed to create a file beside " + target, e);
            return false;
        }

        try {
            try (FileOutputStream out = new FileOutputStream(temp)) {
                out.write(data);
                out.getFD().sync();
            }
            return move(temp, target);
        } finally {
            temp.delete();
        }
    }

    private static boolean move(File temp, File target) {
        for (int i = 0; ; i++) {
            try {
                try {
                    java.nio.file.Files.move(temp.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE);
                } catch (AtomicMoveNotSupportedException e) {
                    java.nio.file.Files.move(temp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING);
                }
                return true;
            } catch (IOException e) {
                // A virus scanner that has just looked at the file lets go of it soon
                if (i >= TRIES || !pause()) {
                    log.log(Level.WARNING, "Failed to replace " + target, e);
                    return false;
                }
            }
        }
    }

    private static boolean pause() {
        try {
            Thread.sleep(PAUSE);
            return true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    /**
     * Remove what a crash has left behind.
     */
    private void deleteOldTemps() {
        File[] temps = file.getParentFile().listFiles((dir, name) ->
                name.startsWith(file.getName() + ".") && name.endsWith(TEMP_SUFFIX));
        if (temps != null) {
            for (File temp : temps) {
                if (temp.lastModified() < System.currentTimeMillis() - OLD_TEMP_AGE) {
                    temp.delete();
                }
            }
        }
    }

}
