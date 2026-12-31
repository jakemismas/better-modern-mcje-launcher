/*
 * SK's Minecraft Launcher
 * Copyright (C) 2010-2014 Albert Pham <http://www.sk89q.com> and contributors
 * Please see LICENSE.txt for license information.
 */

package com.skcraft.launcher.update;

import com.google.common.base.Strings;
import com.google.common.collect.Iterables;
import com.google.common.collect.Maps;
import com.skcraft.launcher.AssetsRoot;
import com.skcraft.launcher.Instance;
import com.skcraft.launcher.Launcher;
import com.skcraft.launcher.LauncherException;
import com.skcraft.launcher.dialog.FeatureSelectionDialog;
import com.skcraft.launcher.dialog.ProgressDialog;
import com.skcraft.launcher.install.*;
import com.skcraft.launcher.model.loader.LoaderManifest;
import com.skcraft.launcher.model.loader.LocalLoader;
import com.skcraft.launcher.model.minecraft.*;
import com.skcraft.launcher.model.modpack.DownloadableFile;
import com.skcraft.launcher.model.modpack.Feature;
import com.skcraft.launcher.model.modpack.FileInstall;
import com.skcraft.launcher.model.modpack.Manifest;
import com.skcraft.launcher.model.modpack.ManifestEntry;
import com.skcraft.launcher.persistence.Persistence;
import com.skcraft.launcher.util.Environment;
import com.skcraft.launcher.util.FileUtils;
import com.skcraft.launcher.util.SharedLocale;
import lombok.NonNull;
import lombok.extern.java.Log;
import org.apache.commons.io.FilenameUtils;

import javax.swing.*;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.MalformedURLException;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.*;
import java.util.concurrent.Callable;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.FutureTask;
import java.util.logging.Level;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static com.skcraft.launcher.LauncherUtils.checkInterrupted;
import static com.skcraft.launcher.LauncherUtils.concat;
import static com.skcraft.launcher.util.HttpRequest.url;

/**
 * The base implementation of the various routines involved in downloading
 * and updating Minecraft (including the launcher's modpacks), such as asset
 * downloading, .jar downloading, and so on.
 * </p>
 * Updating actually starts in {@link com.skcraft.launcher.update.Updater},
 * which is the update worker. This class exists to allow updaters that don't
 * use the launcher's default modpack format to reuse these update
 * routines. (It also makes the size of the <code>Updater</code> class smaller.)
 */
@Log
public abstract class BaseUpdater {

    private static final long JAR_SIZE_ESTIMATE = 5 * 1024 * 1024;
    private static final long LIBRARY_SIZE_ESTIMATE = 3 * 1024 * 1024;
    private static final int CHECK_THREADS = 8;
    private static final List<String> PLAYER_FILES = Arrays.asList("options.txt", "servers.dat");
    private static final Pattern HASH_IN_URL = Pattern.compile("/([0-9a-f]{40})/");

    private final Launcher launcher;
    private final Environment environment = Environment.getInstance();
    private final List<Callable<Void>> executeBeforeInstall = new ArrayList<Callable<Void>>();
    private final List<Callable<Void>> executeOnCompletion = new ArrayList<Callable<Void>>();

    /**
     * Thousands of sounds and textures are only read completely when the player asks for a repair.
     */
    private boolean checkAllContents = true;

    protected BaseUpdater(@NonNull Launcher launcher) {
        this.launcher = launcher;
    }

    /**
     * Let the player choose the optional parts.
     *
     * @return false if the window was closed without an answer
     */
    private boolean askForFeatures(final List<Feature> features) throws InterruptedException, LauncherException {
        final FutureTask<Boolean> answer = new FutureTask<Boolean>(new Callable<Boolean>() {
            @Override
            public Boolean call() {
                FeatureSelectionDialog dialog = new FeatureSelectionDialog(
                        ProgressDialog.getLastDialog(), features, BaseUpdater.this);
                // Modal, so this comes back when the window is gone, whichever way it was closed
                dialog.setVisible(true);
                return dialog.isConfirmed();
            }
        });
        SwingUtilities.invokeLater(answer);

        try {
            return answer.get();
        } catch (ExecutionException e) {
            throw new LauncherException(e, SharedLocale.tr("errors.genericError"));
        }
    }

