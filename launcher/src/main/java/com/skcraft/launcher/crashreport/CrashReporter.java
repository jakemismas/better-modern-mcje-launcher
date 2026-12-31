/*
 * SK's Minecraft Launcher
 * Copyright (C) 2010-2014 Albert Pham <http://www.sk89q.com> and contributors
 * Please see LICENSE.txt for license information.
 */

package com.skcraft.launcher.crashreport;

import com.skcraft.launcher.Instance;
import com.skcraft.launcher.Launcher;
import com.skcraft.launcher.auth.Session;
import com.skcraft.launcher.dialog.ProcessConsoleFrame;
import com.skcraft.launcher.util.Redactor;
import lombok.extern.java.Log;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TimeZone;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

import static com.skcraft.launcher.util.SharedLocale.tr;

/**
 * Collects a diagnostic bundle after a game crash, a user force close (likely
 * hang), a launch failure, or a pack update failure, and uploads it to the
 * crash bucket. The bundle is written to disk first and only deleted once it
 * has arrived; what is left goes out at the next start. Never blocks or fails
 * the launch flow: every entry point swallows its own errors.
 */
@Log
public final class CrashReporter {

    public static final String KIND_GAME_CRASH = "game-crash";
    public static final String KIND_FORCE_CLOSED = "force-closed";
    public static final String KIND_LAUNCH_FAILURE = "launch-failure";
    public static final String KIND_UPDATE_FAILURE = "update-failure";

    private static final long LATEST_LOG_CAP = 512 * 1024;
    private static final long DEBUG_LOG_CAP = 256 * 1024;
    private static final long CRASH_REPORT_CAP = 1024 * 1024;
    private static final long HS_ERR_CAP = 512 * 1024;
    private static final int CONSOLE_CHAR_CAP = 256 * 1024;
    private static final long MIN_UPLOAD_INTERVAL_MS = 2 * 60 * 1000;

    /** Only counts reports that arrived, so that a failed one does not block the next. */
    private static volatile long lastUploadTime = 0;
    private static final Set<Thread> running = ConcurrentHashMap.newKeySet();

    private CrashReporter() {
    }

    /**
     * Report a game process that ended abnormally: nonzero exit, or a user
     * force close (which usually means a hang and can surface either exit
     * code, so the caller triggers on either signal). The frame shows what
     * becomes of the report.
     * Must be called on the event dispatch thread (reads Swing state).
     */
    public static void reportCrash(Launcher launcher, Instance instance, Session session,
                                   Date launchStart, ProcessConsoleFrame frame) {
        try {
            if (!isEnabled(launcher)) {
                frame.setReportState(tr("console.reportNone"));
                return;
            }

            final Date crashTime = new Date();
            final boolean userKilled = frame.isUserKilled();
            final String kind = userKilled ? KIND_FORCE_CLOSED : KIND_GAME_CRASH;
            final Integer exitCode = frame.getLastExitCode();
            final String consoleText = capTail(frame.getMessageLog().getPastableText(), CONSOLE_CHAR_CAP);

            frame.getMessageLog().log("(!!) Uploading " + kind + " report to MCJE (disable with "
                    + "crashReportingEnabled=false in config.json)...\n", null);
            frame.setReportState(tr("console.reportSending"));

            start(() -> {
                Delivery delivery = new Delivery();
                try {
                    deliver(launcher, instance, session, launchStart, crashTime,
                            kind, exitCode, consoleText, null, delivery);
                    frame.getMessageLog().log("(!!) Report uploaded as " + delivery.key + "\n", null);
                    frame.setReportState(tr("console.reportSent"));
                } catch (Throwable t) {
                    log.log(Level.WARNING, "Crash report upload failed", t);
                    frame.getMessageLog().log("(!!) Report upload failed: " + t.getMessage() + "\n", null);
                    frame.setReportState(tr(delivery.kept ? "console.reportKept" : "console.reportFailed"));
                }
            });
        } catch (Throwable t) {
            log.log(Level.WARNING, "Crash reporter failed to start", t);
        }
    }

    /**
     * Report a launch that failed before or while creating the game process
     * (the game may never have started, so game logs may not exist).
     */
    public static void reportLaunchFailure(Launcher launcher, Instance instance, Session session,
                                           Throwable failure) {
        reportFailure(launcher, instance, session, KIND_LAUNCH_FAILURE, failure);
    }

