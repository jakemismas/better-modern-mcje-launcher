/*
 * SK's Minecraft Launcher
 * Copyright (C) 2010-2014 Albert Pham <http://www.sk89q.com> and contributors
 * Please see LICENSE.txt for license information.
 */

package com.skcraft.launcher.install;

import com.google.common.base.Charsets;
import com.google.common.base.Strings;
import com.google.common.hash.HashFunction;
import com.google.common.hash.Hashing;
import com.google.common.util.concurrent.Futures;
import com.google.common.util.concurrent.ListenableFuture;
import com.google.common.util.concurrent.ListeningExecutorService;
import com.google.common.util.concurrent.MoreExecutors;
import com.skcraft.concurrency.ProgressObservable;
import com.skcraft.launcher.LauncherException;
import com.skcraft.launcher.util.FileUtils;
import com.skcraft.launcher.util.HttpRequest;
import com.skcraft.launcher.util.SharedLocale;
import lombok.Getter;
import lombok.NonNull;
import lombok.Setter;
import lombok.extern.java.Log;

import java.io.File;
import java.io.IOException;
import java.net.URL;
import java.util.*;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.logging.Level;
import java.util.regex.Pattern;

import static com.skcraft.launcher.util.SharedLocale.tr;

@Log
public class HttpDownloader implements Downloader {

    private static final long RESUME_PROGRESS = 256 * 1024;
    private static final long MEGABYTE = 1024 * 1024;
    private static final Pattern SHA1 = Pattern.compile("[0-9a-fA-F]{40}");

    private final Random random = new Random();
    private final HashFunction hf = Hashing.sha1();

    private final File tempDir;
    @Getter @Setter private int threadCount = 6;
    @Getter @Setter private int retryDelay = 2000;
    @Getter @Setter private int tryCount = 3;
    @Getter @Setter private int silenceLimit = 60;
    @Getter @Setter private int failuresInRowLimit = 10;

    private List<HttpDownloadJob> queue = new ArrayList<HttpDownloadJob>();
    private final Set<String> usedKeys = new HashSet<String>();

    private final List<HttpDownloadJob> running = new ArrayList<HttpDownloadJob>();
    private final List<HttpDownloadJob> failed = new ArrayList<HttpDownloadJob>();
    private long downloaded = 0;
    private long total = 0;
    private int left = 0;
    private int finished = 0;
    private int failuresInRow = 0;
    private IOException saveFailure;
    private volatile boolean stopped = false;

    /**
     * Create a new downloader using the given executor.
     *
     * @param tempDir the temporary directory
     */
    public HttpDownloader(@NonNull File tempDir) {
        this.tempDir = tempDir;
    }

    /**
     * Make sure that we aren't re-using hash IDs.
     *
     * @param baseKey the key to make unique
     * @return a unique key
     */
    private String createUniqueKey(String baseKey) {
        String key = baseKey;
        int i = 0;
        while (usedKeys.contains(key)) {
            key = baseKey + "_" + (i++);
        }
        usedKeys.add(key);
        return key;
    }

    @Override
    public File download(@NonNull List<URL> urls, @NonNull String key, long size, String name) {
        return download(urls, key, size, name, null);
    }

    @Override
    public synchronized File download(@NonNull List<URL> urls, @NonNull String key, long size, String name,
                                      String expectedHash) {
        if (urls.isEmpty()) {
            throw new IllegalArgumentException("Can't download empty list of URLs");
        }

        String hash = hf.hashString(Strings.nullToEmpty(key) + urls.get(0), Charsets.UTF_8).toString();
        hash = createUniqueKey(hash);
        File tempFile = new File(tempDir, hash.substring(0, 2) + "/" + hash);

        // If the file is already downloaded (such as from before), then don't re-download
        if (!isComplete(tempFile, expectedHash)) {
            total += size;
            left++;
            queue.add(new HttpDownloadJob(tempFile, urls, size, name != null ? name : tempFile.getName(), expectedHash));
        }

        return tempFile;
    }