    /**
     * To be called when everything is ready and the files of the instance are about to change.
     */
    protected void beginInstall() throws Exception {
        for (Callable<Void> callable : executeBeforeInstall) {
            callable.call();
        }
    }

    protected void complete() throws Exception {
        for (Callable<Void> callable : executeOnCompletion) {
            callable.call();
        }
    }

    protected Manifest installPackage(@NonNull Installer installer, @NonNull Instance instance) throws Exception {
        final File contentDir = instance.getContentDir();
        final File logPath = new File(instance.getDir(), "install_log.json");
        final File cachePath = new File(instance.getDir(), "update_cache.json");
        final File featuresPath = new File(instance.getDir(), "features.json");

        // Make sure the temp dir exists
        installer.getTempDir().mkdirs();

        final boolean repair = isRepair(instance);
        checkAllContents = repair || !instance.isInstalled();

        final InstallLog previousLog = Persistence.read(logPath, InstallLog.class);
        final InstallLog currentLog = new InstallLog();
        currentLog.setBaseDir(contentDir);
        final UpdateCache updateCache = Persistence.read(cachePath, UpdateCache.class);
        final FeatureCache featuresCache = Persistence.read(featuresPath, FeatureCache.class);

        final Map<String, String> repairedVersions = new HashMap<String, String>();
        if (repair) {
            repairedVersions.putAll(getListedVersions(Persistence.read(instance.getManifestPath(), Manifest.class, true)));
            repairedVersions.putAll(updateCache.getCache());
            // Otherwise a damaged file counts as changed by the player and stays
            updateCache.getCache().clear();
        }

        final JsonFetcher.Result<Manifest> download = JsonFetcher.fetch(instance.getManifestURL(), Manifest.class);
        final Manifest manifest = download.getValue();

        if (manifest.getMinimumVersion() > Launcher.PROTOCOL_VERSION) {
            throw new LauncherException("Update required", SharedLocale.tr("errors.updateRequiredError"));
        }

        if (manifest.getBaseUrl() == null) {
            manifest.setBaseUrl(instance.getManifestURL());
        }

        final List<Feature> features = manifest.getFeatures();
        if (!features.isEmpty()) {
            for (Feature feature : features) {
                Boolean last = featuresCache.getSelected().get(feature.getName());
                if (last != null) {
                    feature.setSelected(last);
                }
            }

            Collections.sort(features);

            if (!askForFeatures(features)) {
                throw new CancellationException("The selection of features was closed");
            }

            for (Feature feature : features) {
                featuresCache.getSelected().put(Strings.nullToEmpty(feature.getName()), feature.isSelected());
            }
        }

        // Download any extra processing files for each loader
        HashMap<String, LocalLoader> loaders = Maps.newHashMap();
        for (Map.Entry<String, LoaderManifest> entry : manifest.getLoaders().entrySet()) {
            HashMap<String, DownloadableFile.LocalFile> localFilesMap = Maps.newHashMap();

            for (DownloadableFile file : entry.getValue().getDownloadableFiles()) {
                if (file.getSide() != Side.CLIENT) continue;

                DownloadableFile.LocalFile localFile = file.download(installer, manifest);
                localFilesMap.put(localFile.getName(), localFile);
            }

            loaders.put(entry.getKey(), new LocalLoader(entry.getValue(), localFilesMap));
        }

        final InstallExtras extras = new InstallExtras(contentDir, loaders,
                new LoaderSteps(new File(instance.getDir(), LoaderSteps.FILE_NAME)), repairedVersions);
        for (ManifestEntry entry : manifest.getTasks()) {
            checkInterrupted();
            entry.install(installer, currentLog, updateCache, extras);
        }

        executeBeforeInstall.add(new Callable<Void>() {
            @Override
            public Void call() throws Exception {
                List<String> obsoleteFiles = findObsoleteFiles(previousLog, currentLog, extras,
                        Persistence.read(instance.getManifestPath(), Manifest.class, true));
                if (extras.getPlannedFiles().isEmpty() && obsoleteFiles.isEmpty()) {
                    return null;
                }

                installer.setChanged();

                // If this is interrupted, the next update may be one to another version. It only
                // finds the files of this one if they are in the log before they are in the folder.
                InstallLog planLog = new InstallLog();
                for (InstallLog log : Arrays.asList(previousLog, currentLog)) {
                    for (Map.Entry<String, Set<String>> entry : log.getEntrySet()) {
                        for (String path : entry.getValue()) {
                            planLog.add(entry.getKey(), path);
                        }
                    }
                }

                // For the same reason these files must not count as changed by the player
                UpdateCache planCache = Persistence.read(cachePath, UpdateCache.class);
                for (String path : extras.getPlannedFiles()) {
                    planLog.add(path, path);
                    planCache.getCache().remove(FilenameUtils.normalize(path));
                }

                try {
                    Persistence.write(logPath, planLog);
                    Persistence.write(cachePath, planCache);
                } catch (IOException e) {
                    throw new LauncherException(e, SharedLocale.tr("downloader.saveFailed"));
                }

                // A mix of two versions must not be started
                instance.setInstalled(false);
                Persistence.commitAndForget(instance);

                // First, because an old file can be where a new version has a folder
                for (String path : obsoleteFiles) {
                    File file = new File(contentDir, path);
                    if (!file.isDirectory()) {
                        FileMover.delete(file);
                    }
                }

                for (String path : extras.getPlannedFiles()) {
                    makeWay(contentDir, new File(contentDir, path));
                }
                return null;
            }
        });

        executeOnCompletion.add(new Callable<Void>() {
            @Override
            public Void call() throws Exception {
                deleteCaseTwins(contentDir, previousLog, currentLog);

                // Replaced only now, until here the old list describes what is installed
                try {
                    com.google.common.io.Files.write(download.getData(), instance.getManifestPath());
                } catch (IOException e) {
                    log.log(Level.WARNING, "Failed to write " + instance.getManifestPath(), e);
                }

                writeDataFile(logPath, currentLog);
                writeDataFile(cachePath, updateCache);
                writeDataFile(featuresPath, featuresCache);
                return null;
            }
        });

        return manifest;
    }

