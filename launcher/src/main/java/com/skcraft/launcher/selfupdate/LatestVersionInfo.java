/*
 * SK's Minecraft Launcher
 * Copyright (C) 2010-2014 Albert Pham <http://www.sk89q.com> and contributors
 * Please see LICENSE.txt for license information.
 */

package com.skcraft.launcher.selfupdate;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import lombok.Data;

import java.net.URL;

@Data
@JsonIgnoreProperties(ignoreUnknown = true)
public class LatestVersionInfo {

    private static final long LARGEST_SIZE = 200 * 1024 * 1024;

    private String version;
    private URL url;
    private boolean packed;
    private long size;
    private String sha256;

    /**
     * Check whether everything is there that is needed to tell a good file from a bad one.
     *
     * @return true if the update can be installed safely
     */
    public boolean isComplete() {
        return url != null && size > 0 && size <= LARGEST_SIZE
                && version != null && version.matches("[0-9A-Za-z._-]{1,40}")
                && sha256 != null && sha256.matches("[0-9A-Fa-f]{64}");
    }

}
