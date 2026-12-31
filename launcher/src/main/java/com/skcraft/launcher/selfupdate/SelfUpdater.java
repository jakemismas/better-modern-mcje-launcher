/*
 * SK's Minecraft Launcher
 * Copyright (C) 2010-2014 Albert Pham <http://www.sk89q.com> and contributors
 * Please see LICENSE.txt for license information.
 */

package com.skcraft.launcher.selfupdate;

import com.skcraft.launcher.Launcher;
import lombok.NonNull;
import lombok.extern.java.Log;
import org.apache.commons.io.FileUtils;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipFile;

/**
 * Downloads a new launcher, checks it and tries out whether its window opens. The file then waits beside the folder of
 * the start program and gets there only for a restart that this launcher watches. The start program takes the newest
 * file, deletes all others and never goes back, so a file that does not work must not stay there.
 */
@Log
public class SelfUpdater {

    /** Told what is going on, from the thread that does the work. */
    public interface Listener {
        void downloading(int percent);

        void testing();
    }

    private static final Pattern BINARY_PATTERN = Pattern.compile("^([0-9]{1,18})\\.jar(\\.pack)?$");
    private static final String SELF_TEST_CLASS = "com/skcraft/launcher/SelfTest.class";
    private static final int CONNECT_TIMEOUT = 15000;
    private static final int READ_TIMEOUT = 30000;
    private static final int TEST_SECONDS = 60;
    private static final int LOCK_SECONDS = 300;
    private static final int TAKE_BACK_SECONDS = 180;
    private static final int READABLE_SECONDS = 30;
    private static final String READY_NAME = "ready.jar";
    private static final String OWN_COPY_NAME = "own.jar";
    private static final String ANSWER_NAME = "answer.txt";

    private final Launcher launcher;
    private final LatestVersionInfo info;
    private final Listener listener;
    private final File workDir;
    private boolean ended;

    public SelfUpdater(@NonNull Launcher launcher, @NonNull LatestVersionInfo info, @NonNull Listener listener) {
        this.launcher = launcher;
        this.info = info;
        this.listener = listener;
        this.workDir = getWorkDir(launcher);
    }

    private static File getWorkDir(Launcher launcher) {
        return new File(launcher.getBaseDir(), "launcher-update");
    }

    /**
     * Get the update ready for {@link #install()}.
     *
     * @return false if there was nothing to do, because this version was tried often enough today or has failed here
     * @throws Exception if the update did not work; nothing has changed then
     */
    public boolean prepare() throws Exception {
        if (!info.isComplete()) {
            throw new IOException("latest.json lacks a proper version, url, size or sha256, so nothing is installed: " + info);
        }

        File binariesDir = launcher.getLauncherBinariesDir();
        File own = OpenMark.getOwnFile(binariesDir);
        if (own == null) {
            throw new IOException("The start program would never find an update");
        }
        if (matches(own)) {
            throw new IOException("This launcher is the file that latest.json calls " + info.getVersion());
        }

        if (hasFailedHere(binariesDir)) {
            log.info("Version " + info.getVersion() + " has not opened its window on this computer, so it is not "
                    + "installed again");
            return false;
        }
        if (!getTries(launcher).canTry(getStartKey())) {
            log.info("There were enough restarts for version " + info.getVersion() + " today");
            return false;
        }

        Files.createDirectories(workDir.toPath());
        try (RandomAccessFile lockFile = new RandomAccessFile(new File(workDir, "lock"), "rw");
             FileLock ignored = waitForLock(lockFile)) {
            File ready = new File(workDir, READY_NAME);
            if (findInstalled(own) != null || ready.isFile() && matches(ready)) {
                return true;
            }

            if (!getTries(launcher).countTry(info.getVersion())) {
                log.info("Version " + info.getVersion() + " was tried often enough today");
                return false;
            }

            cleanUp(false);
            try {
                File file = new File(workDir, "download-" + System.currentTimeMillis() + ".jar");
                download(file);
                listener.testing();
                test(file);
                move(file, ready);
            } finally {
                cleanUp(true);
            }
            return true;
        }
    }