    /**
     * Get the version of each file in a list, for what the update cache does not know. Older launchers did not note
     * a file that was there already.
     */
    private static Map<String, String> getListedVersions(Manifest manifest) {
        Map<String, String> versions = new HashMap<String, String>();
        if (manifest != null) {
            for (ManifestEntry entry : manifest.getTasks()) {
                if (entry instanceof FileInstall) {
                    FileInstall file = (FileInstall) entry;
                    versions.put(FilenameUtils.normalize(file.getTargetPath()), file.getImpliedVersion());
                }
            }
        }
        return versions;
    }

    /**
     * Find the files of the previous version that the new one does not have.
     */
    private static List<String> findObsoleteFiles(InstallLog previousLog, InstallLog currentLog,
                                                  InstallExtras extras, Manifest previousManifest) {
        // For Windows and Mac a file that only changed its case is the same file
        Set<String> keep = new TreeSet<String>(String.CASE_INSENSITIVE_ORDER);
        keep.addAll(PLAYER_FILES);
        keep.addAll(extras.getPlannedFiles());
        keep.addAll(extras.getUserFiles());
        for (Map.Entry<String, Set<String>> entry : currentLog.getEntrySet()) {
            for (String path : entry.getValue()) {
                keep.add(toLogPath(path));
            }
        }

        // Older launchers have these in their log as well
        if (previousManifest != null) {
            for (ManifestEntry entry : previousManifest.getTasks()) {
                if (entry instanceof FileInstall && ((FileInstall) entry).isUserFile()) {
                    keep.add(((FileInstall) entry).getLogPath());
                }
            }
        }

        List<String> obsolete = new ArrayList<String>();
        for (Map.Entry<String, Set<String>> entry : previousLog.getEntrySet()) {
            for (String path : entry.getValue()) {
                if (!keep.contains(toLogPath(path))) {
                    obsolete.add(path);
                }
            }
        }
        return obsolete;
    }

