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

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.extension.AfterEachCallback;
import org.junit.jupiter.api.extension.ExtensionContext;

/**
 * Shared helpers of the SVY-21860 tests (containment of server paths, also through symbolic links).
 * <p>
 * Links to a DIRECTORY are created with {@link #directoryLink(Path, Path)}: a symbolic link when possible, on Windows without the privilege a
 * directory junction (<code>mklink /J</code>, needs no privilege) instead. File links, dangling links and links with a relative or '..' target can
 * only be symbolic links, they are created with {@link #symlink(Path, Path)}.
 * <p>
 * When a link can't be created at all on this machine the test is skipped (the only use of Assumptions), unless the system property
 * {@value #REQUIRED_PROPERTY} is <code>true</code> (CI): then it is a failure, so a CI that can't create links does not report green with skipped tests.
 * <p>
 * Test classes that create junctions must be annotated with <code>@ExtendWith(SymlinkSupport.JunctionCleanup.class)</code>: a junction is not reported
 * as a symbolic link by NIO and a recursive delete (the @TempDir cleanup) would follow it, so every junction is removed (the link itself, never its
 * content) before the temp folder is cleaned up.
 */
final class SymlinkSupport
{
	/** the constant message of every rejection, it never contains a path */
	static final String MESSAGE = "Browsing on the server out of the defaultFolder is not allowed";

	/** the content of the marker file in the outside area */
	static final String SECRET = "secret";

	/** system property: when true, links that can't be created are a failure instead of a skipped test (set it on CI) */
	static final String REQUIRED_PROPERTY = "svy.symlinks.required";

	private static final List<Path> JUNCTIONS = new ArrayList<>();

	private SymlinkSupport()
	{
	}

	/** the link can't be created on this machine (no privilege, not supported) */
	private static final class Unavailable extends Exception
	{
		private static final long serialVersionUID = 1L;

		Unavailable(Throwable cause)
		{
			super(cause);
		}
	}

