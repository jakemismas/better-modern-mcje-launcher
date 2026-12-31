/*
 * SK's Minecraft Launcher
 * Copyright (C) 2010-2014 Albert Pham <http://www.sk89q.com> and contributors
 * Please see LICENSE.txt for license information.
 */

package com.skcraft.launcher.bootstrap;

import org.json.simple.JSONObject;
import org.json.simple.JSONValue;

import java.io.File;
import java.io.IOException;
import java.net.URL;
import java.util.List;

/**
 * What latest.json says about the published launcher. The fields size and sha256 may be missing.
 */
public class LatestVersion {

    private static final int QUICK_TIMEOUT = 5000;

    private final URL url;
    private final long size;
    private final String sha256;

    private LatestVersion(URL url, long size, String sha256) {
        this.url = url;
        this.size = size;
        this.sha256 = sha256;
    }

    public static LatestVersion parse(String data) throws IOException {
        Object object = JSONValue.parse(data);
        Object rawUrl = object instanceof JSONObject ? ((JSONObject) object).get("url") : null;
        if (rawUrl == null) {
            throw new IOException("Update URL did not return a valid result - got:\n\n" + data);
        }

        Object size = ((JSONObject) object).get("size");
        Object sha256 = ((JSONObject) object).get("sha256");
        return new LatestVersion(new URL(rawUrl.toString().trim()),
                size instanceof Number ? ((Number) size).longValue() : -1,
                sha256 != null ? sha256.toString().trim() : null);
    }

    public URL getUrl() {
        return url;
    }

    /** Refuses a file that is not the published one. */
    public void verify(File file) throws IOException {
        if (size >= 0 && file.length() != size) {
            throw new IOException("The downloaded file has " + file.length() + " bytes instead of " + size);
        }
        if (sha256 != null && !sha256.equalsIgnoreCase(BootstrapUtils.sha256(file))) {
            throw new IOException("The downloaded file does not have the checksum " + sha256);
        }
    }

    /**
     * Whether the published launcher is certainly none of the given files.
     */
    public boolean isOtherThan(List<LauncherBinary> binaries) throws IOException {
        long size = this.size;
        if (sha256 == null && size < 0) {
            HttpRequest request = HttpRequest.request("HEAD", url).timeout(QUICK_TIMEOUT, QUICK_TIMEOUT);
            try {
                size = request.execute().expectResponseCode(200).getContentLength();
            } finally {
                request.close();
            }
            if (size < 0) {
                return false;
            }
        }

        for (LauncherBinary binary : binaries) {
            File file = binary.getPath();
            if (sha256 != null ? sha256.equalsIgnoreCase(BootstrapUtils.sha256(file)) : file.length() == size) {
                return false;
            }
        }
        return true;
    }

    /**
     * @param quick whether to give up after a few seconds without an answer
     */
    public static LatestVersion fetch(URL latestUrl, boolean quick) throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.get(latestUrl);
        if (quick) {
            request.timeout(QUICK_TIMEOUT, QUICK_TIMEOUT);
        }
        return parse(request
                .execute()
                .expectResponseCode(200)
                .returnContent()
                .asString("UTF-8"));
    }

}
