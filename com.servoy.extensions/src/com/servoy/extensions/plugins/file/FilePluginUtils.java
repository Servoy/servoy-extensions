/*
 This file belongs to the Servoy development and deployment environment, Copyright (C) 1997-2010 Servoy BV

 This program is free software; you can redistribute it and/or modify it under
 the terms of the GNU Affero General Public License as published by the Free
 Software Foundation; either version 3 of the License, or (at your option) any
 later version.

 This program is distributed in the hope that it will be useful, but WITHOUT
 ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or FITNESS
 FOR A PARTICULAR PURPOSE. See the GNU Affero General Public License for more details.

 You should have received a copy of the GNU Affero General Public License along
 with this program; if not, see http://www.gnu.org/licenses or write to the Free
 Software Foundation,Inc., 51 Franklin Street, Fifth Floor, Boston, MA 02110-1301
 */

package com.servoy.extensions.plugins.file;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.Path;

/**
 * Utility class holding methods used by {@link FileServerPlugin} and {@link FileProvider}
 *
 * @author Servoy Stuff
 *
 * @since Servoy 5.2.2
 */
public class FilePluginUtils
{

	private static final int MAX_LINK_DEPTH = 40;

	/**
	 * Checks that the file provided is the defaultFolder or lies below it.<br/>
	 * Added for security check (to prevent traversing the hierarchy of the server up from the defaultFolder).
	 * <p>
	 * Returns true if f is the defaultFolder or lies below it, both after normalization (so '..' cannot escape) and after resolving symbolic links
	 * (the real path of f, or of its deepest existing ancestor, must be below the real path of defaultFolder). Paths are compared component by component,
	 * never as strings. Any failure while resolving (I/O error, invalid path, unresolvable defaultFolder) is a rejection (fails closed).
	 * <p>
	 * This does disk reads (real path resolution) but never writes. Known limitation (TOCTOU): the check and the later use of the file are separate steps,
	 * a symbolic link created or swapped in between can still escape; that can't be closed with java.io / java.nio.file path checks alone.
	 *
	 * @param f the file to check
	 * @param defaultFolder the folder the file must be in (or be)
	 *
	 * @return true if f is the defaultFolder or below it
	 */
	public static boolean checkParentFile(final File f, final File defaultFolder)
	{
		if (f == null || defaultFolder == null) return false;
		try
		{
			// a '..' in the checked path is judged lexically below, but the OS resolves it after following links (link/../x), so such a path
			// is never accepted here; callers get a normalized file from resolveInside
			for (Path element : f.toPath())
			{
				if ("..".equals(element.toString())) return false;
			}

			// step 1: lexical, no disk access
			Path base = defaultFolder.toPath().toAbsolutePath().normalize();
			Path target = f.toPath().toAbsolutePath().normalize();
			if (!target.startsWith(base)) return false;

			// step 2: symbolic links
			Path realBase = base.toRealPath();
			Path realTarget = realLocation(target, 0);
			return realTarget != null && realTarget.startsWith(realBase);
		}
		catch (IOException | InvalidPathException | SecurityException e)
		{
			return false;
		}
	}

	/**
	 * Resolves the real location of a (normalized, absolute) path: its real path if it exists, otherwise the real path of its deepest existing ancestor
	 * (the not yet existing remainder is plain names). A dangling symbolic link is judged on where it points.
	 *
	 * @return the real location or null if it can't be determined
	 */
	private static Path realLocation(Path path, int depth) throws IOException
	{
		Path current = path;
		while (current != null && !Files.exists(current, LinkOption.NOFOLLOW_LINKS))
		{
			current = current.getParent();
		}
		if (current == null) return null;
		if (Files.isSymbolicLink(current) && !Files.exists(current))
		{
			// dangling link (or link loop): resolve where it points and judge that
			if (depth >= MAX_LINK_DEPTH) return null;
			Path rawTarget = Files.readSymbolicLink(current);
			// no lexical normalization of the target before link resolution (link/.. is resolved by the OS through the link): fail closed
			for (Path element : rawTarget)
			{
				if ("..".equals(element.toString())) return null;
			}
			return realLocation(current.resolveSibling(rawTarget).toAbsolutePath(), depth + 1);
		}
		return current.toRealPath();
	}

	/**
	 * Maps a script supplied server path onto the main folder and makes sure the result is the main folder or lies below it (see
	 * {@link #checkParentFile(File, File)}). Never writes or creates anything.
	 *
	 * @param mainFolder the folder the path is relative to
	 * @param path the (script supplied) path
	 *
	 * @return the normalized file below mainFolder, built as new File(mainFolder, relative normalized path) (mainFolder itself when the path is the main folder),
	 *         so no '..' remains for the OS to resolve through a symbolic link and the mainFolder prefix is kept as given
	 *
	 * @throws SecurityException if the path escapes the mainFolder (lexically or through a symbolic link) or is invalid; the message never contains the path
	 */
	@SuppressWarnings("nls")
	public static File resolveInside(final File mainFolder, final String path) throws SecurityException
	{
		File result = null;
		if (path != null && mainFolder != null)
		{
			try
			{
				File raw = new File(mainFolder, path);
				Path base = mainFolder.toPath().toAbsolutePath().normalize();
				Path target = raw.toPath().toAbsolutePath().normalize();
				if (target.startsWith(base))
				{
					Path relative = base.relativize(target);
					result = relative.toString().isEmpty() ? mainFolder : new File(mainFolder, relative.toString());
				}
			}
			catch (InvalidPathException e)
			{
				result = null;
			}
		}
		if (result == null || !checkParentFile(result, mainFolder))
		{
			throw new SecurityException("Browsing on the server out of the defaultFolder is not allowed");
		}
		return result;
	}

	/**
	 * Check that the path is 'absolute' on the server
	 *
	 * @param filePath the file path to check - must start with '/'
	 *
	 * @throws IllegalArgumentException if the path doesn't start with '/'
	 */
	public static void filePathCheck(final String filePath) throws IllegalArgumentException
	{
		if (filePath == null || filePath.isEmpty() || filePath.charAt(0) != '/')
		{
			throw new IllegalArgumentException("Remote path should start with '/'"); //$NON-NLS-1$
		}
	}

}
