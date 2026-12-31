/*
 * SK's Minecraft Launcher
 * Copyright (C) 2010-2014 Albert Pham <http://www.sk89q.com> and contributors
 * Please see LICENSE.txt for license information.
 */

package com.skcraft.launcher.crashreport;

import lombok.extern.java.Log;

import java.io.Closeable;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.text.ParseException;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Keeps reports on disk until they have arrived, so that neither a slow line
 * nor a closed launcher loses them. The file name holds everything the object
 * key is made of.
 */
@Log
final class ReportStore {

    private static final int MAX_KEPT = 5;
    private static final long MAX_AGE_MS = TimeUnit.DAYS.toMillis(14);
    private static final String UNFINISHED = ".part";

    // The key parts never contain "~", see CrashReporter.sanitize
    private static final Pattern NAME = Pattern.compile(
            "(\\d{4}-\\d\\d-\\d\\d_\\d\\d-\\d\\d-\\d\\d)-([A-Za-z0-9-]+)~([A-Za-z0-9._-]+)~([A-Za-z0-9._-]+)\\.zip");

    private final File dir;

    ReportStore(File dir) {
        this.dir = dir;
    }

    static String nameFor(Date time, String suffix, String uuid, String instance) {
        return timeFormat().format(time) + "-" + suffix + "~" + uuid + "~" + instance + ".zip";
    }

    static String keyFor(String name) {
        Matcher m = NAME.matcher(name);
        if (!m.matches()) {
            throw new IllegalArgumentException("Not a report: " + name);
        }
        return "crashes/" + m.group(3) + "/" + m.group(4) + "/" + m.group(1) + "-" + m.group(2) + ".zip";
    }

    private static SimpleDateFormat timeFormat() {
        SimpleDateFormat format = new SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", Locale.ROOT);
        format.setTimeZone(TimeZone.getTimeZone("UTC"));
        return format;
    }

    /**
     * Write a report to disk. The result is already claimed.
     */
    Claim save(String name, byte[] bundle) throws IOException {
        Files.createDirectories(dir.toPath());
        Path target = dir.toPath().resolve(name);
        Path unfinished = dir.toPath().resolve(name + UNFINISHED);

        FileChannel channel = FileChannel.open(unfinished, StandardOpenOption.CREATE,
                StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE);
        try {
            // Taken before the file gets its real name, so that a launcher starting right now leaves it alone
            lock(channel);
            ByteBuffer buffer = ByteBuffer.wrap(bundle);
            while (buffer.hasRemaining()) {
                channel.write(buffer);
            }
            channel.force(true);
            Files.move(unfinished, target, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException | RuntimeException e) {
            channel.close();
            Files.deleteIfExists(unfinished);
            throw e;
        }

        prune();
        return new Claim(target, channel);
    }

    /**
     * Get the names of the kept reports, oldest first, after dropping those
     * that are too old or too many.
     */
    List<String> prune() {
        String[] found = dir.list();
        List<String> names = new ArrayList<>();
        long now = System.currentTimeMillis();

        if (found != null) {
            for (String name : found) {
                if (NAME.matcher(name).matches()) {
                    if (now - timeOf(name) > MAX_AGE_MS) {
                        drop(name);
                    } else {
                        names.add(name);
                    }
                } else if (name.endsWith(UNFINISHED)
                        && now - new File(dir, name).lastModified() > TimeUnit.DAYS.toMillis(1)) {
                    drop(name);
                }
            }
        }

        // The name begins with the time
        Collections.sort(names);
        while (names.size() > MAX_KEPT) {
            drop(names.remove(0));
        }
        return names;
    }

    private static long timeOf(String name) {
        try {
            return timeFormat().parse(name.substring(0, 19)).getTime();
        } catch (ParseException e) {
            return 0;
        }
    }

    private void drop(String name) {
        try {
            Files.deleteIfExists(dir.toPath().resolve(name));
        } catch (IOException e) {
            log.log(Level.WARNING, "Failed to delete old report " + name, e);
        }
    }

    /**
     * Reserve a kept report for sending.
     *
     * @return the claim, or null if another launcher has it or already sent it
     */
    Claim claim(String name) throws IOException {
        Path path = dir.toPath().resolve(name);
        FileChannel channel;
        try {
            channel = FileChannel.open(path, StandardOpenOption.READ, StandardOpenOption.WRITE);
        } catch (IOException e) {
            if (!Files.exists(path)) {
                return null;
            }
            throw e;
        }

        // The other launcher may have finished between opening and locking
        if (!lock(channel) || !Files.exists(path)) {
            channel.close();
            return null;
        }
        return new Claim(path, channel);
    }

    private static boolean lock(FileChannel channel) {
        try {
            FileLock lock = channel.tryLock();
            return lock != null;
        } catch (OverlappingFileLockException e) {
            return false;
        } catch (IOException e) {
            // A drive without file locks: sending a report twice is better than never
            return true;
        }
    }

    /**
     * A report that no other launcher touches until this is closed.
     */
    static final class Claim implements Closeable {
        private final Path path;
        private final FileChannel channel;

        private Claim(Path path, FileChannel channel) {
            this.path = path;
            this.channel = channel;
        }

        byte[] read() throws IOException {
            ByteBuffer buffer = ByteBuffer.allocate((int) channel.size());
            while (buffer.hasRemaining()) {
                if (channel.read(buffer, buffer.position()) < 0) {
                    throw new FileNotFoundException("Report ends early: " + path);
                }
            }
            return buffer.array();
        }

        void delete() throws IOException {
            Files.deleteIfExists(path);
        }

        @Override
        public void close() {
            try {
                channel.close();
            } catch (IOException e) {
                log.log(Level.WARNING, "Failed to let go of report " + path, e);
            }
        }
    }
}
