/*
 * SK's Minecraft Launcher
 * Copyright (C) 2010-2014 Albert Pham <http://www.sk89q.com> and contributors
 * Please see LICENSE.txt for license information.
 */

package com.skcraft.launcher.persistence;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.PrettyPrinter;
import com.fasterxml.jackson.core.util.DefaultIndenter;
import com.fasterxml.jackson.core.util.DefaultPrettyPrinter;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.google.common.io.ByteSink;
import com.google.common.io.ByteSource;
import com.google.common.io.Closer;
import com.google.common.io.Files;
import lombok.NonNull;
import lombok.extern.java.Log;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.util.WeakHashMap;
import java.util.logging.Level;

/**
 * Simple persistence framework that can read an object from a file, bind
 * that object to that file, and allow any code having a reference to the
 * object make changes to the object and save those changes back to disk.
 * </p>
 * For example:
 * <pre>config = Persistence.load(file, Configuration.class);
 * config.changeSomething();
 * Persistence.commit(config);</pre>
 */
@Log
public final class Persistence {

    // Without the source, because the text of an error must not show what a damaged accounts file holds
    private static final ObjectMapper mapper = new ObjectMapper(
            new JsonFactory().disable(JsonParser.Feature.INCLUDE_SOURCE_IN_LOCATION));
    private static final WeakHashMap<Object, ByteSink> bound = new WeakHashMap<Object, ByteSink>();
    private static final WeakHashMap<Object, ByteSource> sources = new WeakHashMap<Object, ByteSource>();
    public static final DefaultPrettyPrinter L2F_LIST_PRETTY_PRINTER;

    static {
        L2F_LIST_PRETTY_PRINTER = new DefaultPrettyPrinter();
        L2F_LIST_PRETTY_PRINTER.indentArraysWith(DefaultIndenter.SYSTEM_LINEFEED_INSTANCE);
    }

    private Persistence() {
    }

    /**
     * Bind an object to a path where the object will be saved.
     *
     * @param object the object
     * @param sink the byte sink
     */
    public static void bind(@NonNull Object object, @NonNull ByteSink sink) {
        synchronized (bound) {
            bound.put(object, sink);
        }
    }

    /**
     * Save an object to file.
     *
     * @param object the object
     * @throws java.io.IOException on save error
     */
    public static void commit(@NonNull Object object) throws IOException {
        ByteSink sink;
        ByteSource source;
        synchronized (bound) {
            sink = bound.get(object);
            if (sink == null) {
                throw new IOException("Cannot persist unbound object of " + object.getClass());
            }
            // From here on the file is older than the object, until it has been saved
            source = sources.remove(object);
        }

        sink.write(mapper.writeValueAsBytes(object));

        if (source != null) {
            synchronized (bound) {
                sources.put(object, source);
            }
        }
    }

    /**
     * Read the file of a bound object once more, because a second launcher may have
     * changed it. The object itself stays as it is.
     *
     * @param object the object
     * @param <V> the type of class
     * @return the contents of the file, or null if it cannot be read or if the last
     *         changes of the object have not been saved
     */
    @SuppressWarnings("unchecked")
    public static <V> V readAgain(@NonNull V object) {
        ByteSource source;
        synchronized (bound) {
            source = sources.get(object);
        }
        return source != null ? read(source, (Class<V>) object.getClass(), true) : null;
    }

    /**
     * Save an object to file, and send all errors to the log.
     *
     * @param object the object
     */
    public static void commitAndForget(@NonNull Object object)  {
        try {
            commit(object);
        } catch (IOException e) {
            // Not the object itself, it can contain login keys
            log.log(Level.WARNING, "Failed to save " + object.getClass(), e);
        }
    }

