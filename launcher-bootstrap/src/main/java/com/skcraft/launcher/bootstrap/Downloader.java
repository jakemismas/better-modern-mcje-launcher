/*
 * SK's Minecraft Launcher
 * Copyright (C) 2010-2014 Albert Pham <http://www.sk89q.com> and contributors
 * Please see LICENSE.txt for license information.
 */

package com.skcraft.launcher.bootstrap;

import com.skcraft.launcher.Bootstrap;
import lombok.extern.java.Log;

import javax.swing.*;
import java.io.File;
import java.io.IOException;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;
import java.util.logging.Level;

import static com.skcraft.launcher.bootstrap.BootstrapUtils.checkInterrupted;
import static com.skcraft.launcher.bootstrap.SharedLocale.tr;

@Log
public class Downloader implements Runnable, ProgressObservable {

    private final Bootstrap bootstrap;
    private final List<LauncherBinary> existing;
    private DownloadFrame dialog;
    private HttpRequest httpRequest;
    private Thread thread;

    public Downloader(Bootstrap bootstrap, List<LauncherBinary> existing) {
        this.bootstrap = bootstrap;
        this.existing = existing;
    }

    @Override
    public void run() {
        this.thread = Thread.currentThread();

        List<LauncherBinary> binaries = existing;
        try {
            binaries = new ArrayList<LauncherBinary>(existing);
            binaries.add(download());
        } catch (InterruptedException e) {
            log.log(Level.WARNING, "Interrupted");
            System.exit(0);
        } catch (Throwable t) {
            log.log(Level.WARNING, "Failed to download launcher", t);
            if (existing.isEmpty()) {
                SwingHelper.showErrorDialog(null, tr("errors.failedDownloadError"), tr("errorTitle"), t);
                System.exit(0);
            }
        }

        try {
            bootstrap.launchExisting(binaries, false);
        } catch (Throwable t) {
            log.log(Level.WARNING, "Failed to start launcher", t);
            SwingHelper.showErrorDialog(null, tr("errors.bootstrapError"), tr("errorTitle"), t);
            System.exit(0);
        }
    }

    private LauncherBinary download() throws Exception {
        SwingUtilities.invokeAndWait(new Runnable() {
            @Override
            public void run() {
                Bootstrap.setSwingLookAndFeel();
                dialog = new DownloadFrame(Downloader.this);
                dialog.setVisible(true);
                dialog.setDownloader(Downloader.this);
            }
        });

        URL updateUrl = bootstrap.getLatestUrl();

        log.info("Reading update URL " + updateUrl + "...");

        try {
            LatestVersion latest = LatestVersion.fetch(updateUrl, false);
            URL url = latest.getUrl();

            checkInterrupted();

            // The highest number counts as the newest, also when the clock of the PC was set back
            long time = System.currentTimeMillis();
            for (LauncherBinary binary : existing) {
                time = Math.max(time, binary.getTime() + 1);
            }

            File finalFile = new File(bootstrap.getBinariesDir(), time + ".jar");
            File tempFile = new File(finalFile.getParentFile(), finalFile.getName() + ".tmp");

            log.info("Downloading " + url + " to " + tempFile.getAbsolutePath());

            httpRequest = HttpRequest.get(url);
            httpRequest
                    .execute()
                    .expectResponseCode(200)
                    .saveContent(tempFile);
            latest.verify(tempFile);

            finalFile.delete();
            if (!tempFile.renameTo(finalFile)) {
                throw new IOException("Failed to rename " + tempFile + " to " + finalFile);
            }

            return new LauncherBinary(finalFile);
        } finally {
            SwingUtilities.invokeLater(new Runnable() {
                @Override
                public void run() {
                    dialog.setDownloader(null);
                    dialog.dispose();
                }
            });
        }
    }

    public void cancel() {
        thread.interrupt();
    }

    public String getStatus() {
        HttpRequest httpRequest = this.httpRequest;
        if (httpRequest != null) {
            double progress = httpRequest.getProgress();
            if (progress >= 0) {
                return String.format(tr("downloader.progressStatus"), progress * 100);
            }
        }

        return tr("downloader.status");
    }

    @Override
    public double getProgress() {
        HttpRequest httpRequest = this.httpRequest;
        return httpRequest != null ? httpRequest.getProgress() : -1;
    }
}
