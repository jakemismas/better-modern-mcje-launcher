/*
 * SK's Minecraft Launcher
 * Copyright (C) 2010-2014 Albert Pham <http://www.sk89q.com> and contributors
 * Please see LICENSE.txt for license information.
 */

package com.skcraft.launcher.auth;

import lombok.Getter;
import lombok.NonNull;

import java.util.Collections;
import java.util.Map;
import java.util.UUID;

/**
 * An offline session.
 */
public class OfflineSession implements Session {

    private static Map<String, String> dummyProperties = Collections.emptyMap();

    @Getter
    private final String name;

    @Getter
    private final String uuid;

    /**
     * Create a new offline session using the given player name.
     *
     * @param name the player name
     */
    public OfflineSession(@NonNull String name) {
        this(name, (new UUID(0, 0)).toString());
    }

    /**
     * Create a new offline session for a player who has logged in before. Worlds store
     * inventories and claims under the ID, so it has to be the one of the account.
     *
     * @param name the player name
     * @param uuid the ID of the account
     */
    public OfflineSession(@NonNull String name, @NonNull String uuid) {
        this.name = name;
        this.uuid = uuid;
    }

    @Override
    public String getAccessToken() {
        return "0";
    }

    @Override
    public Map<String, String> getUserProperties() {
        return dummyProperties;
    }

    @Override
    public String getSessionToken() {
        return "-";
    }

    @Override
    public UserType getUserType() {
        return UserType.LEGACY;
    }

    @Override
    public byte[] getAvatarImage() {
        return null;
    }

    @Override
    public boolean isOnline() {
        return false;
    }

}
