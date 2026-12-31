/*
 * SK's Minecraft Launcher
 * Copyright (C) 2010-2014 Albert Pham <http://www.sk89q.com> and contributors
 * Please see LICENSE.txt for license information.
 */

package com.skcraft.launcher.selfupdate;

import lombok.extern.java.Log;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * The start program (launcher-bootstrap.jar), which runs the launcher inside its own process and picks the newest
 * launcher file at every start.
 */
@Log
public class StartProgram {

    private final File jar;
    private final List<String> playerArguments;

    private StartProgram(File jar, List<String> playerArguments) {
        this.jar = jar;
        this.playerArguments = playerArguments;
    }

    /**
     * Find out whether this launcher was started by the start program.
     *
     * @param args the arguments of the launcher
     * @param bootstrapVersion the version the start program has given, or null
     * @return the start program, or null if there is none
     */
    public static StartProgram find(String[] args, Integer bootstrapVersion) {
        if (bootstrapVersion == null) {
            return null;
        }

        // The start program puts its own arguments in front of those of the player, and will do so again
        List<String> rest = new ArrayList<String>(Arrays.asList(args));
        boolean own = true;
        while (own && !rest.isEmpty()) {
            if (rest.get(0).equals("--portable")) {
                rest.remove(0);
            } else if (rest.size() > 1 && (rest.get(0).equals("--dir") || rest.get(0).equals("--bootstrap-version"))) {
                rest.subList(0, 2).clear();
            } else {
                own = false;
            }
        }
        return new StartProgram(new File(System.getProperty("java.class.path")).getAbsoluteFile(), rest);
    }

    /**
     * Start it once more, the same way as this time.
     *
     * @param answer the file in which the launcher that opens its window writes its name, where that can be passed on
     * @return the new process
     * @throws IOException if that is not possible
     */
    public Process start(File answer) throws IOException {
        if (!jar.isFile()) {
            throw new IOException("Not a start program: " + jar);
        }

        List<String> command = new ArrayList<String>();
        File app = getMacApp();
        if (app != null) {
            command.addAll(Arrays.asList("/usr/bin/open", "-n", app.getPath()));
            if (!playerArguments.isEmpty()) {
                command.add("--args");
            }
        } else {
            command.addAll(Arrays.asList(getJava(), "-jar", jar.getPath()));
        }
        command.addAll(playerArguments);

        log.info("Starting again: " + command);
        // The same folder, because the start program looks there for portable.txt
        ProcessBuilder builder = new ProcessBuilder(command)
                .directory(new File(System.getProperty("user.dir")))
                .redirectErrorStream(true)
                .redirectOutput(new File(isOs("win") ? "NUL" : "/dev/null"));
        builder.environment().put(OpenMark.ANSWER_VARIABLE, answer.getAbsolutePath());
        return builder.start();
    }

    /**
     * Check whether {@link #start(File)} goes through a helper, which ends at once although the launcher runs.
     */
    public boolean isStartedByHelper() {
        return getMacApp() != null;
    }

    private File getMacApp() {
        File resources = jar.getParentFile();
        File contents = resources != null ? resources.getParentFile() : null;
        File app = contents != null ? contents.getParentFile() : null;
        return isOs("mac") && app != null && resources.getName().equals("Resources")
                && contents.getName().equals("Contents") && app.getName().endsWith(".app") ? app : null;
    }

    /**
     * Get the Java program the launcher runs with, the one without a console window on Windows.
     */
    static String getJava() {
        return new File(System.getProperty("java.home"), isOs("win") ? "bin\\javaw.exe" : "bin/java").getPath();
    }

    static boolean isOs(String name) {
        return System.getProperty("os.name").toLowerCase(Locale.ROOT).startsWith(name);
    }

}
