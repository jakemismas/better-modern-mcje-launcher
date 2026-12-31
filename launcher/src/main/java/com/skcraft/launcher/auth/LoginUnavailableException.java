/*
 * SK's Minecraft Launcher
 * Copyright (C) 2010-2014 Albert Pham <http://www.sk89q.com> and contributors
 * Please see LICENSE.txt for license information.
 */

package com.skcraft.launcher.auth;

import com.skcraft.launcher.swing.ErrorMessages;
import com.skcraft.launcher.util.HttpRequest;
import com.skcraft.launcher.util.SharedLocale;

import javax.net.ssl.SSLException;
import java.io.IOException;
import java.net.UnknownHostException;

/**
 * Thrown if the login did not work because of the connection or a broken service,
 * which says nothing about the account.
 */
public class LoginUnavailableException extends AuthenticationException {

    public LoginUnavailableException(Exception cause) {
        super(cause, cause instanceof UnknownHostException || cause instanceof SSLException
                ? ErrorMessages.describe(cause) : SharedLocale.tr("login.unavailable"));
    }

    /**
     * Throw an exception if the answer means that the service has a problem. Every other
     * error code means that it has refused the login.
     *
     * @param request the request with an answer other than 200
     * @throws IOException thrown if the service has a problem
     */
    public static void checkOutage(HttpRequest request) throws IOException {
        int code = request.getResponseCode();
        if (code == 408 || code == 429 || code >= 500) {
            request.expectResponseCode(200);
        }
    }

}
