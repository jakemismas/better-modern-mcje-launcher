/*
 * SK's Minecraft Launcher
 * Copyright (C) 2010-2014 Albert Pham <http://www.sk89q.com> and contributors
 * Please see LICENSE.txt for license information.
 */

package com.skcraft.launcher.crashreport;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Minimal AWS Signature V4 PUT client for an S3-compatible endpoint
 * (DigitalOcean Spaces). Exists so crash reporting does not have to pull
 * the multi-megabyte AWS SDK into the shadow jar.
 */
public final class SpacesUploader {

    // The slowest line that still gets a report through, below that the attempt is given up
    private static final int MIN_BYTES_PER_SECOND = 20 * 1024;
    private static final int BASE_LIMIT_SECONDS = 30;

    private final String host;
    private final String region;
    private final String accessKey;
    private final String secretKey;

    public SpacesUploader(String host, String region, String accessKey, String secretKey) {
        this.host = host;
        this.region = region;
        this.accessKey = accessKey;
        this.secretKey = secretKey;
    }

    /**
     * PUT the payload at the given object key. Ends within a time limit that
     * grows with the payload, also when the server never answers.
     *
     * @param objectKey object key, restricted to [A-Za-z0-9._/-] so no URI encoding is needed
     * @param payload the object bytes
     * @param contentType the Content-Type to store
     * @throws IOException on any failure, including a non-2xx response
     */
    public void put(String objectKey, byte[] payload, String contentType) throws IOException {
        if (!objectKey.matches("[A-Za-z0-9._/-]+")) {
            throw new IOException("Unsafe object key: " + objectKey);
        }

        SimpleDateFormat amzFormat = new SimpleDateFormat("yyyyMMdd'T'HHmmss'Z'", Locale.ROOT);
        amzFormat.setTimeZone(TimeZone.getTimeZone("UTC"));
        Date now = new Date();
        String amzDate = amzFormat.format(now);
        String dateStamp = amzDate.substring(0, 8);

        String payloadHash = hex(sha256(payload));
        String canonicalUri = "/" + objectKey;

        // Only host and the x-amz-* headers are signed; Content-Type stays unsigned,
        // which SigV4 permits and which keeps the canonical form simple.
        String canonicalHeaders = "host:" + host + "\n"
                + "x-amz-content-sha256:" + payloadHash + "\n"
                + "x-amz-date:" + amzDate + "\n";
        String signedHeaders = "host;x-amz-content-sha256;x-amz-date";

        String canonicalRequest = "PUT\n" + canonicalUri + "\n\n"
                + canonicalHeaders + "\n" + signedHeaders + "\n" + payloadHash;

        String scope = dateStamp + "/" + region + "/s3/aws4_request";
        String stringToSign = "AWS4-HMAC-SHA256\n" + amzDate + "\n" + scope + "\n"
                + hex(sha256(canonicalRequest.getBytes(StandardCharsets.UTF_8)));

        byte[] kDate = hmac(("AWS4" + secretKey).getBytes(StandardCharsets.UTF_8), dateStamp);
        byte[] kRegion = hmac(kDate, region);
        byte[] kService = hmac(kRegion, "s3");
        byte[] kSigning = hmac(kService, "aws4_request");
        String signature = hex(hmac(kSigning, stringToSign));

        String authorization = "AWS4-HMAC-SHA256 Credential=" + accessKey + "/" + scope
                + ", SignedHeaders=" + signedHeaders
                + ", Signature=" + signature;

        int limit = (BASE_LIMIT_SECONDS + payload.length / MIN_BYTES_PER_SECOND) * 1000;

        HttpURLConnection conn = (HttpURLConnection) new URL("https://" + host + canonicalUri).openConnection();
        conn.setRequestMethod("PUT");
        conn.setConnectTimeout(10000);
        // The last part may still be on its way when the wait for the answer begins
        conn.setReadTimeout(limit);
        conn.setDoOutput(true);
        conn.setFixedLengthStreamingMode(payload.length);
        conn.setRequestProperty("Host", host);
        conn.setRequestProperty("x-amz-content-sha256", payloadHash);
        conn.setRequestProperty("x-amz-date", amzDate);
        conn.setRequestProperty("Authorization", authorization);
        conn.setRequestProperty("Content-Type", contentType);

        // Writing has no time limit of its own, so it runs in a thread that can be left behind
        FutureTask<Void> task = new FutureTask<>(() -> {
            send(conn, payload);
            return null;
        });
        startDaemon(task);

        try {
            task.get(limit, TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            // Can block as well when the line is stuck
            startDaemon(conn::disconnect);
            throw new IOException("Upload not finished after " + limit / 1000 + " seconds");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Upload interrupted", e);
        } catch (ExecutionException e) {
            if (e.getCause() instanceof IOException) {
                throw (IOException) e.getCause();
            }
            throw new IOException("Upload failed: " + e.getCause(), e.getCause());
        }
    }

    private static void startDaemon(Runnable task) {
        Thread thread = new Thread(task, "MCJE-Upload");
        thread.setDaemon(true);
        thread.start();
    }

    private static void send(HttpURLConnection conn, byte[] payload) throws IOException {
        try {
            OutputStream out = conn.getOutputStream();
            out.write(payload);
            out.flush();
            out.close();

            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) {
                throw new IOException("Upload failed with HTTP " + code + ": " + readErrorSnippet(conn));
            }
        } finally {
            conn.disconnect();
        }
    }

    private static String readErrorSnippet(HttpURLConnection conn) {
        try {
            InputStream err = conn.getErrorStream();
            if (err == null) {
                return "(no body)";
            }
            byte[] buf = new byte[1024];
            int n = err.read(buf);
            err.close();
            return n > 0 ? new String(buf, 0, n, StandardCharsets.UTF_8) : "(empty body)";
        } catch (IOException e) {
            return "(unreadable body)";
        }
    }

    private static byte[] sha256(byte[] data) throws IOException {
        try {
            return MessageDigest.getInstance("SHA-256").digest(data);
        } catch (Exception e) {
            throw new IOException("SHA-256 unavailable", e);
        }
    }

    private static byte[] hmac(byte[] key, String data) throws IOException {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            return mac.doFinal(data.getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) {
            throw new IOException("HmacSHA256 unavailable", e);
        }
    }

    private static String hex(byte[] data) {
        StringBuilder sb = new StringBuilder(data.length * 2);
        for (byte b : data) {
            sb.append(Character.forDigit((b >> 4) & 0xF, 16));
            sb.append(Character.forDigit(b & 0xF, 16));
        }
        return sb.toString();
    }
}
