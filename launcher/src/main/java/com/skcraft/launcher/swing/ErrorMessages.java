/*
 * SK's Minecraft Launcher
 * Copyright (C) 2010-2014 Albert Pham <http://www.sk89q.com> and contributors
 * Please see LICENSE.txt for license information.
 */

package com.skcraft.launcher.swing;

import com.google.common.base.Throwables;
import com.skcraft.launcher.LauncherException;
import com.skcraft.launcher.util.SharedLocale;

import javax.net.ssl.SSLException;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.net.NoRouteToHostException;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.nio.file.FileSystemException;
import java.nio.file.NoSuchFileException;
import java.security.GeneralSecurityException;
import java.util.List;

/**
 * Finds the sentence that tells a player what an error means and what to do.
 */
public final class ErrorMessages {

    private ErrorMessages() {
    }

    /**
     * Get a sentence for the given error, which is never empty and never program text.
     *
     * @param t the error
     * @return the sentence
     */
    public static String describe(Throwable t) {
        List<Throwable> chain = Throwables.getCausalChain(t);

        for (Throwable cause : chain) {
            if (cause instanceof LauncherException && !isBlank(cause.getLocalizedMessage())) {
                return cause.getLocalizedMessage();
            }
        }

        for (Throwable cause : chain) {
            String key = getKey(cause);
            if (key != null) {
                return SharedLocale.tr(key);
            }
        }

        return SharedLocale.tr("errors.genericError");
    }

    /**
     * Whether the error has something to say beyond the sentence that the player reads.
     */
    static boolean hasDetails(Throwable t) {
        return !(t instanceof LauncherException) || t.getCause() != null
                || !describe(t).equals(t.getMessage());
    }

    static boolean isBlank(String message) {
        return message == null || message.trim().isEmpty() || message.trim().equals("null");
    }

    private static String getKey(Throwable t) {
        String message = String.valueOf(t.getMessage());

        if (t instanceof UnknownHostException || t instanceof NoRouteToHostException
                || message.contains("Network is unreachable")) {
            return "errors.noInternet";
        } else if (t instanceof SSLException && hasCause(t, GeneralSecurityException.class)) {
            return "errors.notSecure";
        } else if (t instanceof SocketTimeoutException || t instanceof SocketException || t instanceof SSLException
                || message.startsWith("Did not get expected response code")
                || message.startsWith("Unexpected end of file from server")
                || message.startsWith("Connection closed with")
                || message.startsWith("Premature EOF")
                || message.equals("No input stream available")) {
            return "errors.serverNotAnswering";
        } else if (t instanceof IOException && (message.contains("not enough space on the disk")
                || message.contains("No space left on device"))) {
            return "errors.diskFull";
        } else if (t instanceof IOException && message.startsWith("Cannot run program")) {
            return "errors.programNotStarted";
        } else if (t instanceof FileSystemException && !(t instanceof NoSuchFileException)) {
            return "errors.fileInUse";
        } else if (t instanceof FileNotFoundException && message.endsWith(")")
                && !message.contains("cannot find") && !message.contains("No such file")) {
            // Java reports a file that is locked or write protected as not found
            return "errors.fileInUse";
        }

        return null;
    }

    private static boolean hasCause(Throwable t, Class<? extends Throwable> type) {
        for (Throwable cause : Throwables.getCausalChain(t)) {
            if (type.isInstance(cause)) {
                return true;
            }
        }
        return false;
    }

}
