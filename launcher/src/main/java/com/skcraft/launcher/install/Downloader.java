/*
 * SK's Minecraft Launcher
 * Copyright (C) 2010-2014 Albert Pham <http://www.sk89q.com> and contributors
 * Please see LICENSE.txt for license information.
 */

package com.skcraft.launcher.install;

import com.skcraft.concurrency.ProgressObservable;

import java.io.File;
import java.net.URL;
import java.util.List;


public interface Downloader extends ProgressObservable {

    File download(List<URL> urls, String key, long size, String name);

    File download(URL url, String key, long size, String name);

    /**
     * Download a file with a known fingerprint. A file with other contents is never handed out.
     *
     * @param hash the SHA-1 of the file, or null if it is not known
     */
    File download(List<URL> urls, String key, long size, String name, String hash);
}