    /**
     * Put the update where the start program finds it. Only to be called right before a restart that is watched.
     *
     * @throws Exception if that did not work; nothing has changed then
     */
    public void install() throws Exception {
        File binariesDir = launcher.getLauncherBinariesDir();
        File own = OpenMark.getOwnFile(binariesDir);
        if (own == null) {
            throw new IOException("The start program would never find an update");
        }

        try (RandomAccessFile lockFile = new RandomAccessFile(new File(workDir, "lock"), "rw");
             FileLock ignored = waitForLock(lockFile)) {
            if (!getTries(launcher).countTry(getStartKey())) {
                throw new IOException("There were enough restarts for version " + info.getVersion() + " today");
            }

            File installed = findInstalled(own);
            if (installed == null) {
                File ready = new File(workDir, READY_NAME);
                if (!ready.isFile() || !matches(ready)) {
                    throw new IOException("Version " + info.getVersion() + " is not ready any more");
                }
                if (own.isFile() && !StartProgram.isOs("win")) {
                    // Windows keeps the running file. Elsewhere the start program deletes it as soon as it takes the new one.
                    Files.copy(own.toPath(), new File(workDir, OWN_COPY_NAME).toPath(), StandardCopyOption.REPLACE_EXISTING);
                }
                synchronized (this) {
                    if (ended) {
                        throw new IOException("The launcher is just being closed");
                    }
                    installed = install(ready, binariesDir);
                }
            }
            waitUntilReadable(installed);
            getAnswerFile().delete();
        }
    }

    public File getAnswerFile() {
        return new File(workDir, ANSWER_NAME);
    }

    /**
     * Check whether the start program has taken the running version once more, although a newer one is there.
     */
    public boolean isOwnVersionStarted() {
        File own = OpenMark.getOwnFile(launcher.getLauncherBinariesDir());
        try {
            return own != null && getAnswerFile().isFile()
                    && FileUtils.readFileToString(getAnswerFile(), "UTF-8").trim().equals(own.getName());
        } catch (IOException e) {
            return false;
        }
    }

    /**
     * Let the update wait again, because the start program did not take it. Nobody would watch the next start.
     */
    public void putAside() throws InterruptedException {
        for (int i = 1; ; i++) {
            try {
                tryPutAside();
                return;
            } catch (IOException e) {
                // What has kept the start program from opening the file can keep it from being moved as well
                if (i == TAKE_BACK_SECONDS) {
                    log.log(Level.WARNING, "The new version stays where it is", e);
                    return;
                }
                Thread.sleep(1000);
            }
        }
    }

    private void tryPutAside() throws IOException, InterruptedException {
        File own = OpenMark.getOwnFile(launcher.getLauncherBinariesDir());
        try (RandomAccessFile lockFile = new RandomAccessFile(new File(workDir, "lock"), "rw");
             FileLock ignored = waitForLock(lockFile)) {
            File installed = own != null ? findInstalled(own) : null;
            if (installed != null && !OpenMark.isWritten(installed)) {
                Files.move(installed.toPath(), new File(workDir, READY_NAME).toPath(), StandardCopyOption.ATOMIC_MOVE);
                OpenMark.deleteStarts(installed);
                log.info("Put aside " + installed);
            }
        }
    }

    /**
     * Undo {@link #install()} because the launcher is closed before the new version has opened its window. This must be
     * quick, the computer may be shutting down.
     */
    public synchronized void undoInstall() throws IOException {
        ended = true;
        File own = OpenMark.getOwnFile(launcher.getLauncherBinariesDir());
        File installed = own != null ? findInstalled(own) : null;
        if (installed == null || OpenMark.isWritten(installed)) {
            return;
        }
        File copy = new File(workDir, OWN_COPY_NAME);
        if (!own.isFile() && copy.isFile()) {
            Files.move(copy.toPath(), own.toPath(), StandardCopyOption.ATOMIC_MOVE);
        }
        if (own.isFile()) {
            Files.move(installed.toPath(), new File(workDir, READY_NAME).toPath(), StandardCopyOption.ATOMIC_MOVE);
            OpenMark.deleteStarts(installed);
            log.info("Put aside " + installed + ", because the launcher is closed");
        }
    }

    private String getStartKey() {
        return info.getVersion() + "-start";
    }

    /**
     * The start program takes an older version when it cannot open the new file, and a virus scanner can hold it.
     */
    private static void waitUntilReadable(File file) throws InterruptedException {
        for (int i = 0; i < READABLE_SECONDS * 2; i++) {
            try (ZipFile ignored = new ZipFile(file)) {
                return;
            } catch (IOException e) {
                log.log(Level.INFO, "Waiting for " + file, e);
            }
            Thread.sleep(500);
        }
    }

    /**
     * Remove files that are of no more use, once a new version has opened its window or if there is none.
     */
    public static void forgetFiles(Launcher launcher) {
        for (String name : new String[]{OWN_COPY_NAME, READY_NAME, ANSWER_NAME}) {
            new File(getWorkDir(launcher), name).delete();
        }
    }

    private static UpdateTries getTries(Launcher launcher) {
        return new UpdateTries(new File(launcher.getBaseDir(), "launcher-update.properties"));
    }

