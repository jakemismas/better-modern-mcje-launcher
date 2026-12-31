/*
 * SK's Minecraft Launcher
 * Copyright (C) 2010-2014 Albert Pham <http://www.sk89q.com> and contributors
 * Please see LICENSE.txt for license information.
 */

package com.skcraft.launcher.update;

import com.skcraft.launcher.Launcher;
import com.skcraft.launcher.selfupdate.LatestVersionInfo;
import com.skcraft.launcher.selfupdate.OpenMark;
import com.skcraft.launcher.selfupdate.SelfUpdater;
import com.skcraft.launcher.selfupdate.StartProgram;
import com.skcraft.launcher.selfupdate.UpdateChecker;
import lombok.Getter;
import lombok.Setter;
import lombok.extern.java.Log;

import javax.swing.*;
import javax.swing.event.SwingPropertyChangeSupport;
import java.awt.*;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.beans.PropertyChangeListener;
import java.io.File;
import java.io.IOException;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;

/**
 * Brings the launcher itself up to date: looks for a newer version, installs it in the background and starts again
 * with it when that does not disturb the player. All methods belong to the event thread.
 */
@Log
public class UpdateManager {

    public enum State {
        /** Nothing to tell. */
        NONE,
        CHECKING,
        DOWNLOADING,
        TESTING,
        /** Tested and waiting, but the player is busy and has to press the button. */
        READY,
        RESTARTING,
        /** Installed, but starting again did not work. */
        CLOSE_BY_HAND,
        FAILED
    }

    /** What the player is doing at the moment. */
    public interface Activity {
        /**
         * @return true while the first pack list of this start is being loaded, so the player cannot have begun
         * with anything
         */
        boolean isStarting();

        /**
         * @return true while the pack list is being loaded, which is over soon
         */
        boolean isLoadingList();

        /**
         * @return true if another window is open, a pack is being installed or a game starts or runs
         */
        boolean isBusy();

        /**
         * @return true if the player has pressed Launch lately. Between two windows of a launch nothing is open for a
         * moment, so only a restart that the player asks for is allowed then.
         */
        boolean hasLaunched();
    }

    private static final int WINDOW_SECONDS = 90;
    /** Nobody can tell whether a launcher that a helper has started is still at work. */
    private static final int HELPER_WINDOW_SECONDS = 180;
    private static final int LIST_TRIES = 60;
    private static final int IDLE_TRIES = 4;

    @Getter
    private final SwingPropertyChangeSupport propertySupport = new SwingPropertyChangeSupport(this);
    private final Launcher launcher;
    @Setter private StartProgram startProgram;
    @Setter private Activity activity;
    @Getter private State state = State.NONE;
    @Getter private String version;
    @Getter private int percent;
    private boolean closed;
    private volatile SelfUpdater updater;
    private volatile Process newLauncher;
    private volatile boolean ended;

    public UpdateManager(Launcher launcher) {
        this.launcher = launcher;
    }

    public void addPropertyChangeListener(PropertyChangeListener listener) {
        propertySupport.addPropertyChangeListener(listener);
    }

    public void removePropertyChangeListener(PropertyChangeListener listener) {
        propertySupport.removePropertyChangeListener(listener);
    }

    public boolean getPendingUpdate() {
        return state == State.READY;
    }

    public boolean isRestarting() {
        return state == State.RESTARTING;
    }

    /**
     * Check whether this launcher may be about to be replaced by a newer one.
     */
    public boolean isUpdating() {
        return state != State.NONE && state != State.FAILED;
    }

    /**
     * Look for a newer version and install it, all in the background.
     *
     * @param window the window of the launcher
     */
    public void checkForUpdate(final Window window) {
        if (isUpdating()) {
            return;
        }
        if (startProgram == null || OpenMark.getOwnFile(launcher.getLauncherBinariesDir()) == null) {
            log.info("Not looking for an update, because without the start program nothing would ever start it");
            return;
        }

        setState(State.CHECKING);
        runInBackground("launcher-update", new Runnable() {
            @Override
            public void run() {
                update(window);
            }
        });
    }