    /**
     * Check a file that has been downloaded. Lists of old packs have entries without a fingerprint.
     */
    private static boolean isComplete(File file, String expectedHash) {
        if (!hasHash(expectedHash)) {
            return file.length() > 0;
        }

        try {
            return file.isFile() && FileUtils.getShaHash(file).equalsIgnoreCase(expectedHash);
        } catch (IOException e) {
            log.log(Level.WARNING, "Failed to check " + file, e);
            return false;
        }
    }

    private static boolean hasHash(String expectedHash) {
        return expectedHash != null && SHA1.matcher(expectedHash).matches();
    }

    @Override
    public File download(URL url, String key, long size, String name) {
        List<URL> urls = new ArrayList<URL>();
        urls.add(url);
        return download(urls, key, size, name);
    }

    /**
     * Prevent further downloads from being queued and download queued files.
     *
     * @throws InterruptedException thrown on interruption
     * @throws IOException thrown on I/O error
     * @throws LauncherException thrown if files can't be downloaded
     */
    public void execute() throws InterruptedException, IOException, LauncherException {
        synchronized (this) {
            queue = Collections.unmodifiableList(queue);
        }

        checkFreeSpace();

        ListeningExecutorService executor = MoreExecutors.listeningDecorator(
                Executors.newFixedThreadPool(threadCount));

        try {
            List<ListenableFuture<?>> futures = new ArrayList<ListenableFuture<?>>();

            synchronized (this) {
                for (HttpDownloadJob job : queue) {
                    futures.add(executor.submit(job));
                }
            }

            try {
                waitFor(Futures.allAsList(futures));
            } catch (ExecutionException e) {
                throw new IOException("Something went wrong", e);
            }

            synchronized (this) {
                if (failed.size() > 0) {
                    throw createFailure();
                }
            }
        } finally {
            stopped = true;
            executor.shutdownNow();
            abortRunning();
        }
    }

    /**
     * End what is still running after a cancel or a failure. A request that stays open
     * keeps its file open as well, and Windows then refuses to rename that file.
     */
    private void abortRunning() {
        final List<HttpDownloadJob> jobs;
        synchronized (this) {
            jobs = new ArrayList<HttpDownloadJob>(running);
        }

        if (jobs.isEmpty()) {
            return;
        }

        // In the background, because closing can itself wait for a dead connection
        Thread thread = new Thread("Download Abort") {
            @Override
            public void run() {
                for (HttpDownloadJob job : jobs) {
                    HttpRequest request = job.request;
                    if (request != null) {
                        request.abort();
                    }
                }
            }
        };
        thread.setDaemon(true);
        thread.start();
    }

    private void checkFreeSpace() throws LauncherException {
        if (queue.isEmpty()) {
            return;
        }

        tempDir.mkdirs();
        long free = tempDir.getUsableSpace();

        // Zero is also the answer when the system does not know
        if (free > 0 && free < total) {
            throw new LauncherException("Not enough space for " + total + " bytes, only " + free + " free",
                    tr("downloader.notEnoughSpace", total / MEGABYTE + 1, free / MEGABYTE));
        }
    }

    /**
     * Wait for all downloads, but not for ever: a dead connection does not report anything.
     */
    private void waitFor(Future<?> all) throws InterruptedException, ExecutionException, LauncherException {
        int silentSeconds = 0;
        int lastFinished = 0;

        while (true) {
            try {
                all.get(1, TimeUnit.SECONDS);
                return;
            } catch (TimeoutException ignored) {
            }

            synchronized (this) {
                if (saveFailure != null) {
                    throw createFailure();
                }

                if (failuresInRow >= failuresInRowLimit) {
                    log.warning(failuresInRow + " downloads in a row have failed, giving up");
                    throw createFailure();
                }

                boolean arrived = finished != lastFinished;
                lastFinished = finished;
                for (HttpDownloadJob job : running) {
                    arrived |= job.hasNewBytes();
                }

                // Counted in rounds and not by the clock, the PC may have been asleep
                silentSeconds = arrived ? 0 : silentSeconds + 1;
                if (silentSeconds >= silenceLimit) {
                    log.warning("Nothing has arrived for " + silentSeconds + " seconds, giving up");
                    throw new LauncherException("Connection lost", tr("downloader.connectionLost"));
                }
            }
        }
    }