    /**
     * Report a pack update or download that failed before launch.
     */
    public static void reportUpdateFailure(Launcher launcher, Instance instance, Session session,
                                           Throwable failure) {
        reportFailure(launcher, instance, session, KIND_UPDATE_FAILURE, failure);
    }

    private static void reportFailure(Launcher launcher, Instance instance, Session session,
                                      String kind, Throwable failure) {
        try {
            if (!isEnabled(launcher)) {
                return;
            }

            final Date reportTime = new Date();

            start(() -> {
                try {
                    deliver(launcher, instance, session, reportTime, reportTime,
                            kind, null, null, failure, new Delivery());
                } catch (Throwable t) {
                    log.log(Level.WARNING, kind + " report upload failed", t);
                }
            });
        } catch (Throwable t) {
            log.log(Level.WARNING, "Crash reporter failed to start", t);
        }
    }

    /**
     * Send the reports that did not get out last time, in the background.
     */
    public static void sendKept(Launcher launcher) {
        try {
            if (!isConfigured(launcher)) {
                return;
            }

            // Not tracked in "running": these stay on disk, so nothing has to wait for them
            Thread thread = new Thread(() -> {
                ReportStore store = getStore(launcher);
                for (String name : store.prune()) {
                    try (ReportStore.Claim claim = store.claim(name)) {
                        if (claim != null) {
                            byte[] bundle = claim.read();
                            if (isReadable(bundle)) {
                                upload(launcher, ReportStore.keyFor(name), bundle);
                            } else {
                                log.warning("Dropping damaged report " + name);
                            }
                            claim.delete();
                        }
                    } catch (Throwable t) {
                        log.log(Level.WARNING, "Kept report " + name + " could not be sent", t);
                    }
                }
            }, "MCJE-KeptReports");
            thread.setDaemon(true);
            thread.start();
        } catch (Throwable t) {
            log.log(Level.WARNING, "Crash reporter failed to start", t);
        }
    }

