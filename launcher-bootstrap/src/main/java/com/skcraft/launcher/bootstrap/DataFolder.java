/*
 * SK's Minecraft Launcher
 * Copyright (C) 2010-2014 Albert Pham <http://www.sk89q.com> and contributors
 * Please see LICENSE.txt for license information.
 */

package com.skcraft.launcher.bootstrap;

import lombok.extern.java.Log;
import org.json.simple.JSONObject;
import org.json.simple.JSONValue;

import java.io.File;
import java.io.IOException;
import java.util.logging.Level;

/**
 * Decides once where packs and settings live on Windows: in LOCALAPPDATA, or still in the Documents folder that start
 * programs from before 2025-12-29 used. The answer is written down, so that it never changes later on its own.
 */
@Log
public final class DataFolder {

    private static final String CHOICE_FILE = "data-folder.txt";
    private static final String LOCAL = "local";

    private DataFolder() {
    }

    public static File choose(File local, String folderName) {
        File choiceFile = new File(local, CHOICE_FILE);
        String choice = readChoice(choiceFile);

        if (LOCAL.equals(choice)) {
            return local;
        }

        File old = getOldFolder(local, folderName);

        if (choice != null) {
            File chosen = new File(choice);
            // Windows moves Documents when OneDrive is switched on or off, the packs move along
            if (!hasPacks(chosen) && old != null && hasPacks(old)) {
                chosen = old;
                writeChoice(choiceFile, chosen.getAbsolutePath());
            }
            if (chosen.isDirectory() || chosen.mkdirs()) {
                return chosen;
            }
            log.warning("Data folder " + chosen + " is not available");
            return local;
        }

        if (old != null && !hasPacks(local) && hasPacks(old)) {
            log.info("Keeping the data folder of the earlier installation: " + old);
            writeChoice(choiceFile, old.getAbsolutePath());
            return old;
        }

        writeChoice(choiceFile, LOCAL);
        return local;
    }

    private static File getOldFolder(File local, String folderName) {
        // When LOCALAPPDATA was pointed somewhere else on purpose, the Documents of the player are none of our business
        if (!local.toPath().toAbsolutePath().startsWith(System.getProperty("user.home"))) {
            return null;
        }

        File documents = Documents.find();
        return documents != null ? new File(documents, folderName) : null;
    }

    static boolean hasPacks(File dataFolder) {
        File[] dirs = new File(dataFolder, "instances").listFiles();
        if (dirs != null) {
            for (File dir : dirs) {
                if (dir.isDirectory() && isPack(dir)) {
                    return true;
                }
            }
        }
        return false;
    }

    /** An installation that was cancelled leaves a folder too, but nothing in it that a player would miss. */
    private static boolean isPack(File dir) {
        File content = new File(dir, "minecraft");
        if (hasFiles(new File(content, "saves"))) {
            return true;
        }

        try {
            Object info = JSONValue.parse(BootstrapUtils.readFile(new File(dir, "instance.json")));
            if (info instanceof JSONObject) {
                return Boolean.TRUE.equals(((JSONObject) info).get("installed"));
            }
        } catch (IOException e) {
            log.log(Level.INFO, "No readable instance.json in " + dir);
        }

        return hasFiles(content);
    }

    private static boolean hasFiles(File dir) {
        String[] names = dir.list();
        return names != null && names.length > 0;
    }

    private static String readChoice(File file) {
        try {
            String choice = BootstrapUtils.readFile(file).trim();
            if (choice.equals(LOCAL) || new File(choice).isAbsolute() && choice.indexOf('\0') < 0) {
                return choice;
            }
            log.warning("Ignoring the damaged " + file);
        } catch (IOException e) {
            // Not written yet
        }
        return null;
    }

    private static void writeChoice(File file, String choice) {
        try {
            file.getParentFile().mkdirs();
            BootstrapUtils.writeFile(file, choice);
        } catch (IOException e) {
            log.log(Level.WARNING, "Failed to write " + file, e);
        }
    }

}