    private LauncherException createFailure() {
        if (saveFailure != null) {
            return new LauncherException(saveFailure, tr("downloader.saveFailed"));
        }

        IOException cause = failed.get(failed.size() - 1).failure;

        // Nobody has answered since the last file that worked
        boolean silent = failuresInRow > 0;
        for (HttpDownloadJob job : failed.subList(failed.size() - failuresInRow, failed.size())) {
            silent &= !job.answered;
        }

        if (silent) {
            return new LauncherException(cause, tr("downloader.connectionLost"));
        }
        return new LauncherException(cause, tr("downloader.filesFailed", failed.size(), failed.get(0).getName()));
    }

    @Override
    public synchronized double getProgress() {
        if (total <= 0) {
            return -1;
        }

        long downloaded = this.downloaded;
        for (HttpDownloadJob job : running) {
            downloaded += Math.max(0, job.getProgress() * job.size);
        }
        return downloaded / (double) total;
    }

    @Override
    public synchronized String getStatus() {
        String failMessage = tr("downloader.failedCount", failed.size());
        if (running.size() == 1) {
            return tr("downloader.downloadingItem", running.get(0).getName()) +
                    "\n" + running.get(0).getStatus() +
                    "\n" + failMessage;
        } else if (running.size() > 0) {
            StringBuilder builder = new StringBuilder();
            for (HttpDownloadJob job : running) {
                builder.append("\n");
                builder.append(job.getStatus());
            }
            return tr("downloader.downloadingList", queue.size(), left, failed.size()) +
                    builder.toString() +
                    "\n" + failMessage;
        } else {
            return SharedLocale.tr("downloader.noDownloads");
        }
    }

    public class HttpDownloadJob implements Runnable, ProgressObservable {
        private final File destFile;
        private final List<URL> urls;
        private final long size;
        private final String expectedHash;
        @Getter private String name;
        private volatile HttpRequest request;
        private HttpRequest lastRequest;
        private long lastBytes;
        private IOException failure;
        private volatile boolean answered;
        private URL partialUrl;
        private HttpRequest.PartialDownloadInfo partial;

        private HttpDownloadJob(File destFile, List<URL> urls, long size, String name, String expectedHash) {
            this.destFile = destFile;
            this.urls = urls;
            this.size = size;
            this.name = name;
            this.expectedHash = expectedHash;
        }

        @Override
        public void run() {
            try {
                synchronized (HttpDownloader.this) {
                    running.add(this);
                }

                download();

                synchronized (HttpDownloader.this) {
                    downloaded += size;
                    finished++;
                    failuresInRow = 0;
                }
            } catch (IOException e) {
                log.log(Level.WARNING, "Giving up on " + name, e);
                synchronized (HttpDownloader.this) {
                    failure = e;
                    if (e instanceof HttpRequest.SaveException) {
                        saveFailure = e;
                    }
                    failed.add(this);
                    failuresInRow++;
                }
            } catch (InterruptedException e) {
                log.info("Download of " + destFile + " was interrupted");
            } finally {
                synchronized (HttpDownloader.this) {
                    left--;
                    running.remove(this);
                }

                // Each one keeps about 50 KB of connection data, too much for the 10,000 files of a large pack
                request = null;
                lastRequest = null;
            }
        }

        private void download() throws IOException, InterruptedException {
            log.log(Level.INFO, "Downloading " + destFile + " from " + urls);

            File destDir = destFile.getParentFile();
            destDir.mkdirs();
            File tempFile = findTempFile(destDir);

            // Try to download
            download(tempFile);

            destFile.delete();
            if (!tempFile.renameTo(destFile)) {
                throw new IOException(String.format("Failed to rename %s to %s", tempFile, destFile));
            }
        }

