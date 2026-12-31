package com.skcraft.launcher.launch.runtime;

import com.dd.plist.NSArray;
import com.dd.plist.NSDictionary;
import com.dd.plist.NSObject;
import com.dd.plist.PropertyListParser;
import com.google.common.collect.ImmutableSet;
import com.google.common.collect.Lists;
import com.skcraft.launcher.util.Environment;
import lombok.extern.java.Log;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.logging.Level;

@Log
public class MacRuntimeFinder implements PlatformRuntimeFinder {
	@Override
	public Set<File> getLauncherDirectories(Environment env) {
		return ImmutableSet.of(new File(System.getenv("HOME"), "Library/Application Support/minecraft"));
	}

	@Override
	public List<File> getCandidateJavaLocations() {
		List<File> entries = new ArrayList<>();

		// Check JAVA_HOME (set by macOS .app bundle launcher script)
		String javaHome = System.getenv("JAVA_HOME");
		if (javaHome != null) {
			File javaHomeDir = new File(javaHome);
			if (javaHomeDir.isDirectory()) {
				entries.add(javaHomeDir);
			}
		}

		// Check install directory passed from Bootstrap
		String installDir = System.getProperty("skcraft.launcher.installDir");
		if (installDir != null) {
			// macOS .app bundle: JRE is at Contents/PlugIns/jre/Contents/Home
			File appContents = new File(installDir).getParentFile();
			if (appContents != null) {
				File pluginsJre = new File(appContents, "PlugIns/jre/Contents/Home");
				if (pluginsJre.isDirectory()) {
					entries.add(pluginsJre);
				}
			}
		}

		return entries;
	}

	@Override
	public List<JavaRuntime> getExtraRuntimes() {
		ArrayList<JavaRuntime> entries = Lists.newArrayList();

		try {
			Process p = Runtime.getRuntime().exec("/usr/libexec/java_home -X");
			NSArray root = (NSArray) PropertyListParser.parse(p.getInputStream());
			NSObject[] arr = root.getArray();
			for (NSObject obj : arr) {
				NSDictionary dict = (NSDictionary) obj;
				String arch = dict.objectForKey("JVMArch").toString();
				JavaRuntime runtime = new JavaRuntime(
						new File(dict.objectForKey("JVMHomePath").toString()).getAbsoluteFile(),
						dict.objectForKey("JVMVersion").toString(),
						isArch64Bit(arch)
				);
				runtime.setArch(arch);
				entries.add(runtime);
			}
		} catch (Throwable err) {
			log.log(Level.WARNING, "Failed to parse java_home command", err);
		}

		return entries;
	}

	private static boolean isArch64Bit(String string) {
		return string == null || string.matches("x64|x86_64|amd64|aarch64|arm64");
	}
}