    private void update(final Window window) {
        try {
            final LatestVersionInfo info = new UpdateChecker(launcher).call();
            updater = info == null ? null : new SelfUpdater(launcher, info, new SelfUpdater.Listener() {
                @Override
                public void downloading(int percent) {
                    show(State.DOWNLOADING, info.getVersion(), percent);
                }

                @Override
                public void testing() {
                    show(State.TESTING, info.getVersion(), 100);
                }
            });

            if (updater != null && updater.prepare()) {
                SwingUtilities.invokeLater(new Runnable() {
                    @Override
                    public void run() {
                        version = info.getVersion();
                        if (activity != null && activity.isStarting() && !activity.hasLaunched()) {
                            // Prepared by an earlier start, so it can be done before the player begins with something
                            restart(window);
                            return;
                        }
                        whenListIsLoaded(LIST_TRIES, () -> whenIdle(IDLE_TRIES, () -> {
                            if (activity == null || activity.hasLaunched()) {
                                setState(State.READY);
                            } else {
                                restart(window);
                            }
                        }, () -> setState(State.READY)));
                    }
                });
            } else {
                if (info == null) {
                    SelfUpdater.forgetFiles(launcher);
                }
                show(State.NONE, null, 0);
            }
        } catch (final Throwable t) {
            log.log(Level.WARNING, "The launcher was not updated, the present version stays", t);
            SwingUtilities.invokeLater(new Runnable() {
                @Override
                public void run() {
                    // Without internet, or with nothing usable to download, there is nothing to tell the player
                    setState(state == State.CHECKING ? State.NONE : State.FAILED);
                }
            });
        }
    }

    /**
     * Start again with the version that is ready, because the player has pressed the button.
     *
     * @param window the window of the launcher
     */
    public void performUpdate(final Window window) {
        if (state != State.READY) {
            return;
        }
        setState(State.RESTARTING);
        // The list is loaded anew every minute, and a silent server can hold that for half a minute
        whenListIsLoaded(LIST_TRIES * 2,
                () -> whenIdle(IDLE_TRIES, () -> restart(window), () -> setState(State.READY)));
    }

    private void restart(final Window window) {
        setState(State.RESTARTING);
        stayWhenClosed(window);
        runInBackground("launcher-restart", new Runnable() {
            @Override
            public void run() {
                Thread undo = new Thread(new Runnable() {
                    @Override
                    public void run() {
                        undoRestart();
                    }
                });
                Runtime.getRuntime().addShutdownHook(undo);
                try {
                    installAndStart();
                } finally {
                    try {
                        Runtime.getRuntime().removeShutdownHook(undo);
                    } catch (IllegalStateException ignored) {
                        // The launcher is just being closed
                    }
                }
            }

            private void installAndStart() {
                try {
                    updater.install();
                } catch (Throwable t) {
                    log.log(Level.WARNING, "The launcher was not updated, the present version stays", t);
                    endRestart(window, State.FAILED);
                    return;
                }
                try {
                    if (!startAndWaitForWindow()) {
                        endRestart(window, State.FAILED);
                        return;
                    }
                    // It stays open when this one ends now
                    newLauncher = null;
                    SwingUtilities.invokeLater(new Runnable() {
                        @Override
                        public void run() {
                            whenListIsLoaded(LIST_TRIES, () -> whenIdle(IDLE_TRIES, () -> System.exit(0), () -> {
                                // A server that does not answer can hold the list for longer than anybody waits
                                if (activity.isStarting() && !activity.hasLaunched()) {
                                    System.exit(0);
                                }
                                endRestart(window, State.CLOSE_BY_HAND);
                            }));
                        }
                    });
                } catch (Throwable t) {
                    log.log(Level.WARNING, "The launcher could not start itself again", t);
                    endRestart(window, State.CLOSE_BY_HAND);
                }
            }
        });
    }

    /**
     * The launcher is closed, on a Mac with Cmd+Q for example, before the new version has opened its window. Nobody
     * would take that version back if it does not work, so the start program must find the present one.
     */
    private void undoRestart() {
        ended = true;
        try {
            Process process = newLauncher;
            if (process != null && !startProgram.isStartedByHelper()) {
                // Windows does not let go of the file before
                process.destroyForcibly().waitFor(5, TimeUnit.SECONDS);
            }
            updater.undoInstall();
        } catch (Throwable t) {
            log.log(Level.WARNING, "The new version stays where it is", t);
        }
    }

