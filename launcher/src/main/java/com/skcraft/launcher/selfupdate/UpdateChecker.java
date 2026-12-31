/*
 * SK's Minecraft Launcher
 * Copyright (C) 2010-2014 Albert Pham <http://www.sk89q.com> and contributors
 * Please see LICENSE.txt for license information.
 */

package com.skcraft.launcher.selfupdate;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.skcraft.launcher.Launcher;
import com.skcraft.launcher.util.HttpRequest;
import lombok.NonNull;
import lombok.extern.java.Log;

import java.io.ByteArrayOutputStream;
import java.net.URL;
import java.util.concurrent.Callable;

/**
 * A worker that checks for an update to the launcher. The version that is out is returned
 * if it is newer than this one, otherwise null.
 */
@Log
public class UpdateChecker implements Callable<LatestVersionInfo> {

    private static final int LARGEST_ANSWER = 64 * 1024;

    private final Launcher launcher;

    public UpdateChecker(@NonNull Launcher launcher) {
        this.launcher = launcher;
    }

    @Override
    public LatestVersionInfo call() throws Exception {
        UpdateChecker.log.info("Checking for update...");

        URL url = HttpRequest.url(launcher.getProperties().getProperty("selfUpdateUrl"));
        ByteArrayOutputStream answer = new ByteArrayOutputStream();
        SelfUpdater.download(url, answer, LARGEST_ANSWER, null);

        LatestVersionInfo versionInfo = new ObjectMapper().readValue(answer.toByteArray(), LatestVersionInfo.class);
        ComparableVersion current = new ComparableVersion(launcher.getVersion());
        ComparableVersion latest = new ComparableVersion(versionInfo.getVersion());

        UpdateChecker.log.info("Latest version is " + latest + ", while current is " + current);

        if (latest.compareTo(current) >= 1) {
            UpdateChecker.log.info("Update available at " + versionInfo.getUrl());
            return versionInfo;
        } else {
            UpdateChecker.log.info("No update required.");
            return null;
        }
    }

}
