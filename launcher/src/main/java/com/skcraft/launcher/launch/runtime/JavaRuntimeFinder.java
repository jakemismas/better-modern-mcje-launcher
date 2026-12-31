/*
 * SK's Minecraft Launcher
 * Copyright (C) 2010-2014 Albert Pham <http://www.sk89q.com> and contributors
 * Please see LICENSE.txt for license information.
 */

package com.skcraft.launcher.launch.runtime;

import com.skcraft.launcher.model.minecraft.JavaVersion;
import com.skcraft.launcher.util.Environment;
import com.skcraft.launcher.util.Platform;
import lombok.extern.java.Log;

import java.io.File;
import java.util.*;
import java.util.stream.Collectors;

/**
 * Finds the best Java runtime to use.
 */
@Log
public final class JavaRuntimeFinder {

    private JavaRuntimeFinder() {
    }

    /**
     * Get all available Java runtimes on the system
     * @return List of available Java runtimes sorted by newest first
     */
    public static List<JavaRuntime> getAvailableRuntimes() {
        Environment env = Environment.getInstance();
        PlatformRuntimeFinder runtimeFinder = getRuntimeFinder(env);

        if (runtimeFinder == null) {
            return Collections.emptyList();
        }

        // Add Minecraft javas
        List<JavaRuntime> mcRuntimes = MinecraftJavaFinder.scanLauncherDirectories(env,
                runtimeFinder.getLauncherDirectories(env));
        Set<JavaRuntime> entries = new HashSet<>(mcRuntimes);

        // Add system Javas
        runtimeFinder.getCandidateJavaLocations().stream()
                .map(JavaRuntimeFinder::getRuntimeFromPath)
                .filter(Objects::nonNull)
                .forEach(entries::add);

        // Add extra runtimes
        runtimeFinder.getExtraRuntimes().stream()
                .filter(runtime -> hasJavaBinary(runtime.getDir()))
                .forEach(entries::add);

        return entries.stream().sorted().collect(Collectors.toList());
    }

    /**
     * Choose the runtime that starts the game.
     *
     * @param targetVersion Version the game asks for, null if it does not say
     * @param configured Fallback runtime from the launcher settings, may be null
     * @return Java runtime, or empty Optional to start plain "java"
     */
    public static Optional<JavaRuntime> findRuntimeForGame(JavaVersion targetVersion, JavaRuntime configured) {
        int target = targetVersion != null ? targetVersion.getMajorVersion() : 0;
        JavaRuntime usable = configured != null && hasJavaBinary(configured.getDir()) ? configured : null;

        Optional<JavaRuntime> chosen = choose(Environment.getInstance(), getAvailableRuntimes(), getOwnRuntime(),
                usable, target);

        if (!chosen.isPresent()) {
            log.warning("No Java runtime was chosen, the game starts with the \"java\" of this system.");
        } else if (chosen.get().getMajorVersion() < target) {
            log.warning("No Java runtime found with major version " + target + " or newer; falling back to "
                    + chosen.get() + ". The game may fail to start.");
        }

        return chosen;
    }

