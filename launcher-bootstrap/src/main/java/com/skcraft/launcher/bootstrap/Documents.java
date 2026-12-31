/*
 * SK's Minecraft Launcher
 * Copyright (C) 2010-2014 Albert Pham <http://www.sk89q.com> and contributors
 * Please see LICENSE.txt for license information.
 */

package com.skcraft.launcher.bootstrap;

import lombok.extern.java.Log;

import javax.swing.filechooser.FileSystemView;
import java.io.File;
import java.util.logging.Level;

/**
 * The Documents folder as Windows reports it, which is the one inside OneDrive on many PCs.
 */
@Log
public final class Documents {

    private Documents() {
    }

    public static File find() {
        try {
            return FileSystemView.getFileSystemView().getDefaultDirectory();
        } catch (Throwable t) {
            log.log(Level.WARNING, "Failed to find the Documents folder", t);
            return null;
        }
    }

}
