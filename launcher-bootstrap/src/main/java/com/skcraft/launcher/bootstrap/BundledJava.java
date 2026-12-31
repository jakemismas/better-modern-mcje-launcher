/*
 * SK's Minecraft Launcher
 * Copyright (C) 2010-2014 Albert Pham <http://www.sk89q.com> and contributors
 * Please see LICENSE.txt for license information.
 */

package com.skcraft.launcher.bootstrap;

import lombok.extern.java.Log;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.channels.FileLock;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;

/**
 * Copies the Java of the installation into the data folder of the launcher.
 */
@Log
public final class BundledJava {

    private BundledJava() {
    }

    /** Setups up to 1.0.0 had the files of bin directly in jre, where nothing can use them. */
    public static boolean isUsable(File jre) {
        boolean windows = System.getProperty("os.name").toLowerCase().contains("win");
        return new File(jre, windows ? "bin/java.exe" : "bin/java").isFile() && new File(jre, "lib/modules").isFile();
    }

    /**
     * Puts a copy at the target unless a usable one is there. The target only ever appears complete, also when the PC is
     * switched off in between.
     */
    public static void copy(File source, File target) throws IOException {
        if (!isUsable(source) || isUsable(target)) {
            return;
        }

        File part = new File(target.getParentFile(), target.getName() + ".part");
        RandomAccessFile lockFile = new RandomAccessFile(new File(target.getParentFile(), target.getName() + ".lock"), "rw");
        try {
            FileLock lock = lockFile.getChannel().tryLock();
            if (lock == null || isUsable(target)) {
                return; // A second launcher that was started at the same time does it or has done it
            }

            log.info("Copying bundled JRE to " + target.getAbsolutePath());
            delete(part);
            try {
                copyDirectory(source.toPath(), part.toPath());
                delete(target);
                Files.move(part.toPath(), target.toPath());
            } catch (IOException e) {
                delete(part);
                throw e;
            }
            log.info("Bundled JRE copied successfully");
        } finally {
            BootstrapUtils.closeQuietly(lockFile);
        }
    }

    private static void copyDirectory(final Path source, final Path target) throws IOException {
        Files.walkFileTree(source, new SimpleFileVisitor<Path>() {
            @Override
            public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) throws IOException {
                Files.createDirectories(target.resolve(source.relativize(dir)));
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                Files.copy(file, target.resolve(source.relativize(file)));
                return FileVisitResult.CONTINUE;
            }
        });
    }

    private static void delete(File dir) throws IOException {
        if (!dir.exists()) {
            return;
        }

        Files.walkFileTree(dir.toPath(), new SimpleFileVisitor<Path>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                Files.delete(file);
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult postVisitDirectory(Path visited, IOException e) throws IOException {
                if (e != null) throw e;
                Files.delete(visited);
                return FileVisitResult.CONTINUE;
            }
        });
    }

}