    /**
     * Where upper and lower case do matter, a file with a new case leaves the old one behind.
     */
    private static void deleteCaseTwins(File contentDir, InstallLog previousLog, InstallLog currentLog)
            throws LauncherException, InterruptedException, IOException {
        Map<String, String> current = new TreeMap<String, String>(String.CASE_INSENSITIVE_ORDER);
        for (Map.Entry<String, Set<String>> entry : currentLog.getEntrySet()) {
            for (String path : entry.getValue()) {
                current.put(path, path);
            }
        }

        for (Map.Entry<String, Set<String>> entry : previousLog.getEntrySet()) {
            for (String path : entry.getValue()) {
                String twin = current.get(path);
                if (twin == null || twin.equals(path)) {
                    continue;
                }

                File old = new File(contentDir, path);
                File file = new File(contentDir, twin);
                if (old.isFile() && file.isFile() && !Files.isSameFile(old.toPath(), file.toPath())) {
                    FileMover.delete(old);
                }
            }
        }
    }

    private static String toLogPath(String path) {
        return Strings.nullToEmpty(FilenameUtils.separatorsToUnix(FilenameUtils.normalize(path)));
    }

    /**
     * Make sure that a file can be put in place: neither may it be a folder itself, nor may one
     * of its folders be a file. What belongs to the player is renamed and not deleted.
     */
    private static void makeWay(File contentDir, File target) throws LauncherException, InterruptedException {
        if (target.isDirectory() && !deleteEmptyDirs(target)) {
            FileMover.moveAside(target);
        }

        for (File dir = target.getParentFile(); dir != null && !dir.equals(contentDir); dir = dir.getParentFile()) {
            if (dir.isFile()) {
                FileMover.moveAside(dir);
            }
        }
    }

    private static boolean deleteEmptyDirs(File dir) {
        File[] files = dir.listFiles();
        if (files != null) {
            for (File file : files) {
                if (file.isDirectory()) {
                    deleteEmptyDirs(file);
                }
            }
        }
        return dir.delete();
    }

    /**
     * Check whether the version that is to be installed is the one that is already there,
     * which means that the player has asked for a forced update.
     */
    protected static boolean isRepair(@NonNull Instance instance) {
        File manifestPath = instance.getManifestPath();
        File logPath = new File(instance.getDir(), "install_log.json");

        // Older launchers replaced the manifest before the update had worked, and the log after that
        if (!instance.isInstalled() || !manifestPath.isFile()
                || logPath.lastModified() < manifestPath.lastModified()) {
            return false;
        }

        Manifest installed = Persistence.read(manifestPath, Manifest.class, true);
        return installed != null && installed.getVersion() != null
                && installed.getVersion().equals(instance.getVersion());
    }

    protected void installJar(@NonNull Installer installer,
                              @NonNull VersionManifest.Artifact artifact,
                              @NonNull File jarFile,
                              @NonNull URL url) throws InterruptedException {
        // If the JAR does not exist or is damaged, install it
        if (needsDownload(jarFile, artifact.getSize(), artifact.getHash(), true)) {
            long size = artifact.getSize();
            if (size <= 0) size = JAR_SIZE_ESTIMATE;

            File tempFile = installer.getDownloader().download(
                    Collections.singletonList(url), "", size, jarFile.getName(), artifact.getHash());
            installer.queue(new FileMover(tempFile, jarFile));
            log.info("Installing " + jarFile.getName() + " from " + url);
        }
    }