    /**
     * Only hide the window if the player closes it during the restart. Nobody else can take the new version back if it
     * does not open.
     */
    private void stayWhenClosed(Window window) {
        if (window instanceof JFrame) {
            ((JFrame) window).setDefaultCloseOperation(WindowConstants.HIDE_ON_CLOSE);
        }
        window.addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosing(WindowEvent e) {
                closed = true;
            }
        });
    }

    private void endRestart(final Window window, final State state) {
        SwingUtilities.invokeLater(new Runnable() {
            @Override
            public void run() {
                if (closed) {
                    System.exit(0);
                }
                if (window instanceof JFrame) {
                    ((JFrame) window).setDefaultCloseOperation(WindowConstants.EXIT_ON_CLOSE);
                }
                setState(state);
            }
        });
    }

    /**
     * Start the launcher anew. This one has to stay until the other has really opened its window, so that the player
     * is never left with nothing.
     *
     * @return false if the new version has not opened its window and was removed again
     * @throws Exception if the start itself did not work, which says nothing against the new version
     */
    private boolean startAndWaitForWindow() throws Exception {
        File dir = launcher.getLauncherBinariesDir();
        Map<String, Long> marks = OpenMark.listNewer(dir);
        Process process = startProgram.start(updater.getAnswerFile());
        newLauncher = process;
        long start = System.nanoTime();
        boolean helper = startProgram.isStartedByHelper();
        while (OpenMark.listNewer(dir).equals(marks)) {
            if (updater.isOwnVersionStarted()) {
                // The player has that window now, and it will try again
                log.warning("The start program has taken this version once more");
                updater.putAside();
                return true;
            }
            boolean late = System.nanoTime() - start
                    > TimeUnit.SECONDS.toNanos(helper ? HELPER_WINDOW_SECONDS : WINDOW_SECONDS);
            boolean gone = !process.isAlive();
            if (ended) {
                // Whatever has happened to the new launcher says nothing about it now
                throw new IOException("The launcher is just being closed");
            }
            if (helper) {
                if (gone && process.exitValue() != 0) {
                    throw new IOException("The launcher could not be started");
                }
                if (late) {
                    log.warning("The new launcher has not opened its window");
                    if (SelfUpdater.takeBack(launcher)) {
                        return false;
                    }
                    throw new IOException("The new version could not be removed");
                }
            } else if (late || gone) {
                log.warning("The new launcher " + (late ? "has not opened its window" : "ended without a window"));
                process.destroyForcibly().waitFor(10, TimeUnit.SECONDS);
                if (SelfUpdater.takeBack(launcher)) {
                    return false;
                }
                throw new IOException("The new version could not be removed");
            }
            Thread.sleep(200);
        }
        SelfUpdater.forgetFiles(launcher);
        return true;
    }

    private void whenListIsLoaded(final int tries, final Runnable next) {
        if (tries == 0 || activity == null || !activity.isLoadingList()) {
            next.run();
            return;
        }
        Timer timer = new Timer(500, e -> whenListIsLoaded(tries - 1, next));
        timer.setRepeats(false);
        timer.start();
    }

    /**
     * Do the one if the player is not busy, else the other. The end of loading the list counts as busy for a moment,
     * so this looks more than once.
     */
    private void whenIdle(final int tries, final Runnable idle, final Runnable busy) {
        if (activity == null || !activity.isBusy()) {
            idle.run();
        } else if (tries == 0) {
            busy.run();
        } else {
            Timer timer = new Timer(500, e -> whenIdle(tries - 1, idle, busy));
            timer.setRepeats(false);
            timer.start();
        }
    }

    private void show(final State state, final String version, final int percent) {
        SwingUtilities.invokeLater(new Runnable() {
            @Override
            public void run() {
                UpdateManager.this.version = version;
                UpdateManager.this.percent = percent;
                setState(state);
            }
        });
    }

    private void setState(State state) {
        boolean pending = getPendingUpdate();
        this.state = state;
        propertySupport.firePropertyChange("notice", null, state);
        propertySupport.firePropertyChange("pendingUpdate", pending, getPendingUpdate());
    }

    private static void runInBackground(String name, Runnable task) {
        Thread thread = new Thread(task, name);
        thread.setDaemon(true);
        thread.start();
    }

}