    /**
     * Wait until the reports of this run have arrived or failed.
     *
     * @param limitMs the longest time to wait, in milliseconds
     */
    public static void awaitReports(long limitMs) {
        long end = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(limitMs);
        try {
            for (Thread thread : running) {
                long left = TimeUnit.NANOSECONDS.toMillis(end - System.nanoTime());
                if (left > 0) {
                    thread.join(left);
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static void start(Runnable task) {
        Thread thread = new Thread(() -> {
            try {
                task.run();
            } finally {
                running.remove(Thread.currentThread());
            }
        }, "MCJE-CrashReporter");
        thread.setDaemon(true);
        running.add(thread);
        thread.start();
    }

    private static boolean isConfigured(Launcher launcher) {
        if (!launcher.getConfig().isCrashReportingEnabled()) {
            return false;
        }

        // When not configured at build time, stay silent.
        String accessKey = launcher.getProperties().getProperty("crashReportAccessKey", "");
        return !accessKey.isEmpty() && !accessKey.contains("${");
    }

    private static boolean isEnabled(Launcher launcher) {
        if (!isConfigured(launcher)) {
            return false;
        }

        long now = System.currentTimeMillis();
        if (now - lastUploadTime < MIN_UPLOAD_INTERVAL_MS) {
            log.info("Skipping crash report upload (rate limited)");
            return false;
        }

        return true;
    }

    private static ReportStore getStore(Launcher launcher) {
        return new ReportStore(new File(launcher.getBaseDir(), "reports"));
    }

    /** What became of a report, also when sending it failed. */
    private static final class Delivery {
        private String key;
        private boolean kept;
    }

    private static void deliver(Launcher launcher, Instance instance, Session session,
                                Date launchStart, Date reportTime, String kind, Integer exitCode,
                                String consoleText, Throwable failure, Delivery delivery) throws IOException {
        byte[] bundle = buildBundle(launcher, instance, session, launchStart, reportTime,
                kind, exitCode, consoleText, failure);

        String uuid = sanitize(session != null ? session.getUuid() : null, "unknown-player");
        String inst = sanitize(instance != null ? instance.getName() : null, "unknown-instance");
        String name = ReportStore.nameFor(reportTime, suffixFor(kind, exitCode), uuid, inst);
        delivery.key = ReportStore.keyFor(name);

        ReportStore.Claim claim = null;
        try {
            claim = getStore(launcher).save(name, bundle);
            delivery.kept = true;
        } catch (IOException e) {
            log.log(Level.WARNING, "Report could not be kept on disk, sending it only once", e);
        }

        try {
            upload(launcher, delivery.key, bundle);
            lastUploadTime = System.currentTimeMillis();
            if (claim != null) {
                try {
                    claim.delete();
                } catch (IOException e) {
                    log.log(Level.WARNING, "Sent report could not be deleted", e);
                }
            }
        } finally {
            if (claim != null) {
                claim.close();
            }
        }
    }

    private static void upload(Launcher launcher, String key, byte[] bundle) throws IOException {
        String host = launcher.getProperties().getProperty("crashReportHost");
        String region = launcher.getProperties().getProperty("crashReportRegion", "us-east-1");
        String accessKey = launcher.getProperties().getProperty("crashReportAccessKey");
        String secretKey = launcher.getProperties().getProperty("crashReportSecretKey");

        new SpacesUploader(host, region, accessKey, secretKey).put(key, bundle, "application/zip");

        log.info("Uploaded report " + key + " (" + bundle.length + " bytes)");
    }

    /**
     * Check that a kept file is still a whole zip, for example after a power cut.
     */
    private static boolean isReadable(byte[] bundle) {
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(bundle))) {
            byte[] buf = new byte[8192];
            int entries = 0;
            while (zip.getNextEntry() != null) {
                // Reading to the end is what checks the entry
                while (zip.read(buf) >= 0) {
                }
                entries++;
            }
            return entries > 0;
        } catch (IOException | IllegalArgumentException e) {
            return false;
        }
    }

    private static String suffixFor(String kind, Integer exitCode) {
        if (KIND_GAME_CRASH.equals(kind)) {
            return "exit" + exitCode;
        } else if (KIND_FORCE_CLOSED.equals(kind)) {
            return "userkilled";
        } else if (KIND_UPDATE_FAILURE.equals(kind)) {
            return "updatefail";
        } else {
            return "launchfail";
        }
    }

    private static byte[] buildBundle(Launcher launcher, Instance instance, Session session,
                                      Date launchStart, Date reportTime, String kind, Integer exitCode,
                                      String consoleText, Throwable failure) throws IOException {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        ZipOutputStream zip = new ZipOutputStream(buffer);

        // hs_err_pid files contain the whole start command, login key included
        String[] secrets = {
                session != null ? session.getAccessToken() : null,
                session != null ? session.getSessionToken() : null,
                launcher.getConfig().getProxyPassword()
        };

        putEntry(zip, "info.txt", buildInfo(launcher, instance, session, reportTime,
                kind, exitCode, failure), secrets);

        if (consoleText != null && !consoleText.isEmpty()) {
            putEntry(zip, "console.txt", consoleText, secrets);
        }

        if (failure != null) {
            StringWriter sw = new StringWriter();
            failure.printStackTrace(new PrintWriter(sw));
            putEntry(zip, "exception.txt", sw.toString(), secrets);
        }

        if (instance != null) {
            File contentDir = instance.getContentDir();
            long cutoff = launchStart.getTime() - 60 * 1000;

            addFileTail(zip, new File(contentDir, "logs/latest.log"), "latest.log", LATEST_LOG_CAP, secrets);
            addFileTail(zip, new File(contentDir, "logs/debug.log"), "debug.log", DEBUG_LOG_CAP, secrets);

            for (File report : newestMatching(new File(contentDir, "crash-reports"),
                    "crash-", cutoff, 3)) {
                addFileTail(zip, report, "crash-reports/" + report.getName(), CRASH_REPORT_CAP, secrets);
            }

            // A hard JVM crash writes hs_err_pid<n>.log into the working directory
            // and often leaves no crash report and no useful latest.log.
            for (File hsErr : newestMatching(contentDir, "hs_err_pid", cutoff, 2)) {
                addFileTail(zip, hsErr, hsErr.getName(), HS_ERR_CAP, secrets);
            }
        }

        zip.close();
        return buffer.toByteArray();
    }

    private static String buildInfo(Launcher launcher, Instance instance, Session session,
                                    Date reportTime, String kind, Integer exitCode, Throwable failure) {
        SimpleDateFormat format = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.ROOT);
        format.setTimeZone(TimeZone.getTimeZone("UTC"));

        StringBuilder sb = new StringBuilder();
        sb.append("time=").append(format.format(reportTime)).append('\n');
        sb.append("kind=").append(kind).append('\n');
        if (exitCode != null) {
            sb.append("exitCode=").append(exitCode).append('\n');
        }
        if (failure != null) {
            sb.append("exception=").append(failure.getClass().getName())
                    .append(": ").append(failure.getMessage()).append('\n');
        }
        sb.append("launcherVersion=").append(launcher.getVersion()).append('\n');
        if (instance != null) {
            sb.append("instanceName=").append(instance.getName()).append('\n');
            sb.append("instanceTitle=").append(instance.getTitle()).append('\n');
            sb.append("instanceVersion=").append(instance.getVersion()).append('\n');
            sb.append("manifestUrl=").append(instance.getManifestURL()).append('\n');
        }
        if (session != null) {
            sb.append("player=").append(session.getName()).append('\n');
            sb.append("uuid=").append(session.getUuid()).append('\n');
        }
        sb.append("os=").append(System.getProperty("os.name"))
                .append(' ').append(System.getProperty("os.version"))
                .append(' ').append(System.getProperty("os.arch")).append('\n');
        sb.append("launcherJava=").append(System.getProperty("java.version"))
                .append(" (").append(System.getProperty("java.vendor")).append(")\n");
        sb.append("configuredRuntime=").append(launcher.getConfig().getJavaRuntime()).append('\n');
        sb.append("memory=").append(launcher.getConfig().getMinMemory())
                .append('-').append(launcher.getConfig().getMaxMemory()).append("MB\n");
        return sb.toString();
    }

    private static List<File> newestMatching(File dir, String prefix, long cutoff, int max) {
        File[] files = dir.listFiles(f -> f.isFile() && f.getName().startsWith(prefix)
                && f.lastModified() >= cutoff);
        if (files == null) {
            return new ArrayList<>();
        }
        Arrays.sort(files, Comparator.comparingLong(File::lastModified).reversed());
        return new ArrayList<>(Arrays.asList(files).subList(0, Math.min(files.length, max)));
    }

    private static void addFileTail(ZipOutputStream zip, File file, String entryName, long cap,
                                    String[] secrets) throws IOException {
        if (!file.isFile()) {
            return;
        }

        long length = file.length();
        long skip = Math.max(0, length - cap);

        // One byte per character both ways, so the file stays as it is whatever its encoding
        String text;
        try {
            text = new String(readFrom(file, skip), StandardCharsets.ISO_8859_1);
        } catch (IOException e) {
            // Another program holds it. The rest of the report is still worth sending.
            log.log(Level.WARNING, "Left out of the report: " + file, e);
            return;
        }

        zip.putNextEntry(new ZipEntry(entryName));
        if (skip > 0) {
            text = dropBrokenLine(text);
            zip.write(("[truncated: showing last " + cap + " of " + length + " bytes]\n")
                    .getBytes(StandardCharsets.UTF_8));
        }
        zip.write(Redactor.redact(text, secrets).getBytes(StandardCharsets.ISO_8859_1));
        zip.closeEntry();
    }

    private static byte[] readFrom(File file, long skip) throws IOException {
        try (FileInputStream in = new FileInputStream(file)) {
            long skipped = 0;
            while (skipped < skip) {
                long n = in.skip(skip - skipped);
                if (n <= 0) {
                    break;
                }
                skipped += n;
            }

            ByteArrayOutputStream tail = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) {
                tail.write(buf, 0, n);
            }
            return tail.toByteArray();
        }
    }

    /**
     * Take away the first line of a text that was cut, because nobody would recognize the rest of a login key.
     */
    private static String dropBrokenLine(String text) {
        int end = text.indexOf('\n');
        return end >= 0 && end < text.length() - 1 ? text.substring(end + 1) : text;
    }

    private static void putEntry(ZipOutputStream zip, String name, String content,
                                 String[] secrets) throws IOException {
        zip.putNextEntry(new ZipEntry(name));
        zip.write(Redactor.redact(content, secrets).getBytes(StandardCharsets.UTF_8));
        zip.closeEntry();
    }

    private static String capTail(String text, int maxChars) {
        if (text == null || text.length() <= maxChars) {
            return text;
        }
        return "[truncated]\n" + dropBrokenLine(text.substring(text.length() - maxChars));
    }

    private static String sanitize(String value, String fallback) {
        if (value == null || value.isEmpty()) {
            return fallback;
        }
        String cleaned = value.replaceAll("[^A-Za-z0-9._-]", "_");
        return cleaned.isEmpty() ? fallback : cleaned;
    }
}