        /**
         * A cancelled download can still hold its file for some seconds.
         */
        private File findTempFile(File destDir) throws IOException {
            for (int i = 0; i < 10; i++) {
                File file = new File(destDir, destFile.getName() + ".tmp" + (i > 0 ? i : ""));
                if (!file.exists() || file.delete()) {
                    return file;
                }
            }

            throw new IOException("All temporary files for " + destFile + " are in use");
        }

        private void download(File file) throws IOException, InterruptedException {
            int trial = 0;
            boolean first = true;
            IOException lastException = null;

            do {
                for (URL url : urls) {
                    // Sleep between each trial
                    if (!first) {
                        // The second pause is longer, a short loss of the wifi takes some seconds
                        Thread.sleep((long) (Math.max(1, trial) * (retryDelay / 2 + (random.nextDouble() * retryDelay))));
                    }
                    first = false;

                    try {
                        tryDownloadFrom(url, file);

                        String savedHash = request.getSavedHash();
                        boolean good = savedHash != null && hasHash(expectedHash)
                                ? savedHash.equalsIgnoreCase(expectedHash)
                                : !hasHash(expectedHash) || isComplete(file, expectedHash);
                        if (!good) {
                            partial = null;
                            throw new IOException("The contents of " + url + " are not what the pack asks for");
                        }
                        return;
                    } catch (HttpRequest.SaveException e) {
                        // Another try can't help, and a part of a file only takes up space
                        file.delete();
                        throw e;
                    } catch (IOException e) {
                        log.log(Level.WARNING, "Failed to download " + url, e);
                        lastException = e;
                    }
                }
            } while (++trial < tryCount);

            throw new IOException("Failed to download from " + urls, lastException);
        }

        private void tryDownloadFrom(URL url, File file) throws InterruptedException, IOException {
            // A part from an earlier try is only used if the whole file can be checked at the end
            if (!url.equals(partialUrl) || !hasHash(expectedHash)) {
                partial = null;
            }
            partialUrl = url;
            int tries = 0;

            while (true) {
                long before = partial != null ? partial.getCurrentLength() : 0;

                try {
                    request = HttpRequest.get(url).setRepeatable(false);
                    if (stopped) {
                        throw new InterruptedException();
                    }
                    request.setResumeInfo(partial).execute().expectResponseCode(200).saveContent(file);
                    answered = true;
                    return;
                } catch (HttpRequest.SaveException e) {
                    throw e;
                } catch (IOException e) {
                    // We only want to try to resume a partial download if the request succeeded before
                    // throwing an exception halfway through. If it didn't succeed, just throw the error.
                    if (stopped) {
                        throw new InterruptedException();
                    }

                    answered = request.isConnected();
                    if (!answered) {
                        throw e;
                    } else if (!request.isSuccessCode()) {
                        partial = null;
                        throw e;
                    }

                    Optional<HttpRequest.PartialDownloadInfo> byteRangeSupport = request.canRetryPartial();
                    if (!byteRangeSupport.isPresent()) {
                        partial = null;
                        throw e;
                    }

                    // Counted from the file, because the last bytes may not have reached the disk
                    long length = file.length();
                    partial = new HttpRequest.PartialDownloadInfo(byteRangeSupport.get().getExpectedLength(), length);

                    // A connection that is cut again and again still finishes a large file
                    tries = length - before >= RESUME_PROGRESS ? 0 : tries + 1;
                    if (tries > tryCount) {
                        partial = null;
                        throw e;
                    }

                    log.log(Level.INFO, "Continuing " + url + " after " + length + " bytes", e);
                }
            }
        }

        private boolean hasNewBytes() {
            HttpRequest request = this.request;
            long bytes = request != null ? request.getReadBytes() : 0;
            boolean more = bytes > (request == lastRequest ? lastBytes : 0);
            lastRequest = request;
            lastBytes = bytes;
            return more;
        }

        @Override
        public double getProgress() {
            HttpRequest request = this.request;
            return request != null ? request.getProgress() : -1;
        }

        @Override
        public String getStatus() {
            double progress = getProgress();
            if (progress >= 0) {
                return tr("downloader.jobProgress", name, Math.round(progress * 100 * 100) / 100.0);
            } else {
                return tr("downloader.jobPending", name);
            }
        }
    }
}