    /**
     * Check whether exactly this file was started twice without a window. Another try would only show the player the
     * same error again.
     */
    private boolean hasFailedHere(File binariesDir) throws Exception {
        if (getTries(launcher).hasFailed(info.getSha256())) {
            return true;
        }
        File[] files = binariesDir.listFiles();
        if (files != null) {
            for (File file : files) {
                if (file.getName().endsWith(".jar") && OpenMark.hasFailed(file) && matches(file)) {
                    return true;
                }
            }
        }
        return false;
    }

    private FileLock waitForLock(RandomAccessFile lockFile) throws IOException, InterruptedException {
        for (int i = 0; i < LOCK_SECONDS; i++) {
            try {
                FileLock lock = lockFile.getChannel().tryLock();
                if (lock != null) {
                    return lock;
                }
            } catch (OverlappingFileLockException ignored) {
            }
            Thread.sleep(1000);
        }
        throw new IOException("Another launcher has been busy with the update for too long");
    }

    /**
     * Find the update in the folder of the start program, where another open launcher may have put it.
     */
    private File findInstalled(File own) throws IOException {
        File[] files = own.getParentFile().listFiles();
        if (files != null) {
            for (File file : files) {
                if (file.getName().endsWith(".jar") && getNumber(file.getName()) > getNumber(own.getName())
                        && matches(file)) {
                    log.info("Version " + info.getVersion() + " is already there: " + file);
                    return file;
                }
            }
        }
        return null;
    }

    /**
     * Remove what this or an interrupted update has left. The output of the last test stays, to find out more.
     */
    private void cleanUp(boolean keepReady) {
        File[] files = workDir.listFiles();
        if (files != null) {
            for (File file : files) {
                if (!file.getName().equals("lock") && !file.getName().equals("test.log")
                        && !(keepReady && file.getName().equals(READY_NAME))) {
                    try {
                        FileUtils.forceDelete(file);
                    } catch (IOException e) {
                        log.log(Level.INFO, "Left for the next time: " + file, e);
                    }
                }
            }
        }
    }

    private void download(File file) throws Exception {
        log.info("Downloading " + info.getUrl() + " to " + file);
        listener.downloading(0);
        try (FileOutputStream out = new FileOutputStream(file)) {
            download(info.getUrl(), out, info.getSize(), listener);
            out.getFD().sync();
        }
        if (!matches(file)) {
            throw new IOException("The downloaded file is not the one that latest.json describes: " + file.length()
                    + " bytes, sha256 " + getSha256(file) + ", expected " + info);
        }
    }

    /**
     * Download something. This has limits of its own, because no later repair reaches the players without it.
     */
    static void download(URL url, OutputStream out, long largestSize, Listener listener) throws IOException {
        HttpURLConnection connection = (HttpURLConnection) url.openConnection();
        try {
            connection.setRequestProperty("User-Agent", "Mozilla/5.0 (Java) SKMCLauncher");
            connection.setUseCaches(false);
            connection.setConnectTimeout(CONNECT_TIMEOUT);
            connection.setReadTimeout(READ_TIMEOUT);
            if (connection.getResponseCode() != 200) {
                throw new IOException("Got response code " + connection.getResponseCode() + " for " + url);
            }

            try (InputStream in = connection.getInputStream()) {
                byte[] data = new byte[8192];
                long done = 0;
                int percent = 0;
                int length;
                while ((length = in.read(data)) >= 0) {
                    done += length;
                    if (done > largestSize) {
                        throw new IOException("Got more than " + largestSize + " bytes from " + url);
                    }
                    out.write(data, 0, length);
                    if (listener != null && done * 100 / largestSize > percent) {
                        percent = (int) (done * 100 / largestSize);
                        listener.downloading(percent);
                    }
                }
            }
        } finally {
            connection.disconnect();
        }
    }

    private boolean matches(File file) throws IOException {
        return file.length() == info.getSize() && getSha256(file).equalsIgnoreCase(info.getSha256());
    }

