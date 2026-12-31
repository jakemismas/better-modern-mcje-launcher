/*
 * SK's Minecraft Launcher
 * Copyright (C) 2010-2014 Albert Pham <http://www.sk89q.com> and contributors
 * Please see LICENSE.txt for license information.
 */

package com.skcraft.launcher.install;

import com.google.common.io.Files;
import com.skcraft.launcher.Launcher;
import lombok.NonNull;
import lombok.extern.java.Log;

import java.io.File;
import java.io.IOException;

/**
 * Writes a small file during the install phase, so that it only appears
 * once everything that it refers to is there.
 */
@Log
public class FileWrite implements InstallTask {

    private final byte[] data;
    private final File to;

    public FileWrite(@NonNull byte[] data, @NonNull File to) {
        this.data = data;
        this.to = to;
    }

    @Override
    public void execute(Launcher launcher) throws Exception {
        log.info("Writing " + to.getAbsolutePath());
        to.getParentFile().mkdirs();
        File temp = new File(to.getParentFile(), to.getName() + ".new");
        Files.write(data, temp);
        new FileMover(temp, to).execute(launcher);
    }

    @Override
    public double getProgress() {
        return -1;
    }

    @Override
    public String getStatus() {
        return null;
    }

    @Override
    public String toString() {
        return to.getName();
    }

}
