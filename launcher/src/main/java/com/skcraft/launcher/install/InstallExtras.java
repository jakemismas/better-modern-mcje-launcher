package com.skcraft.launcher.install;

import com.skcraft.launcher.model.loader.LocalLoader;
import lombok.Data;

import java.io.File;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

@Data
public class InstallExtras {
	private final File contentDir;
	private final HashMap<String, LocalLoader> loaders;
	private final LoaderSteps loaderSteps;

	/**
	 * The version of each file that is installed, by its normalized path. Only filled if the same pack is installed
	 * again to repair it.
	 */
	private final Map<String, String> repairedVersions;

	/**
	 * Files of the instance that will be moved into place, with paths as in the install log.
	 */
	private final Set<String> plannedFiles = new LinkedHashSet<String>();

	/**
	 * Files that belong to the player as soon as they exist, so they are not in the install log.
	 */
	private final Set<String> userFiles = new LinkedHashSet<String>();

	public LocalLoader getLoader(String key) {
		return loaders.get(key);
	}
}