    protected void installAssets(@NonNull Installer installer,
                                 @NonNull VersionManifest versionManifest,
                                 @NonNull URL indexUrl,
                                 @NonNull List<URL> sources)
            throws LauncherException, IOException, InterruptedException {
        AssetsRoot assetsRoot = launcher.getAssets();

        File indexPath = assetsRoot.getIndexPath(versionManifest);
        JsonFetcher.Result<AssetsIndex> indexFile = readAssetsIndex(indexPath, indexUrl);
        AssetsIndex index = indexFile.getValue();

        Set<String> intact = findIntactAssets(assetsRoot, index);

        // Keep track of duplicates
        Set<String> downloading = new HashSet<String>();

        for (Map.Entry<String, Asset> entry : index.getObjects().entrySet()) {
            checkInterrupted();

            String hash = entry.getValue().getHash();
            String path = String.format("%s/%s", hash.subSequence(0, 2), hash);
            File targetFile = assetsRoot.getObjectPath(entry.getValue());

            if (!downloading.contains(path) && !intact.contains(hash)) {
                List<URL> urls = new ArrayList<URL>();
                for (URL sourceUrl : sources) {
                    try {
                        urls.add(concat(sourceUrl, path));
                    } catch (MalformedURLException e) {
                        log.log(Level.WARNING, "Bad source URL for library: " + sourceUrl);
                    }
                }

                File tempFile = installer.getDownloader().download(
                        urls, "", entry.getValue().getSize(), entry.getKey(), hash);
                installer.queue(new FileMover(tempFile, targetFile));
                log.info("Fetching " + path + " from " + urls);
                downloading.add(path);
            }
        }

        if (indexFile.getData() != null) {
            // Queued behind the files that it lists, because the game does not start when one is missing
            installer.queue(new FileWrite(indexFile.getData(), indexPath));
        }
    }

    /**
     * Find the sounds and textures that are already there. Several are read at a time, because
     * Windows takes some milliseconds for each file that is opened for the first time.
     */
    private Set<String> findIntactAssets(final AssetsRoot assetsRoot, AssetsIndex index) throws InterruptedException {
        final Set<String> intact = Collections.synchronizedSet(new HashSet<String>());
        List<Callable<Void>> checks = new ArrayList<Callable<Void>>();
        for (final Asset asset : index.getObjects().values()) {
            checks.add(new Callable<Void>() {
                @Override
                public Void call() {
                    if (!needsDownload(assetsRoot.getObjectPath(asset), asset.getSize(), asset.getHash(), checkAllContents)) {
                        intact.add(asset.getHash());
                    }
                    return null;
                }
            });
        }

        ExecutorService executor = Executors.newFixedThreadPool(CHECK_THREADS);
        try {
            executor.invokeAll(checks);
        } finally {
            executor.shutdownNow();
        }
        return intact;
    }

    /**
     * Check a file that belongs to Minecraft or the mod loader and may have been damaged since
     * it was installed. The size alone finds a file that was cut off, and takes no time.
     */
    private static boolean needsDownload(File file, long size, String hash, boolean checkContents) {
        if (!file.isFile()) {
            return true;
        }

        if (Strings.isNullOrEmpty(hash) || (!checkContents && file.length() == size)) {
            return false;
        }

        try {
            if (FileUtils.getShaHash(file).equalsIgnoreCase(hash)) {
                return false;
            }
        } catch (IOException e) {
            log.log(Level.WARNING, "Failed to read " + file, e);
        }

        log.warning(file + " is damaged, it will be downloaded again");
        return true;
    }

    /**
     * Get the assets index, from the disk if it is the right one or if Mojang does not answer.
     *
     * @return the index, without data if it is the one on the disk
     */
    private static JsonFetcher.Result<AssetsIndex> readAssetsIndex(File indexPath, URL indexUrl)
            throws LauncherException, InterruptedException {
        AssetsIndex existing = indexPath.isFile() ? Persistence.read(indexPath, AssetsIndex.class, true) : null;
        if (existing != null && existing.getObjects() == null) {
            existing = null;
        }

        // Mojang puts the fingerprint of the index into its address
        Matcher matcher = HASH_IN_URL.matcher(indexUrl.getPath());
        String expectedHash = matcher.find() ? matcher.group(1) : null;

        if (existing != null && expectedHash != null) {
            try {
                if (FileUtils.getShaHash(indexPath).equals(expectedHash)) {
                    return new JsonFetcher.Result<AssetsIndex>(null, existing);
                }
            } catch (IOException e) {
                log.log(Level.WARNING, "Failed to read " + indexPath, e);
            }
        }

        try {
            return JsonFetcher.fetch(indexUrl, AssetsIndex.class);
        } catch (LauncherException e) {
            // If the fingerprint is known, the index on the disk is certainly not the right one
            if (existing == null || expectedHash != null) {
                throw e;
            }

            log.log(Level.WARNING, "Using the assets index on the disk, " + indexUrl + " can't be loaded", e);
            return new JsonFetcher.Result<AssetsIndex>(null, existing);
        }
    }