    static Optional<JavaRuntime> choose(Environment env, List<JavaRuntime> found, JavaRuntime own,
                                        JavaRuntime configured, int target) {
        // Plain "java" on Windows is already the launcher's own Java, because Windows looks beside the running
        // program first. Naming it there would only add the version question to a start that works without it.
        Optional<JavaRuntime> lastResort = env.getPlatform() == Platform.WINDOWS
                ? Optional.empty() : Optional.ofNullable(own);

        if (target == 0) {
            if (configured != null) {
                return Optional.of(configured);
            }
            return found.isEmpty() ? lastResort : Optional.empty();
        }

        if (found.isEmpty()) {
            boolean ownFits = own != null && own.getMajorVersion() == target;

            if (configured != null && (configured.getMajorVersion() == target || !ownFits)) {
                return Optional.of(configured);
            }
            return ownFits ? Optional.of(own) : lastResort;
        }

        List<JavaRuntime> candidates = new ArrayList<>(found);
        if (own != null && !candidates.contains(own)) {
            candidates.add(own);
        }

        boolean mac = env.getPlatform() == Platform.MAC_OS_X;
        boolean appleChip = mac && isArm(env.getArch());
        Comparator<JavaRuntime> order = Comparator.<JavaRuntime>naturalOrder()
                .thenComparingInt(runtime -> mac && isArm(runtime.getArch()) != isArm(env.getArch()) ? 1 : 0);

        // A newer Java is acceptable, an older one is not. Rank an exact match first, then the
        // LOWEST runtime that is still new enough: taking the newest instead would silently move
        // every pack onto whatever JVM happens to be newest on the player's machine.
        Optional<JavaRuntime> best = candidates.stream()
                .filter(runtime -> runtime.getMajorVersion() >= target)
                .min(Comparator
                        .comparingInt(JavaRuntime::getMajorVersion)
                        .thenComparingInt(runtime -> appleChip && isIntel(runtime.getArch()) ? 1 : 0)
                        // A 32-bit Java cannot give a pack the memory it needs
                        .thenComparingInt(runtime -> runtime.is64Bit() ? 0 : 1)
                        .thenComparingInt(runtime -> found.contains(runtime) ? 0 : 1)
                        .thenComparing(order));

        // Nothing new enough exists. Launching with a too-old runtime fails loudly, which is
        // still better than launching nothing.
        return best.isPresent() ? best : found.stream().min(order);
    }

    /**
     * The Java this launcher runs on. It is kept out of the lists in the settings: on a Mac its folder can be
     * a different one at every start, so its path must never end up in a settings file.
     */
    static JavaRuntime getOwnRuntime() {
        String home = System.getProperty("java.home");
        JavaRuntime runtime = home != null ? getRuntimeFromPath(new File(home)) : null;

        if (runtime != null && runtime.getVersion() == null) {
            runtime = new JavaRuntime(runtime.getDir(), System.getProperty("java.version"), runtime.is64Bit());
        }
        if (runtime != null) {
            runtime.setArch(System.getProperty("os.arch"));
        }

        return runtime;
    }

    public static boolean hasJavaBinary(File home) {
        return new File(home, "bin/java.exe").isFile() || new File(home, "bin/java").isFile();
    }

    private static boolean isArm(String arch) {
        return arch != null && arch.matches("aarch64|arm64");
    }

    private static boolean isIntel(String arch) {
        return arch != null && arch.matches("x64|x86_64|amd64|i386|x86");
    }

    public static JavaRuntime getRuntimeFromPath(String path) {
        return getRuntimeFromPath(new File(path));
    }

    public static JavaRuntime getRuntimeFromPath(File target) {
        // Normalize target to root first
        if (target.isFile()) {
            // Probably referring directly to bin/java, back up two levels
            target = target.getParentFile().getParentFile();
        } else if (target.getName().equals("bin")) {
            // Probably copied the bin directory that java.exe is in
            target = target.getParentFile();
        }

        // Find the release file
        File releaseFile = new File(target, "release");
        if (!releaseFile.isFile()) {
            releaseFile = new File(target, "jre/release");
            // may still not exist - parseFromRelease below will return null if so
        }

        // Find the bin folder
        File binFolder = new File(target, "bin");
        if (!binFolder.isDirectory()) {
            binFolder = new File(target, "jre/bin");
        }

        if (!hasJavaBinary(binFolder.getParentFile())) {
            // Nothing to start in there, this isn't a usable install
            return null;
        }

        JavaReleaseFile release = JavaReleaseFile.parseFromRelease(releaseFile.getParentFile());
        if (release == null) {
            // Make some assumptions...
            return new JavaRuntime(binFolder.getParentFile(), null, true);
        }

        JavaRuntime runtime = new JavaRuntime(binFolder.getParentFile(), release.getVersion(), release.isArch64Bit());
        runtime.setArch(release.getArch());
        return runtime;
    }

    private static PlatformRuntimeFinder getRuntimeFinder(Environment env) {
        switch (env.getPlatform()) {
            case WINDOWS:
                return new WindowsRuntimeFinder();
            case MAC_OS_X:
                return new MacRuntimeFinder();
            case LINUX:
                return new LinuxRuntimeFinder();
            default:
                return null;
        }
    }
}
