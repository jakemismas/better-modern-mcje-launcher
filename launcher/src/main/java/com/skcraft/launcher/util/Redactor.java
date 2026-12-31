/*
 * SK's Minecraft Launcher
 * Copyright (C) 2010-2014 Albert Pham <http://www.sk89q.com> and contributors
 * Please see LICENSE.txt for license information.
 */

package com.skcraft.launcher.util;

import java.util.regex.Pattern;

/**
 * Blanks out login keys and passwords in text that is logged, pasted or sent.
 */
public final class Redactor {

    private static final String BLANK = "[redacted]";

    // Shorter values (an offline session has the token "0") would blank out harmless text
    private static final int MIN_SECRET_LENGTH = 8;

    private static final Pattern OPTIONS = Pattern.compile(
            "(--(?:accessToken|session|uuid|proxyUser|proxyPass)[\\s,=\"']+)(?!\\[redacted])[^\\s,\"'\\]]+");
    private static final Pattern SESSION_ID = Pattern.compile("(Session ID is )[^\\s)]+");
    // Minecraft login keys are JSON web tokens, which always begin like this. Names of keyboard keys do not count.
    private static final Pattern WEB_TOKEN = Pattern.compile("(?<![Kk])eyJ[A-Za-z0-9_-]{8,}(?:\\.[A-Za-z0-9_-]+){0,2}");

    private Redactor() {
    }

    /**
     * Blank out everything that looks like a secret, and the given known secrets.
     *
     * @param text the text
     * @param secrets values that must not appear, null entries are skipped
     * @return the text without secrets
     */
    public static String redact(String text, String... secrets) {
        for (String secret : secrets) {
            if (secret != null && secret.length() >= MIN_SECRET_LENGTH) {
                text = text.replace(secret, BLANK);
            }
        }
        text = OPTIONS.matcher(text).replaceAll("$1" + BLANK);
        text = SESSION_ID.matcher(text).replaceAll("$1" + BLANK);
        return WEB_TOKEN.matcher(text).replaceAll(BLANK);
    }
}
