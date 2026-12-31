package com.skcraft.launcher.launch.runtime;

import com.skcraft.launcher.util.Environment;
import com.skcraft.launcher.util.Platform;

import java.io.File;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;

/**
 * Scans Minecraft bundled Java directories
 */
public class MinecraftJavaFinder {
	public static List<JavaRuntime> scanLauncherDirectories(Environment env, Collection<File> launcherDirs) {
		ArrayList<JavaRuntime> entries = new ArrayList<>();

		for (File install : launcherDirs) {
			File runtimes = new File(install, "runtime");
			File[] runtimeList = runtimes.listFiles();
			if (runtimeList != null) {
				for (File potential : runtimeList) {
					for (JavaRuntime runtime : scanPotentialRuntime(env, potential)) {
						if (JavaRuntimeFinder.hasJavaBinary(runtime.getDir())) {
							entries.add(runtime);
						}
					}
				}
			}
		}

		return entries;
	}

	private static List<JavaRuntime> scanPotentialRuntime(Environment env, File potential) {
		String runtimeName = potential.getName();
		if (runtimeName.startsWith("jre-x")) {
			boolean is64Bit = runtimeName.equals("jre-x64");

			JavaReleaseFile release = JavaReleaseFile.parseFromRelease(potential);
			String version = release != null ? release.getVersion() : null;

			JavaRuntime runtime = new JavaRuntime(potential.getAbsoluteFile(), version, is64Bit);
			runtime.setMinecraftBundled(true);
			if (release != null) {
				runtime.setArch(release.getArch());
			}
			return Collections.singletonList(runtime);
		} else {
			String[] children = potential.list((dir, name) -> new File(dir, name).isDirectory());
			boolean mac = env.getPlatform() == Platform.MAC_OS_X;

			// A Mac that once ran the official launcher through Rosetta has "mac-os" beside "mac-os-arm64"
			if (children == null || (children.length != 1 && !mac)) return Collections.emptyList();

			List<JavaRuntime> found = new ArrayList<>();
			for (String platformName : children) {
				File javaDir = new File(potential, String.format("%s/%s", platformName, runtimeName));
				if (mac) {
					javaDir = new File(javaDir, "jre.bundle/Contents/Home");
				}

				JavaReleaseFile release = JavaReleaseFile.parseFromRelease(javaDir);
				if (release == null) {
					continue;
				}

				JavaRuntime runtime = new JavaRuntime(javaDir.getAbsoluteFile(), release.getVersion(), release.isArch64Bit());
				runtime.setMinecraftBundled(true);
				String arch = release.getArch();
				if (arch == null && mac) {
					// Mojang's own release files do not name the processor, only the folder does
					arch = platformName.endsWith("arm64") ? "aarch64" : "x86_64";
				}
				runtime.setArch(arch);
				found.add(runtime);
			}
			return found;
		}
	}
}