	private static boolean isWindows()
	{
		return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).startsWith("windows");
	}

	private static Boolean symlinksWork;

	/**
	 * One time, locale independent probe (the privilege error text is localized, so it can't be matched): can this machine create a symbolic link at all?
	 * After a successful probe every failure of a real link creation is a real error and is rethrown, never a skip.
	 */
	private static synchronized boolean canCreateSymlinks()
	{
		if (symlinksWork == null)
		{
			Path dir = null;
			try
			{
				dir = Files.createTempDirectory("svy21860-probe");
				Files.createSymbolicLink(dir.resolve("probe-link"), dir.resolve("probe-target"));
				symlinksWork = Boolean.TRUE;
			}
			catch (IOException | UnsupportedOperationException | SecurityException e)
			{
				symlinksWork = Boolean.FALSE;
			}
			finally
			{
				if (dir != null)
				{
					try
					{
						Files.deleteIfExists(dir.resolve("probe-link"));
						Files.deleteIfExists(dir);
					}
					catch (IOException ignore)
					{
						// a left over empty probe folder in the temp dir is harmless
					}
				}
			}
		}
		return symlinksWork.booleanValue();
	}

	/**
	 * Creates the symbolic link.
	 *
	 * @throws Unavailable only when this machine can't create symbolic links (the one time probe failed, UnsupportedOperationException, SecurityException);
	 *             every other problem (a link that already exists, any other I/O error) is rethrown as it is
	 */
	private static Path createSymlink(Path link, Path target) throws IOException, Unavailable
	{
		Files.createDirectories(link.getParent());
		if (!canCreateSymlinks()) throw new Unavailable(new IOException("a probe symbolic link can't be created (no privilege or not supported)"));
		try
		{
			return Files.createSymbolicLink(link, target);
		}
		catch (UnsupportedOperationException | SecurityException e)
		{
			throw new Unavailable(e);
		}
	}

	/** skips the test (or fails it when {@value #REQUIRED_PROPERTY} is true) */
	private static Path cannotCreate(String what, Throwable cause)
	{
		String message = what + " on this machine: " + cause;
		if (Boolean.getBoolean(REQUIRED_PROPERTY))
		{
			return Assertions.fail(message + " (" + REQUIRED_PROPERTY + "=true)");
		}
		return Assumptions.abort(message);
	}

	/**
	 * Creates a symbolic link (to a file, a directory, a dangling or a relative target), or aborts (skips) the test when this machine can't create
	 * symbolic links (fails instead when {@value #REQUIRED_PROPERTY} is true). Directory links should use {@link #directoryLink(Path, Path)}.
	 *
	 * @return the link
	 */
	static Path symlink(Path link, Path target) throws IOException
	{
		try
		{
			return createSymlink(link, target);
		}
		catch (Unavailable e)
		{
			return cannotCreate("symbolic links can't be created", e.getCause());
		}
	}

	/**
	 * Creates a link to an existing DIRECTORY: a symbolic link, or, on Windows when symbolic links can't be created (no privilege), a directory
	 * junction (<code>cmd /c mklink /J</code>, absolute target). Aborts (skips) the test when neither works (fails instead when {@value #REQUIRED_PROPERTY}
	 * is true). A junction is registered and removed by {@link JunctionCleanup}.
	 *
	 * @return the link
	 */
	static Path directoryLink(Path link, Path target) throws IOException
	{
		Unavailable failure;
		try
		{
			return createSymlink(link, target);
		}
		catch (Unavailable e)
		{
			failure = e;
		}
		if (isWindows() && Files.isDirectory(target))
		{
			try
			{
				return createJunction(link, target.toAbsolutePath().normalize());
			}
			catch (Unavailable e)
			{
				failure = e;
			}
		}
		return cannotCreate("neither a symbolic link nor a directory junction can be created", failure.getCause());
	}

	private static Path createJunction(Path link, Path absoluteTarget) throws IOException, Unavailable
	{
		Files.createDirectories(link.getParent());
		if (Files.exists(link, LinkOption.NOFOLLOW_LINKS)) throw new FileAlreadyExistsException(link.toString());
		Process process = new ProcessBuilder("cmd", "/c", "mklink", "/J", link.toAbsolutePath().toString(), absoluteTarget.toString()).redirectErrorStream(true)
			.start();
		String output = new String(process.getInputStream().readAllBytes());
		int exit;
		try
		{
			exit = process.waitFor();
		}
		catch (InterruptedException e)
		{
			Thread.currentThread().interrupt();
			throw new IOException("interrupted while creating a junction", e);
		}
		if (exit != 0 || !Files.exists(link, LinkOption.NOFOLLOW_LINKS))
		{
			throw new Unavailable(new IOException("mklink /J failed (exit " + exit + "): " + output.trim()));
		}
		synchronized (JUNCTIONS)
		{
			JUNCTIONS.add(link);
		}
		return link;
	}

	/**
	 * True if the path is a link: a symbolic link, or (Windows) a directory junction, which NIO does not report as a symbolic link (it is 'other').
	 */
	static boolean isLink(Path path) throws IOException
	{
		if (Files.isSymbolicLink(path)) return true;
		if (!isWindows() || !Files.exists(path, LinkOption.NOFOLLOW_LINKS)) return false;
		return Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS).isOther();
	}

	/**
	 * Removes the junctions created by {@link #directoryLink(Path, Path)} after every test (before the @TempDir cleanup, which would follow a junction
	 * and delete the content of its target). Only the link itself is deleted ({@link Files#delete(Path)}), never what it points to.
	 */
	static final class JunctionCleanup implements AfterEachCallback
	{
		@Override
		public void afterEach(ExtensionContext context) throws Exception
		{
			List<Path> junctions;
			synchronized (JUNCTIONS)
			{
				junctions = new ArrayList<>(JUNCTIONS);
				JUNCTIONS.clear();
			}
			Collections.reverse(junctions);
			IOException first = null;
			for (Path junction : junctions)
			{
				try
				{
					// a test can already have deleted it, and a real folder is never deleted here
					if (isLink(junction)) Files.delete(junction);
				}
				catch (IOException e)
				{
					if (first == null) first = e;
				}
			}
			if (first != null) throw first;
		}
	}

	/**
	 * Creates the 'outside' area: a folder next to the server folder with a marker file (marker.txt) in it.
	 */
	static Path outsideArea(Path tempDir) throws IOException
	{
		Path outside = Files.createDirectories(tempDir.resolve("outsidearea"));
		Files.write(outside.resolve("marker.txt"), SECRET.getBytes(StandardCharsets.UTF_8));
		return outside;
	}

	/** true if the marker file in the outside area is still there with its original content */
	static boolean markerIntact(Path outside) throws IOException
	{
		Path marker = outside.resolve("marker.txt");
		return Files.isRegularFile(marker) && SECRET.equals(Files.readString(marker));
	}
}