    /**
     * Read an object from a byte source, without binding it.
     *
     * @param source byte source
     * @param cls the class
     * @param returnNull true to return null if the object could not be loaded
     * @param <V> the type of class
     * @return an object
     */
    public static <V> V read(ByteSource source, Class<V> cls, boolean returnNull) {
        V object;
        Closer closer = Closer.create();

        try {
            object = mapper.readValue(closer.register(source.openBufferedStream()), cls);
        } catch (IOException e) {
            if (!(e instanceof FileNotFoundException)) {
                log.log(Level.INFO, "Failed to load" + cls.getCanonicalName(), e);
            }

            if (returnNull) {
                return null;
            }

            try {
                object = cls.newInstance();
            } catch (InstantiationException e1) {
                throw new RuntimeException(
                        "Failed to construct object with no-arg constructor", e1);
            } catch (IllegalAccessException e1) {
                throw new RuntimeException(
                        "Failed to construct object with no-arg constructor", e1);
            }
        } finally {
            try {
                closer.close();
            } catch (IOException e) {
            }
        }

        return object;
    }

    /**
     * Read an object from file, without binding it.
     *
     * @param file the file
     * @param cls the class
     * @param returnNull true to return null if the object could not be loaded
     * @param <V> the type of class
     * @return an object
     */
    public static <V> V read(File file, Class<V> cls, boolean returnNull) {
        return read(Files.asByteSource(file), cls, returnNull);
    }


    /**
     * Read an object from file, without binding it.
     *
     * @param file the file
     * @param cls the class
     * @param <V> the type of class
     * @return an object
     */
    public static <V> V read(File file, Class<V> cls) {
        return read(file, cls, false);
    }

    /**
     * Read an object from file.
     *
     * @param file the file
     * @param cls the class
     * @param returnNull true to return null if the object could not be loaded
     * @param <V> the type of class
     * @return an object
     */
    public static <V> V load(File file, Class<V> cls, boolean returnNull) {
        ByteSource source = Files.asByteSource(file);
        ByteSource backup = Files.asByteSource(SafeFileSink.getBackup(file));
        ByteSink sink = new SafeFileSink(file, true);

        Scrambled scrambled = cls.getAnnotation(Scrambled.class);
        if (cls.getAnnotation(Scrambled.class) != null) {
            source = new ScramblingSourceFilter(source, scrambled.value());
            backup = new ScramblingSourceFilter(backup, scrambled.value());
            sink = new ScramblingSinkFilter(sink, scrambled.value());
        }

        V object = read(source, cls, true);
        // A missing file is not damaged, somebody wants to start over
        if (object == null && file.exists()) {
            object = read(backup, cls, true);
            if (object != null) {
                log.warning(file + " is damaged, using the copy of the last save");
            }
        }
        if (object == null) {
            object = read(source, cls, returnNull);
        }

        Persistence.bind(object, sink);
        synchronized (bound) {
            sources.put(object, source);
        }
        return object;
    }

    /**
     * Read an object from file.
     *
     * <p>If the file does not exist or loading fails, construct a new instance of
     * the given class by using its no-arg constructor.</p>
     *
     * @param file the file
     * @param cls the class
     * @param <V> the type of class
     * @return an object
     */
    public static <V> V load(File file, Class<V> cls) {
        return load(file, cls, false);
    }

    /**
     * Write an object to file.
     *
     * @param file the file
     * @param object the object
     * @throws java.io.IOException on I/O error
     */
    public static void write(File file, Object object) throws IOException {
        write(file, object, null);
    }

    /**
     * Write an object to file.
     *
     * @param file the file
     * @param object the object
     * @param prettyPrinter a pretty printer to use, or null
     * @throws java.io.IOException on I/O error
     */
    public static void write(File file, Object object, PrettyPrinter prettyPrinter) throws IOException {
        byte[] data;
        if (prettyPrinter != null) {
            data = mapper.writer(prettyPrinter).writeValueAsBytes(object);
        } else {
            data = mapper.writeValueAsBytes(object);
        }
        new SafeFileSink(file, false).write(data);
    }

    /**
     * Write an object to a string.
     *
     * @param object the object
     * @param prettyPrinter a pretty printer to use, or null
     * @throws java.io.IOException on I/O error
     */
    public static String writeValueAsString(Object object, PrettyPrinter prettyPrinter) throws IOException {
        if (prettyPrinter != null) {
            return mapper.writer(prettyPrinter).writeValueAsString(object);
        } else {
            return mapper.writeValueAsString(object);
        }
    }

}
