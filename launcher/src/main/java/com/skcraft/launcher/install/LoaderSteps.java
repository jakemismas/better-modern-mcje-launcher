/*
 * SK's Minecraft Launcher
 * Copyright (C) 2010-2014 Albert Pham <http://www.sk89q.com> and contributors
 * Please see LICENSE.txt for license information.
 */

package com.skcraft.launcher.install;

import com.skcraft.launcher.persistence.Persistence;
import com.skcraft.launcher.util.FileUtils;
import lombok.Data;
import lombok.NonNull;
import lombok.extern.java.Log;

import java.io.File;
import java.io.IOException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.logging.Level;

/**
 * Remembers which mod loader steps have been completed for an instance, with the
 * fingerprints of all files that a step reads and writes. A step whose files are all
 * unchanged does not have to run again.
 */
@Log
public class LoaderSteps {

    public static final String FILE_NAME = "loader_steps.json";

    private final File file;
    private final State state;

    public LoaderSteps(@NonNull File file) {
        this.file = file;
        this.state = Persistence.read(file, State.class);
    }

    public boolean isDone(@NonNull String key, @NonNull List<File> files) throws IOException {
        Map<String, String> known = state.getSteps().get(key);
        return known != null && !known.isEmpty() && known.equals(fingerprints(files));
    }

    public void markDone(@NonNull String key, @NonNull List<File> files) throws IOException {
        Map<String, String> found = fingerprints(files);

        if (found != null) {
            state.getSteps().put(key, found);
        } else {
            state.getSteps().remove(key);
        }

        try {
            Persistence.write(file, state);
        } catch (IOException e) {
            log.log(Level.WARNING, "Failed to write " + file.getAbsolutePath(), e);
        }
    }

    /**
     * @return the fingerprints, or null if one of the paths is not a file, because then
     * nothing can be said about the result of the step
     */
    private static Map<String, String> fingerprints(List<File> files) throws IOException {
        Map<String, String> result = new HashMap<String, String>();
        for (File file : files) {
            if (!file.isFile()) {
                return null;
            }
            result.put(file.getPath(), FileUtils.getShaHash(file));
        }
        return result;
    }

    @Data
    public static class State {
        private Map<String, Map<String, String>> steps = new HashMap<String, Map<String, String>>();
    }

}
