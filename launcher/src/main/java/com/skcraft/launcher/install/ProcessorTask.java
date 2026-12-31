package com.skcraft.launcher.install;

import com.google.common.base.Charsets;
import com.google.common.base.Throwables;
import com.google.common.collect.Lists;
import com.google.common.hash.Hashing;
import com.skcraft.launcher.Launcher;
import com.skcraft.launcher.LauncherException;
import com.skcraft.launcher.model.loader.InstallProcessor;
import com.skcraft.launcher.model.loader.LoaderManifest;
import com.skcraft.launcher.model.loader.LoaderSubResolver;
import com.skcraft.launcher.model.loader.SidedData;
import com.skcraft.launcher.model.minecraft.Library;
import com.skcraft.launcher.model.minecraft.Side;
import com.skcraft.launcher.model.minecraft.VersionManifest;
import com.skcraft.launcher.model.modpack.DownloadableFile;
import com.skcraft.launcher.model.modpack.Manifest;
import com.skcraft.launcher.util.Environment;
import com.skcraft.launcher.util.FileUtils;
import lombok.RequiredArgsConstructor;
import lombok.extern.java.Log;

import java.io.File;
import java.io.IOException;
import java.lang.reflect.Method;
import java.net.URL;
import java.net.URLClassLoader;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.jar.Attributes;
import java.util.jar.JarFile;
import java.util.logging.Level;

import static com.skcraft.launcher.util.SharedLocale.tr;

@RequiredArgsConstructor
@Log
public class ProcessorTask implements InstallTask {
	private static final long[] PAUSES = {2000, 5000};

	private final InstallProcessor processor;
	private final LoaderManifest loaderManifest;
	private final Manifest manifest;
	private final HashMap<String, DownloadableFile.LocalFile> localFiles;
	private final LoaderSteps loaderSteps;
	private final Installer installer;

	private transient String message = "";
	private transient double progress = 0;

	@Override
	public void execute(Launcher launcher) throws Exception {
		VersionManifest versionManifest = manifest.getVersionManifest();

		LoaderSubResolver resolver = new LoaderSubResolver(manifest, loaderManifest,
				Environment.getInstance(), Side.CLIENT, launcher.getLibrariesDir(), localFiles);

		Map<String, SidedData<String>> sidedData = loaderManifest.getSidedData();
		sidedData.put("ROOT", SidedData.of(launcher.getInstallerDir().getAbsolutePath()));
		sidedData.put("MINECRAFT_JAR", SidedData.of(launcher.getJarPath(versionManifest).getAbsolutePath()));
		sidedData.put("LIBRARY_DIR", SidedData.of(launcher.getLibrariesDir().getAbsolutePath()));
		sidedData.put("MINECRAFT_VERSION", SidedData.of(versionManifest.getId()));

		message = "Resolving parameters";
		List<String> programArgs = new ArrayList<String>(processor.resolveArgs(resolver));
		Map<String, String> outputs = processor.resolveOutputs(resolver);

		String stepKey = Hashing.sha1().hashString(
				processor.getJar() + "\n" + String.join("\n", programArgs), Charsets.UTF_8).toString();
		List<File> stepFiles = findFiles(programArgs);

		message = "Checking existing files";
		if (loaderSteps.isDone(stepKey, stepFiles) || hasOutputs(outputs)
				|| hasMojangMappings(programArgs, versionManifest)) {
			log.info("Skipping processor '" + processor.getJar() + "', its result is already there: [" +
					String.join(", ", programArgs) + "]");
			progress = 1.0;
			return;
		}

		message = "Finding libraries";
		Library execFile = loaderManifest.findLibrary(processor.getJar());
		File jar = launcher.getLibraryFile(execFile);

		JarFile jarFile = new JarFile(jar);
		String mainClass = jarFile.getManifest().getMainAttributes().getValue(Attributes.Name.MAIN_CLASS);
		jarFile.close();

		if (mainClass == null || mainClass.isEmpty()) {
			throw new RuntimeException(String.format("Processor jar file '%s' has no main class!", processor.getJar()));
		}

		List<URL> classpath = Lists.newArrayList(jar.toURI().toURL());
		int i = 0;
		int total = processor.getClasspath().size();
		for (String libraryName : processor.getClasspath()) {
			message = "Adding library " + libraryName;
			File libraryFile = launcher.getLibraryFile(loaderManifest.findLibrary(libraryName));
			if (!libraryFile.exists()) {
				throw new RuntimeException(String.format("Missing library '%s' for processor '%s'",
						libraryName, processor.getJar()));
			}

			classpath.add(libraryFile.toURI().toURL());
			i++;
			progress = (double) i / total;
		}

		progress = 0.0;
		message = "Executing";

		log.info(String.format("Running processor '%s' with %d args", processor.getJar(), programArgs.size()));
		log.info("Arguments: [" + String.join(", ", programArgs) + "]");

		ClassLoader parent;
		try {
			// in java 9+ we need the platform classloader for access to certain modules
			parent = (ClassLoader) ClassLoader.class.getDeclaredMethod("getPlatformClassLoader")
					.invoke(null);
		} catch (Throwable ignored) {
			// java 8 or below it's a-ok to have no delegate
			parent = null;
		}

		installer.setChanged();

		for (int attempt = 0; ; attempt++) {
			try {
				run(mainClass, classpath, parent, programArgs);
				break;
			} catch (Throwable e) {
				log.log(Level.WARNING, "Processor '" + processor.getJar() + "' failed (try " + (attempt + 1) + ")", e);

				// Some steps download files on their own, only those can work the next time
				boolean canRepeat = false;
				for (Throwable cause : Throwables.getCausalChain(e)) {
					canRepeat |= cause instanceof IOException;
				}

				if (!canRepeat) {
					throw new LauncherException(e, tr("updater.loaderStepFailed"));
				} else if (attempt >= PAUSES.length) {
					throw new LauncherException(e, tr("updater.loaderDownloadFailed"));
				}

				message = "Waiting to try again";
				Thread.sleep(PAUSES[attempt]);
				message = "Executing";
			}
		}

		message = "Verifying";
		progress = 1.0;

		if (!outputs.isEmpty()) {
			progress = 0.0;
			i = 0;
			total = outputs.size();
			for (Map.Entry<String, String> output : outputs.entrySet()) {
				File artifact = new File(output.getKey());

				if (!artifact.exists()) {
					throw new RuntimeException(String.format("Artifact '%s' missing", output.getKey()));
				}

				if (!FileUtils.getShaHash(artifact).equals(output.getValue())) {
					log.warning("Invalid hash, expected " + output.getValue());
					throw new RuntimeException(String.format("Artifact '%s' has invalid hash!", output.getKey()));
				}

				i++;
				progress = (double) i / total;
			}
		}

		// Listed again, because the step has created new files
		loaderSteps.markDone(stepKey, findFiles(programArgs));
	}