    protected void installLibraries(@NonNull Installer installer,
                                    @NonNull Manifest manifest,
                                    @NonNull File librariesDir,
                                    @NonNull List<URL> sources) throws InterruptedException, IOException {
        VersionManifest versionManifest = manifest.getVersionManifest();

        Iterable<Library> allLibraries = versionManifest.getLibraries();
        for (LoaderManifest loader : manifest.getLoaders().values()) {
            allLibraries = Iterables.concat(allLibraries, loader.getLibraries());
        }

        for (Library library : allLibraries) {
            if (library.isGenerated()) continue; // Skip generated libraries.

            if (library.matches(environment)) {
                checkInterrupted();

                Library.Artifact artifact = library.getArtifact(environment);
                String path = artifact.getPath();

                long size = artifact.getSize();
                if (size <= 0) size = LIBRARY_SIZE_ESTIMATE;

                File targetFile = new File(librariesDir, path);

                if (needsDownload(targetFile, artifact.getSize(), artifact.getSha1(), true)) {
                    List<URL> urls = new ArrayList<URL>();
                    for (URL sourceUrl : sources) {
                        try {
                            urls.add(concat(sourceUrl, path));
                        } catch (MalformedURLException e) {
                            log.log(Level.WARNING, "Bad source URL for library: " + sourceUrl);
                        }
                    }

                    File tempFile = installer.getDownloader().download(urls, "", size,
                            library.getName().toString(), artifact.getSha1());
                    log.info("Fetching " + path + " from " + urls);
                    installer.queue(new FileMover(tempFile, targetFile));
                }
            }
        }

        // Use our custom logging config depending on what the manifest specifies
        if (versionManifest.getLogging() != null && versionManifest.getLogging().getClient() != null) {
            VersionManifest.LoggingConfig config = versionManifest.getLogging().getClient();

            VersionManifest.Artifact file = config.getFile();
            File targetFile = new File(librariesDir, file.getId());
            InputStream embeddedConfig = Launcher.class.getResourceAsStream("logging/" + file.getId());

            if (embeddedConfig == null && !needsDownload(targetFile, file.getSize(), file.getHash(), true)) {
                log.info("Logging config " + file.getId() + " is already there");
            } else if (embeddedConfig == null) {
                // No embedded config, just use whatever the server gives us
                File tempFile = installer.getDownloader().download(Collections.singletonList(url(file.getUrl())),
                        file.getHash(), file.getSize(), file.getId(), file.getHash());

                log.info("Downloading logging config " + file.getId() + " from " + file.getUrl());
                installer.queue(new FileMover(tempFile, targetFile));
            } else if (!targetFile.exists() || FileUtils.getShaHash(targetFile).equals(file.getHash())) {
                // Use our embedded replacement

                Path tempFile = installer.getTempDir().toPath().resolve(file.getId());
                Files.copy(embeddedConfig, tempFile, StandardCopyOption.REPLACE_EXISTING);

                log.info("Substituting embedded logging config " + file.getId());
                installer.queue(new FileMover(tempFile.toFile(), targetFile));
            }
        }
    }

    private static void writeDataFile(File path, Object object) {
        try {
            Persistence.write(path, object);
        } catch (IOException e) {
            log.log(Level.WARNING, "Failed to write to " + path.getAbsolutePath() +
                    " for object " + object.getClass().getCanonicalName(), e);
        }
    }

}
