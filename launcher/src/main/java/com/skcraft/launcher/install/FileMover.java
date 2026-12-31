/*
 * SK's Minecraft Launcher
 * Copyright (C) 2010-2014 Albert Pham <http://www.sk89q.com> and contributors
 * Please see LICENSE.txt for license information.
 */

package com.skcraft.launcher.install;

import com.skcraft.launcher.Launcher;
import com.skcraft.launcher.LauncherException;
import com.skcraft.launcher.util.Environment;
import com.skcraft.launcher.util.Platform;
import lombok.NonNull;
import lombok.extern.java.Log;

import java.io.File;
import java.io.IOException;
import java.nio.file.AccessDeniedException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.logging.Level;
import java.util.regex.Pattern;

import static com.skcraft.launcher.util.SharedLocale.tr;

@Log
public class FileMover implements InstallTask {

    private static final int TRIES = 6;
    private static final long PAUSE = 1000;
    private static final Pattern FORBIDDEN_NAME = Pattern.compile("(?i)(nul|con|prn|aux|com[0-9]|lpt[0-9])([. ].*)?");

    private final File from;
    private final File to;

    public FileMover(@NonNull File from, @NonNull File to) {
        this.from = from;
        this.to = to;
    }

    @Override
    public void execute(Launcher launcher) throws Exception {
        log.log(Level.INFO, "Moving to {0} (from {1})...", new Object[]{to.getAbsoluteFile(), from.getName()});
        move(from, to);
    }

    /**
     * Move a file and replace what is there. Windows refuses that while a program has one of
     * the two files open, which often is a virus scanner that needs only a moment.
     */
    static void move(File from, File to) throws LauncherException, InterruptedException {
        to.getParentFile().mkdirs();

        for (int i = 1; ; i++) {
            try {
                replace(from.toPath(), to.toPath());
                return;
            } catch (InvalidPathException e) {
                log.log(Level.WARNING, "This system does not allow the name of " + to + ", leaving it out", e);
                from.delete();
                return;
            } catch (IOException e) {
                if (!from.exists()) {
                    throw new LauncherException(e, tr("installer.fileVanished", to.getName()));
                }
                if (isForbiddenName(to)) {
                    log.log(Level.WARNING, "Windows does not allow the name of " + to + ", leaving it out", e);
                    from.delete();
                    return;
                }
                failOrWait(e, to, i);
            }
        }
    }

    private static void replace(Path from, Path to) throws IOException {
        try {
            Files.move(from, to, StandardCopyOption.ATOMIC_MOVE);
            return;
        } catch (AtomicMoveNotSupportedException ignored) {
        } catch (AccessDeniedException e) {
            // Windows lets nobody replace an open file, but a running game allows that its mods are
            // deleted. That is only safe once it is certain that the new file can be moved.
            Path probe = from.resolveSibling(from.getFileName() + ".ready");
            Files.move(from, probe, StandardCopyOption.ATOMIC_MOVE);
            Files.move(probe, from, StandardCopyOption.ATOMIC_MOVE);
        }

        Files.move(from, to, StandardCopyOption.REPLACE_EXISTING);
    }

    /**
     * Rename a file or folder that is in the way of the pack.
     */
    public static void moveAside(File file) throws LauncherException, InterruptedException {
        File aside = new File(file.getParentFile(), file.getName() + ".old");
        for (int i = 2; aside.exists(); i++) {
            aside = new File(file.getParentFile(), file.getName() + ".old" + i);
        }

        log.info(file + " is in the way of the pack, renaming it to " + aside.getName());
        move(file, aside);
    }

    /**
     * Delete a file, with the same patience.
     */
    public static void delete(File file) throws LauncherException, InterruptedException {
        for (int i = 1; ; i++) {
            try {
                Files.deleteIfExists(file.toPath());
                return;
            } catch (InvalidPathException e) {
                log.log(Level.WARNING, "This system does not allow the name of " + file + ", it can't be there", e);
                return;
            } catch (IOException e) {
                if (isForbiddenName(file)) {
                    log.log(Level.WARNING, "Windows does not allow the name of " + file + ", it can't be there", e);
                    return;
                }
                failOrWait(e, file, i);
            }
        }
    }

    /**
     * Packs that were put together with a command line tool often contain a file "nul". Newer versions of
     * Windows allow some of these names, so this is only a reason to go on after an error.
     */
    private static boolean isForbiddenName(File file) {
        if (Environment.getInstance().getPlatform() != Platform.WINDOWS) {
            return false;
        }

        for (Path part : file.toPath()) {
            if (FORBIDDEN_NAME.matcher(part.toString()).matches() || part.toString().length() > 255) {
                return true;
            }
        }
        return false;
    }

    private static void failOrWait(IOException e, File file, int tries) throws LauncherException, InterruptedException {
        log.log(Level.WARNING, "Can't replace or delete " + file + " (try " + tries + ")", e);

        if (tries >= TRIES) {
            throw new LauncherException(e, tr("installer.fileInUse", file.getName()));
        }

        if (file.exists() && !file.canWrite()) {
            file.setWritable(true);
        } else {
            Thread.sleep(PAUSE);
        }
    }

    @Override
    public double getProgress() {
        return -1;
    }

    @Override
    public String getStatus() {
        return tr("installer.movingFile", from, to);
    }

}
