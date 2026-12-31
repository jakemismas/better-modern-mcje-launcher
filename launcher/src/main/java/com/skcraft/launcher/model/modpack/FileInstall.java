/*
 * SK's Minecraft Launcher
 * Copyright (C) 2010-2014 Albert Pham <http://www.sk89q.com> and contributors
 * Please see LICENSE.txt for license information.
 */

package com.skcraft.launcher.model.modpack;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.google.common.hash.HashFunction;
import com.google.common.hash.Hashing;
import com.google.common.io.Files;
import com.skcraft.launcher.install.*;
import lombok.Data;
import lombok.EqualsAndHashCode;
import lombok.NonNull;
import org.apache.commons.io.FilenameUtils;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.util.Collections;
import java.util.Locale;
import java.util.Map;

import static com.google.common.base.Preconditions.checkNotNull;
import static com.skcraft.launcher.LauncherUtils.concat;

@Data
@EqualsAndHashCode(callSuper = false)
public class FileInstall extends ManifestEntry {

    private static HashFunction hf = Hashing.sha1();
    private String version;
    private String hash;
    private String location;
    private String to;
    private long size;
    private boolean userFile;

    @JsonIgnore
    public String getImpliedVersion() {
        return checkNotNull(version != null ? version : hash);
    }

    @JsonIgnore
    public String getTargetPath() {
        return checkNotNull(this.to != null ? this.to : location);
    }

    /**
     * Get the target path the way it is written in the install log.
     */
    @JsonIgnore
    public String getLogPath() {
        String path = FilenameUtils.normalize(getTargetPath());
        return FilenameUtils.separatorsToUnix(path != null ? path : getTargetPath());
    }

    @Override
    public void install(@NonNull Installer installer, @NonNull InstallLog log,
                        @NonNull UpdateCache cache, InstallExtras extras) throws IOException {
        String targetPath = getTargetPath();
        String logPath = getLogPath();

        if (isUserFile()) {
            extras.getUserFiles().add(logPath);
        }

        if (getWhen() != null && !getWhen().matches()) {
            return;
        }

        File targetFile = new File(extras.getContentDir(), targetPath);
        String fileVersion = getImpliedVersion();
        URL url = concat(getManifest().getObjectsUrl(), getLocation());

        if (shouldUpdate(cache, targetFile, extras.getRepairedVersions())) {
            long size = this.size;
            if (size <= 0) {
                size = 10 * 1024;
            }

            File tempFile = installer.getDownloader().download(
                    Collections.singletonList(url), fileVersion, size, to, hash);
            if (isUserFile()) {
                installer.queueLast(new FileMover(tempFile, targetFile));
            } else {
                extras.getPlannedFiles().add(logPath);
                installer.queueLast(new InstallLogFileMover(log, tempFile, targetFile));
            }
        } else if (!isUserFile()) {
            log.add(to, to);
        }
    }

    private boolean shouldUpdate(UpdateCache cache, File targetFile, Map<String, String> repairedVersions)
            throws IOException {
        if (targetFile.exists() && isUserFile()) {
            return false;
        }

        String cacheKey = FilenameUtils.normalize(getTargetPath());

        // A folder of that name is as good as nothing, it makes way for the file
        if (!targetFile.isFile()) {
            cache.put(cacheKey, getImpliedVersion());
            return true;
        }

        if (hash != null) {
            String existingHash = Files.hash(targetFile, hf).toString();
            if (existingHash.equalsIgnoreCase(hash)) {
                cache.put(cacheKey, getImpliedVersion());
                return false;
            } else if (isMod()) {
                // Nobody edits a mod, so one that differs is damaged or old
                cache.put(cacheKey, getImpliedVersion());
                return true;
            } else if (getImpliedVersion().equals(repairedVersions.get(cacheKey)) && isSetting()
                    && !isEmptied(targetFile)) {
                // Not every pack marks options.txt, the server list or map waypoints as files of the player.
                // A file that the pack itself has changed is not kept, that would be no update.
                cache.put(cacheKey, getImpliedVersion());
                return false;
            }
        }

        return cache.mark(cacheKey, getImpliedVersion());
    }

    private boolean isMod() {
        return getLowerCasePath().startsWith("mods/");
    }

    private boolean isSetting() {
        String path = getLowerCasePath();
        return !path.startsWith("kubejs/") && !path.startsWith("scripts/")
                && !path.startsWith("datapacks/") && !path.startsWith("ftbteambases/")
                && !path.endsWith(".jar") && !path.endsWith(".zip");
    }

    private String getLowerCasePath() {
        return FilenameUtils.separatorsToUnix(getTargetPath()).toLowerCase(Locale.ROOT);
    }

    /**
     * Check for what a power cut leaves of a file: nothing, or zeros only.
     */
    private static boolean isEmptied(File file) throws IOException {
        try (InputStream in = new FileInputStream(file)) {
            return in.read() <= 0;
        }
    }

}
