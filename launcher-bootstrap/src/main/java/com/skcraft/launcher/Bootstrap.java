/*
 * SK's Minecraft Launcher
 * Copyright (C) 2010-2014 Albert Pham <http://www.sk89q.com> and contributors
 * Please see LICENSE.txt for license information.
 */

package com.skcraft.launcher;

import com.skcraft.launcher.bootstrap.*;
import lombok.Getter;
import lombok.extern.java.Log;

import javax.swing.*;
import java.io.File;
import java.io.FileFilter;
import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.net.MalformedURLException;
import java.net.URL;
import java.net.URLClassLoader;
import java.util.*;
import java.util.concurrent.Callable;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;

import static com.skcraft.launcher.bootstrap.SharedLocale.tr;

@Log
public class Bootstrap {

    private static final int BOOTSTRAP_VERSION = 1;

    @Getter private final File baseDir;
    @Getter private final boolean portable;
    @Getter private final File binariesDir;
    @Getter private final Properties properties;
    private final String[] originalArgs;

    public static void main(String[] args) throws Throwable {
        SimpleLogFormatter.configureGlobalLogger();
        SharedLocale.loadBundle("com.skcraft.launcher.lang.Bootstrap", Locale.getDefault());

        boolean portable = isPortableMode();

        Bootstrap bootstrap = new Bootstrap(portable, args);
        try {
            bootstrap.cleanup();
            bootstrap.launch();
        } catch (Throwable t) {
            Bootstrap.log.log(Level.WARNING, "Error", t);
            Bootstrap.setSwingLookAndFeel();
            SwingHelper.showErrorDialog(null, tr("errors.bootstrapError"), tr("errorTitle"), t);
        }
    }

    public Bootstrap(boolean portable, String[] args) throws IOException {
        this.properties = BootstrapUtils.loadProperties(Bootstrap.class, "bootstrap.properties");

        File baseDir = portable ? new File(".") : getUserLauncherDir();

        this.baseDir = baseDir;
        this.portable = portable;
        this.binariesDir = new File(baseDir, "launcher");
        this.originalArgs = args;

        binariesDir.mkdirs();
    }

    public void cleanup() {
        File[] files = binariesDir.listFiles(new FileFilter() {
            @Override
            public boolean accept(File pathname) {
                return pathname.getName().endsWith(".tmp");
            }
        });

        if (files != null) {
            for (File file : files) {
                file.delete();
            }
        }
    }

    public void launch() throws Throwable {
        File[] files = binariesDir.listFiles(new LauncherBinary.Filter());
        List<LauncherBinary> binaries = new ArrayList<LauncherBinary>();

        if (files != null) {
            for (File file : files) {
                Bootstrap.log.info("Found " + file.getAbsolutePath() + "...");
                binaries.add(new LauncherBinary(file));
            }
        }

        if (!binaries.isEmpty()) {
            launchExisting(binaries, true);
        } else {
            launchInitial(binaries);
        }
    }

    /**
     * Download the published launcher and start it.
     *
     * @param existing what is there already, to be started when the download fails
     */
    public void launchInitial(List<LauncherBinary> existing) throws Exception {
        Bootstrap.log.info("Downloading the launcher...");
        Thread thread = new Thread(new Downloader(this, existing));
        thread.start();
    }

    public void launchExisting(List<LauncherBinary> binaries, boolean redownload) throws Exception {
        LauncherBinary working = null;
        Class<?> clazz = null;

        for (LauncherBinary binary : LauncherBinary.inStartOrder(binaries)) {
            File testFile = binary.getPath();
            try {
                testFile = binary.getExecutableJar();
                Bootstrap.log.info("Trying " + testFile.getAbsolutePath() + "...");
                clazz = load(testFile);
                Bootstrap.log.info("Launcher loaded successfully.");
                working = binary;
                break;
            } catch (Throwable t) {
                Bootstrap.log.log(Level.WARNING, "Failed to load " + testFile.getAbsoluteFile(), t);
            }
        }

        if (working != null) {
            if (redownload && working.hasFailed() && isOtherVersionPublished(binaries)) {
                launchInitial(Collections.singletonList(working));
                return;
            }

            // The older ones are the way back until this one has shown its window
            if (working.hasOpened()) {
                for (LauncherBinary binary : binaries) {
                    if (binary.getTime() < working.getTime()) {
                        log.info("Removing " + binary.getPath() + "...");
                        binary.remove();
                    }
                }
            }

            execute(clazz, working);
        } else {
            if (redownload) {
                launchInitial(Collections.<LauncherBinary>emptyList());
            } else {
                throw new IOException("Failed to find launchable .jar");
            }
        }
    }