	private static void run(String mainClass, List<URL> classpath, ClassLoader parent, List<String> programArgs)
			throws Throwable {
		ClassLoader prev = Thread.currentThread().getContextClassLoader();
		try (URLClassLoader cl = new URLClassLoader(classpath.toArray(new URL[0]), parent)) {
			Class<?> mainClazz = Class.forName(mainClass, true, cl);
			Method main = mainClazz.getDeclaredMethod("main", String[].class);

			// engage spicy mode
			Thread.currentThread().setContextClassLoader(cl);
			main.invoke(null, (Object) programArgs.toArray(new String[0]));
		} finally {
			Thread.currentThread().setContextClassLoader(prev);
		}
	}

	/**
	 * All paths among the arguments. They are what the step reads and writes.
	 */
	private static List<File> findFiles(List<String> programArgs) {
		Set<File> files = new LinkedHashSet<File>();
		for (String arg : programArgs) {
			File file = new File(arg);
			if (file.isAbsolute()) {
				files.add(file);
			}
		}
		return new ArrayList<File>(files);
	}

	private static boolean hasOutputs(Map<String, String> outputs) throws IOException {
		for (Map.Entry<String, String> output : outputs.entrySet()) {
			File file = new File(output.getKey());
			if (!file.isFile() || !FileUtils.getShaHash(file).equalsIgnoreCase(output.getValue())) {
				return false;
			}
		}
		return !outputs.isEmpty();
	}

	/**
	 * This step saves Mojang's list of names as it is, and Mojang publishes its fingerprint.
	 */
	private static boolean hasMojangMappings(List<String> programArgs, VersionManifest version) throws IOException {
		int output = programArgs.indexOf("--output") + 1;
		VersionManifest.Artifact mappings = version.getDownloads().get("client_mappings");

		if (!programArgs.contains("DOWNLOAD_MOJMAPS") || output < 1 || output >= programArgs.size()
				|| mappings == null || mappings.getHash() == null) {
			return false;
		}

		File file = new File(programArgs.get(output));
		return file.isFile() && FileUtils.getShaHash(file).equalsIgnoreCase(mappings.getHash());
	}

	@Override
	public double getProgress() {
		return progress;
	}

	@Override
	public String getStatus() {
		return tr("installer.runningProcessor", processor.getJar(), message);
	}
}
