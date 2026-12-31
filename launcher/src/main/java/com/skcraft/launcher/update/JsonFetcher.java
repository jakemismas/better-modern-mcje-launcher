/*
 * SK's Minecraft Launcher
 * Copyright (C) 2010-2014 Albert Pham <http://www.sk89q.com> and contributors
 * Please see LICENSE.txt for license information.
 */

package com.skcraft.launcher.update;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.skcraft.launcher.LauncherException;
import com.skcraft.launcher.util.HttpRequest;
import lombok.Data;
import lombok.extern.java.Log;

import java.io.IOException;
import java.net.URL;
import java.util.logging.Level;

import static com.skcraft.launcher.util.SharedLocale.tr;

/**
 * Loads the small lists an update starts with. One bad answer must not end the update,
 * so each list is asked for up to three times.
 */
@Log
final class JsonFetcher {

    private static final long[] PAUSES = {2000, 5000};
    private static final ObjectMapper mapper = new ObjectMapper();

    private JsonFetcher() {
    }

    static <T> Result<T> fetch(URL url, Class<T> cls) throws LauncherException, InterruptedException {
        for (int attempt = 0; ; attempt++) {
            try {
                byte[] data = HttpRequest
                        .get(url)
                        .setRepeatable(false)
                        .execute()
                        .expectResponseCode(200)
                        .returnContent()
                        .asBytes();
                return new Result<T>(data, mapper.readValue(data, cls));
            } catch (IOException e) {
                log.log(Level.WARNING, "Failed to load " + url + " (try " + (attempt + 1) + ")", e);

                if (attempt >= PAUSES.length) {
                    throw new LauncherException(e, tr("updater.serverUnreachable", url.getHost()));
                }

                Thread.sleep(PAUSES[attempt]);
            }
        }
    }

    @Data
    static class Result<T> {
        private final byte[] data;
        private final T value;
    }

}