    /**
     * Whether the download address certainly has a launcher that is not among the given ones. Without an answer in a
     * few seconds the answer is no, because the player waits without a window.
     */
    private boolean isOtherVersionPublished(final List<LauncherBinary> binaries) {
        FutureTask<Boolean> check = new FutureTask<Boolean>(new Callable<Boolean>() {
            @Override
            public Boolean call() throws Exception {
                return LatestVersion.fetch(getLatestUrl(), true).isOtherThan(binaries);
            }
        });
        Thread thread = new Thread(check, "Published version check");
        thread.setDaemon(true);
        thread.start();

        try {
            return check.get(8, TimeUnit.SECONDS);
        } catch (Exception e) {
            log.log(Level.WARNING, "Failed to find out which launcher is published", e);
            return false;
        }
    }

    public URL getLatestUrl() {
        return HttpRequest.url(getProperties().getProperty("latestUrl"));
    }

    public void execute(Class<?> clazz, final LauncherBinary binary) throws InvocationTargetException, IllegalAccessException, NoSuchMethodException {
        Method method = clazz.getDeclaredMethod("main", String[].class);
        String[] launcherArgs;

        if (portable) {
            launcherArgs = new String[] {
                    "--portable",
                    "--dir",
                    baseDir.getAbsolutePath(),
                    "--bootstrap-version",
                    String.valueOf(BOOTSTRAP_VERSION) };
        } else {
            launcherArgs = new String[] {
                    "--dir",
                    baseDir.getAbsolutePath(),
                    "--bootstrap-version",
                    String.valueOf(BOOTSTRAP_VERSION)  };
        }

        String[] args = new String[originalArgs.length + launcherArgs.length];
        System.arraycopy(launcherArgs, 0, args, 0, launcherArgs.length);
        System.arraycopy(originalArgs, 0, args, launcherArgs.length, originalArgs.length);

        log.info("Launching with arguments " + Arrays.toString(args));

        final File installDir = getInstallDir();
        if (installDir != null) {
            System.setProperty("skcraft.launcher.installDir", installDir.getAbsolutePath());
            log.info("Install directory: " + installDir.getAbsolutePath());
        }

        binary.countStart();
        method.invoke(null, new Object[] { args });

        new WindowWatch(new Runnable() {
            @Override
            public void run() {
                log.info("The launcher window is open");
                binary.markOpened();
                // Only now, because the copy takes a while and the launcher finds the Java of the installation first
                if (installDir != null) {
                    copyBundledJava(installDir);
                }
            }
        }).start();
    }

    private static File getInstallDir() {
        try {
            return new File(Bootstrap.class.getProtectionDomain()
                    .getCodeSource().getLocation().toURI()).getParentFile();
        } catch (Exception e) {
            log.log(Level.WARNING, "Failed to find the install directory", e);
            return null;
        }
    }

    private void copyBundledJava(File installDir) {
        String localAppData = System.getenv("LOCALAPPDATA");
        if (localAppData == null || !new File(localAppData).equals(baseDir.getParentFile())) {
            return; // The launcher looks for the copy only there, and OneDrive would upload one in Documents
        }

        try {
            BundledJava.copy(new File(installDir, "jre"), new File(baseDir, "jre"));
        } catch (Exception e) {
            log.log(Level.WARNING, "Failed to set up bundled JRE", e);
        }
    }

    public Class<?> load(File jarFile) throws MalformedURLException, ClassNotFoundException {
        URL[] urls = new URL[] { jarFile.toURI().toURL() };
        URLClassLoader child = new URLClassLoader(urls, this.getClass().getClassLoader());
        Class<?> clazz = Class.forName(getProperties().getProperty("launcherClass"), true, child);
        return clazz;
    }

    public static void setSwingLookAndFeel() {
        try {
            UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName());
        } catch (Throwable e) {
        }
    }

    private File getUserLauncherDir() {
        String osName = System.getProperty("os.name").toLowerCase();
        if (osName.contains("win")) {
            String folderName = getProperties().getProperty("homeFolderWindows");
            // Use LOCALAPPDATA to avoid OneDrive-redirected Documents folder
            String localAppData = System.getenv("LOCALAPPDATA");
            if (localAppData != null && !localAppData.isEmpty()) {
                return DataFolder.choose(new File(localAppData, folderName), folderName);
            }
            // Fallback to Documents if LOCALAPPDATA is not available
            return new File(Documents.find(), folderName);
        }

        File dotFolder = new File(System.getProperty("user.home"), getProperties().getProperty("homeFolder"));
        String xdgFolderName = getProperties().getProperty("homeFolderLinux");

        if (osName.contains("linux") && !dotFolder.exists() && xdgFolderName != null && !xdgFolderName.isEmpty()) {
            String xdgDataHome = System.getenv("XDG_DATA_HOME");
            if (xdgDataHome == null || xdgDataHome.isEmpty()) {
                xdgDataHome = System.getProperty("user.home") + "/.local/share";
            }

            return new File(xdgDataHome, xdgFolderName);
        }

        return dotFolder;
    }

    private static boolean isPortableMode() {
        return new File("portable.txt").exists();
    }


}