    private static String getSha256(File file) throws IOException {
        MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IOException(e);
        }
        try (InputStream in = new FileInputStream(file)) {
            byte[] data = new byte[8192];
            int length;
            while ((length = in.read(data)) >= 0) {
                digest.update(data, 0, length);
            }
        }
        StringBuilder builder = new StringBuilder();
        for (byte b : digest.digest()) {
            builder.append(String.format("%02x", b));
        }
        return builder.toString();
    }

    /**
     * Let the new version build its window in a process of its own, without showing it.
     */
    private void test(File file) throws Exception {
        try (ZipFile zip = new ZipFile(file)) {
            // A version that does not know the test would open an error window on the player's screen
            if (zip.getEntry(SELF_TEST_CLASS) == null) {
                throw new IOException("The new version cannot be tested, so it is not installed");
            }
        }

        File output = new File(workDir, "test.log");
        File dir = Files.createTempDirectory(workDir.toPath(), "test").toFile();
        File result = new File(workDir, dir.getName() + ".txt");

        final Process process = new ProcessBuilder(StartProgram.getJava(), "-Dapple.awt.UIElement=true",
                "-cp", file.getPath(), "com.skcraft.launcher.FancyLauncher",
                "--self-test", result.getPath(), "--dir", dir.getPath())
                .directory(dir)
                .redirectErrorStream(true)
                .redirectOutput(output)
                .start();
        Thread endWithLauncher = new Thread() {
            @Override
            public void run() {
                process.destroyForcibly();
            }
        };
        Runtime.getRuntime().addShutdownHook(endWithLauncher);
        try {
            if (!process.waitFor(TEST_SECONDS, TimeUnit.SECONDS)) {
                throw new IOException("The new version did not finish its test in time");
            }
        } finally {
            process.destroyForcibly();
            process.waitFor(10, TimeUnit.SECONDS);
            try {
                Runtime.getRuntime().removeShutdownHook(endWithLauncher);
            } catch (IllegalStateException ignored) {
                // The launcher is just being closed
            }
        }

        String answer = result.isFile() ? FileUtils.readFileToString(result, "UTF-8").trim() : "nothing";
        if (process.exitValue() != 0 || !answer.equals("ok " + info.getVersion())) {
            String text = FileUtils.readFileToString(output, "UTF-8");
            throw new IOException("The new version " + info.getVersion() + " failed its test: exit code "
                    + process.exitValue() + ", answer: " + answer + "\n"
                    + text.substring(0, Math.min(4000, text.length())));
        }
        log.info("The new version passed its test: " + answer);
    }

    private File install(File file, File binariesDir) throws Exception {
        // Above every number that is there, because the start program takes the highest one, whatever the clock says
        long number = System.currentTimeMillis();
        File[] files = binariesDir.listFiles();
        if (files == null) {
            throw new IOException("Cannot read " + binariesDir);
        }
        for (File other : files) {
            number = Math.max(number, getNumber(other.getName()) + 1);
        }

        File target = new File(binariesDir, number + ".jar");
        move(file, target);
        log.info("Installed version " + info.getVersion() + " as " + target);
        return target;
    }

    private static void move(File file, File target) throws IOException, InterruptedException {
        for (int i = 1; ; i++) {
            try {
                Files.move(file.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE);
                return;
            } catch (IOException e) {
                // Virus scanners hold a new file for a moment
                if (i == 10) {
                    throw e;
                }
                Thread.sleep(1000);
            }
        }
    }

    /**
     * Remove newer versions that have never opened their window. The start program would pick such a version at every
     * later start, and the player could not get back to one that works.
     *
     * @return true if the start program will pick the running version again
     */
    public static boolean takeBack(Launcher launcher) throws Exception {
        File binariesDir = launcher.getLauncherBinariesDir();
        File own = OpenMark.getOwnFile(binariesDir);
        File[] files = binariesDir.listFiles();
        if (own == null || files == null) {
            return false;
        }
        File copy = new File(getWorkDir(launcher), OWN_COPY_NAME);
        if (!own.isFile() && copy.isFile()) {
            log.info("Putting the running version back: " + own);
            move(copy, own);
        }
        if (!own.isFile()) {
            return false;
        }
        boolean done = true;
        for (File file : files) {
            if (getNumber(file.getName()) > getNumber(own.getName())) {
                String sha256 = null;
                // The player may have opened it once more, and Windows keeps the file until that has ended
                for (int i = 0; i < TAKE_BACK_SECONDS && !OpenMark.isWritten(file); i++) {
                    try {
                        sha256 = sha256 != null ? sha256 : getSha256(file);
                    } catch (IOException e) {
                        log.log(Level.INFO, "Cannot read " + file, e);
                    }
                    if ((sha256 != null || i > READABLE_SECONDS) && file.delete() || !file.exists()) {
                        break;
                    }
                    Thread.sleep(1000);
                }
                if (file.exists()) {
                    log.info("Kept " + file);
                    done = false;
                } else {
                    log.info("Took back " + file);
                    OpenMark.deleteStarts(file);
                    try {
                        if (sha256 != null) {
                            getTries(launcher).countFailedStart(sha256);
                        }
                    } catch (IOException e) {
                        log.log(Level.WARNING, "Cannot remember that this version has failed", e);
                    }
                }
            }
        }
        return done;
    }

    /**
     * Get the number of a launcher file.
     *
     * @return the number, or -1 if this is not a launcher file
     */
    static long getNumber(String name) {
        Matcher matcher = BINARY_PATTERN.matcher(name);
        return matcher.matches() ? Long.parseLong(matcher.group(1)) : -1;
    }

}
