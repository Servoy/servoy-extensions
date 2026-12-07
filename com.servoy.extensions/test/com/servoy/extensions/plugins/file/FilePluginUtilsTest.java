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

import static com.servoy.extensions.plugins.file.SymlinkSupport.MESSAGE;
import static com.servoy.extensions.plugins.file.SymlinkSupport.directoryLink;
import static com.servoy.extensions.plugins.file.SymlinkSupport.markerIntact;
import static com.servoy.extensions.plugins.file.SymlinkSupport.outsideArea;
import static com.servoy.extensions.plugins.file.SymlinkSupport.symlink;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

@ExtendWith(SymlinkSupport.JunctionCleanup.class)
public class FilePluginUtilsTest
{
	@TempDir
	Path tempDir;

	@Test
	public void folderItselfAndDirectChildrenAreInside()
	{
		File root = tempDir.toFile();
		assertTrue(FilePluginUtils.checkParentFile(root, root));
		assertTrue(FilePluginUtils.checkParentFile(new File(root, "a.txt"), root));
	}

	@Test
	public void nestedFilesAreInside()
	{
		File root = tempDir.toFile();
		assertTrue(FilePluginUtils.checkParentFile(new File(root, "a/b/c.txt"), root));
	}

	@Test
	public void filesOutsideTheFolderAreRejected()
	{
		File root = new File(tempDir.toFile(), "root");
		assertFalse(FilePluginUtils.checkParentFile(new File(tempDir.toFile(), "other/a.txt"), root));
		assertFalse(FilePluginUtils.checkParentFile(tempDir.toFile(), root));
	}

	@Test
	public void nullFileIsRejected()
	{
		assertFalse(FilePluginUtils.checkParentFile(null, tempDir.toFile()));
	}

	@Test
	public void remotePathMustStartWithSlash()
	{
		assertDoesNotThrow(() -> FilePluginUtils.filePathCheck("/folder/file.txt"));
		assertThrows(IllegalArgumentException.class, () -> FilePluginUtils.filePathCheck("folder/file.txt"));
	}

	@Test
	public void emptyOrNullRemotePathIsRejected()
	{
		assertThrows(IllegalArgumentException.class, () -> FilePluginUtils.filePathCheck(""));
		assertThrows(IllegalArgumentException.class, () -> FilePluginUtils.filePathCheck(null));
	}

	// --- SVY-21860: lexical containment ---

	/** the 'server folder' of the SVY-21860 tests: tempDir/server, with a sibling 'outside' area (marker file) and a sibling server2 */
	private File root;
	private Path outside;

	@BeforeEach
	public void createFolders() throws Exception
	{
		root = Files.createDirectories(tempDir.resolve("server")).toFile();
		outside = outsideArea(tempDir);
		Files.createDirectories(tempDir.resolve("server2"));
	}

	private void assertRejected(String path)
	{
		SecurityException e = assertThrows(SecurityException.class, () -> FilePluginUtils.resolveInside(root, path), path);
		assertEquals(MESSAGE, e.getMessage());
	}

	@ParameterizedTest
	@ValueSource(strings = { "/../x.txt", "/a/../../x.txt", "/../../etc/passwd", "../x.txt", "/../server2/x.txt", "/../outsidearea/marker.txt", "/a/b/../../../x.txt" })
	public void escapingPathsAreRejectedByBothMethods(String path) throws Exception
	{
		assertFalse(FilePluginUtils.checkParentFile(new File(root, path), root), path);
		assertRejected(path);
		assertTrue(markerIntact(outside));
	}

	@Test
	public void siblingWithTheSameNamePrefixIsRejected()
	{
		File server2 = new File(root.getParentFile(), "server2");
		assertFalse(FilePluginUtils.checkParentFile(new File(server2, "x.txt"), root));
		assertFalse(FilePluginUtils.checkParentFile(server2, root));
		assertRejected("/../server2/x.txt");
	}

	@Test
	public void folderItselfAndChildrenAreInsideAfterResolve() throws Exception
	{
		assertTrue(FilePluginUtils.checkParentFile(root, root));
		assertEquals(root, FilePluginUtils.resolveInside(root, ""));
		assertEquals(root, FilePluginUtils.resolveInside(root, "/"));
		assertEquals(new File(root, "a.txt"), FilePluginUtils.resolveInside(root, "/a.txt"));
		assertEquals(new File(root, "a/b/c.txt"), FilePluginUtils.resolveInside(root, "/a/b/c.txt"));
	}

	@Test
	public void dotDotThatStaysInsideIsAllowedAndTheResultIsNormalized() throws Exception
	{
		File result = FilePluginUtils.resolveInside(root, "/a/../b.txt");

		assertEquals(new File(root, "b.txt"), result);
		for (Path element : result.toPath())
		{
			assertFalse("..".equals(element.toString()), "no '..' is left for the OS");
		}
		assertTrue(FilePluginUtils.checkParentFile(result, root));
	}

	@Test
	public void aFileThatStillContainsDotDotIsNotAcceptedByCheckParentFile()
	{
		// callers must hand in a normalized file (the OS resolves link/.. differently from the lexical normalization)
		assertFalse(FilePluginUtils.checkParentFile(new File(root, "a/../b.txt"), root));
	}

	@Test
	public void nullPathAndNullFolderAreRejected()
	{
		assertThrows(SecurityException.class, () -> FilePluginUtils.resolveInside(root, null));
		assertThrows(SecurityException.class, () -> FilePluginUtils.resolveInside(null, "/a"));
		assertFalse(FilePluginUtils.checkParentFile(new File(root, "a"), null));
	}

	@Test
	public void nulCharacterIsRejected()
	{
		assertFalse(FilePluginUtils.checkParentFile(new File(root, "a\u0000b"), root));
		assertThrows(SecurityException.class, () -> FilePluginUtils.resolveInside(root, "/a\u0000b"));
		assertThrows(SecurityException.class, () -> FilePluginUtils.resolveInside(root, "/\u0000"));
	}

	@Test
	public void backslashIsOnlyASeparatorWhereTheOSSaysSo() throws Exception
	{
		boolean backslashSeparates = File.separatorChar == '\\';
		if (backslashSeparates)
		{
			// Windows: /..\x is a parent traversal
			assertRejected("/..\\x.txt");
			assertRejected("/a\\..\\..\\x.txt");
			assertEquals(new File(root, "b.txt"), FilePluginUtils.resolveInside(root, "/a\\..\\b.txt"));
		}
		else
		{
			// elsewhere the backslash is a plain character of the name, the result stays below the folder
			File result = FilePluginUtils.resolveInside(root, "/..\\x.txt");
			assertTrue(FilePluginUtils.checkParentFile(result, root));
			assertEquals("..\\x.txt", result.getName());
		}
	}

	@Test
	public void relativeBaseFolderStillWorks() throws Exception
	{
		// the working directory itself as a relative base ("."): nothing is created in the working directory, the check only reads
		File base = new File(".");
		assertFalse(base.isAbsolute());

		assertTrue(FilePluginUtils.checkParentFile(new File(base, "a/b.txt"), base));
		assertTrue(FilePluginUtils.checkParentFile(base, base));
		assertEquals(new File(base, "b.txt"), FilePluginUtils.resolveInside(base, "/a/../b.txt"));
		assertThrows(SecurityException.class, () -> FilePluginUtils.resolveInside(base, "/../x.txt"));
		assertFalse(FilePluginUtils.checkParentFile(root, base), "an absolute folder elsewhere is not below the relative base");
	}

	@Test
	public void nonExistingBaseFolderFailsClosed()
	{
		File missing = new File(tempDir.toFile(), "does-not-exist");
		assertFalse(FilePluginUtils.checkParentFile(new File(missing, "a.txt"), missing));
		assertFalse(FilePluginUtils.checkParentFile(missing, missing));
		assertRejected2(missing, "/a.txt");
	}

	private void assertRejected2(File base, String path)
	{
		SecurityException e = assertThrows(SecurityException.class, () -> FilePluginUtils.resolveInside(base, path));
		assertEquals(MESSAGE, e.getMessage());
	}

	// --- SVY-21860: symbolic links (skipped, via SymlinkSupport, when this machine can't create links) ---

	@Nested
	class Symlinks
	{
		@Test
		public void symlinkedSubFolderToOutsideIsRejectedForNewExistingAndTheLinkItself() throws Exception
		{
			directoryLink(root.toPath().resolve("link"), outside);

			assertFalse(FilePluginUtils.checkParentFile(new File(root, "link/new.txt"), root), "not yet existing child");
			assertFalse(FilePluginUtils.checkParentFile(new File(root, "link/marker.txt"), root), "existing outside file");
			assertFalse(FilePluginUtils.checkParentFile(new File(root, "link"), root), "the link itself");
			assertRejected("/link/new.txt");
			assertRejected("/link/marker.txt");
			assertRejected("/link");
			assertTrue(markerIntact(outside));
			assertFalse(Files.exists(outside.resolve("new.txt")));
		}

		@Test
		public void dotDotAfterAnOutsideLinkIsRejected() throws Exception
		{
			// the round-1 bypass: link/../x.txt with link pointing outside is judged lexically as inside, the OS resolves it through the link
			directoryLink(root.toPath().resolve("link"), outside);

			assertFalse(FilePluginUtils.checkParentFile(new File(root, "link/../x.txt"), root));
			// resolveInside normalizes lexically (link/../x.txt becomes x.txt inside the folder), what is checked is what is used
			File result = assertDoesNotThrow(() -> FilePluginUtils.resolveInside(root, "/link/../x.txt"));
			assertEquals(new File(root, "x.txt"), result);
			assertFalse(Files.exists(outside.getParent().resolve("x.txt")));
		}

		@Test
		public void symlinkToAnotherLocationInsideIsAllowed() throws Exception
		{
			Path real = Files.createDirectories(root.toPath().resolve("real"));
			Files.writeString(real.resolve("existing.txt"), "x");
			directoryLink(root.toPath().resolve("alias"), real);

			assertTrue(FilePluginUtils.checkParentFile(new File(root, "alias"), root));
			assertTrue(FilePluginUtils.checkParentFile(new File(root, "alias/existing.txt"), root), "existing target");
			assertTrue(FilePluginUtils.checkParentFile(new File(root, "alias/new.txt"), root), "not yet existing file below it");
			assertEquals(new File(root, "alias/new.txt"), FilePluginUtils.resolveInside(root, "/alias/new.txt"));
		}

		@Test
		public void finalComponentLinkToAnOutsideFileIsJudgedOnItsRealTarget() throws Exception
		{
			symlink(root.toPath().resolve("filelink"), outside.resolve("marker.txt"));

			assertFalse(FilePluginUtils.checkParentFile(new File(root, "filelink"), root));
			assertRejected("/filelink");
		}

		@Test
		public void finalComponentLinkToAnInsideFileIsAllowed() throws Exception
		{
			Files.writeString(root.toPath().resolve("target.txt"), "x");
			symlink(root.toPath().resolve("filelink"), root.toPath().resolve("target.txt"));

			assertTrue(FilePluginUtils.checkParentFile(new File(root, "filelink"), root));
		}

		@Test
		public void danglingLinkPointingOutsideIsRejected() throws Exception
		{
			symlink(root.toPath().resolve("dangling"), outside.resolve("not-there.txt"));

			assertFalse(FilePluginUtils.checkParentFile(new File(root, "dangling"), root));
			assertRejected("/dangling");
			assertFalse(Files.exists(outside.resolve("not-there.txt")));
		}

		@Test
		public void danglingLinkPointingInsideIsAllowed() throws Exception
		{
			symlink(root.toPath().resolve("dangling"), root.toPath().resolve("not-there.txt"));

			assertTrue(FilePluginUtils.checkParentFile(new File(root, "dangling"), root));
		}

		@Test
		public void danglingLinkWithADotDotTargetIsRejected() throws Exception
		{
			// the target is not normalized before it is resolved: any '..' in it fails closed, even when it would end up inside
			symlink(root.toPath().resolve("dotdot"), Path.of("..", "server", "not-there.txt"));

			assertFalse(FilePluginUtils.checkParentFile(new File(root, "dotdot"), root));
			assertRejected("/dotdot");
		}

		@Test
		public void linkChainEndingOutsideIsRejected() throws Exception
		{
			Path second = directoryLink(root.toPath().resolve("second"), outside);
			directoryLink(root.toPath().resolve("first"), second);

			assertFalse(FilePluginUtils.checkParentFile(new File(root, "first"), root));
			assertFalse(FilePluginUtils.checkParentFile(new File(root, "first/marker.txt"), root));
			assertRejected("/first/new.txt");
		}

		@Test
		public void linkChainStayingInsideIsAllowed() throws Exception
		{
			Path real = Files.createDirectories(root.toPath().resolve("real"));
			Path second = directoryLink(root.toPath().resolve("second"), real);
			directoryLink(root.toPath().resolve("first"), second);

			assertTrue(FilePluginUtils.checkParentFile(new File(root, "first/new.txt"), root));
		}

		@Test
		public void baseFolderThatIsASymlinkStillWorks() throws Exception
		{
			Path realBase = Files.createDirectories(tempDir.resolve("realbase"));
			Files.writeString(realBase.resolve("a.txt"), "x");
			File linkedBase = directoryLink(tempDir.resolve("linkedbase"), realBase).toFile();
			directoryLink(realBase.resolve("out"), outside);

			assertTrue(FilePluginUtils.checkParentFile(new File(linkedBase, "a.txt"), linkedBase), "existing child");
			assertTrue(FilePluginUtils.checkParentFile(new File(linkedBase, "new/b.txt"), linkedBase), "new child");
			assertTrue(FilePluginUtils.checkParentFile(linkedBase, linkedBase));
			assertFalse(FilePluginUtils.checkParentFile(new File(linkedBase, "out/x.txt"), linkedBase), "outside still rejected");
			assertFalse(FilePluginUtils.checkParentFile(new File(tempDir.toFile(), "server2/x.txt"), linkedBase));
			assertRejected2(linkedBase, "/out/marker.txt");
		}

		@Test
		public void siblingPrefixViaSymlinkIsRejected() throws Exception
		{
			// the real path of the link target (.../server2) starts with the string of the base (.../server), but not component wise
			symlink(root.toPath().resolve("link"), Path.of("..", "server2"));

			assertFalse(FilePluginUtils.checkParentFile(new File(root, "link/x.txt"), root));
			assertFalse(FilePluginUtils.checkParentFile(new File(root, "link"), root));
			assertRejected("/link/x.txt");
			assertFalse(Files.exists(tempDir.resolve("server2/x.txt")));
		}

		@Test
		public void siblingPrefixViaADirectoryLinkWithAnAbsoluteTargetIsRejected() throws Exception
		{
			// same as above with an absolute target, so it also runs with a junction (no symbolic link privilege needed)
			directoryLink(root.toPath().resolve("link"), tempDir.resolve("server2"));

			assertFalse(FilePluginUtils.checkParentFile(new File(root, "link/x.txt"), root));
			assertFalse(FilePluginUtils.checkParentFile(new File(root, "link"), root));
			assertRejected("/link/x.txt");
			assertFalse(Files.exists(tempDir.resolve("server2/x.txt")));
		}

		@Test
		public void linkLoopFailsClosed() throws Exception
		{
			// a -> b, b -> a: the dangling link resolution gives up after MAX_LINK_DEPTH and rejects (symbolic links only, a junction needs an existing target)
			Path a = root.toPath().resolve("a");
			Path b = root.toPath().resolve("b");
			symlink(a, b);
			symlink(b, a);

			assertFalse(FilePluginUtils.checkParentFile(new File(root, "a"), root), "a -> b -> a");
			assertFalse(FilePluginUtils.checkParentFile(new File(root, "b/x.txt"), root), "below a link loop");
			assertRejected("/a");
			assertRejected("/b/x.txt");
		}

		@Test
		public void rejectionMessageContainsNeitherThePathNorTheLinkTarget() throws Exception
		{
			directoryLink(root.toPath().resolve("link"), outside);

			SecurityException e = assertThrows(SecurityException.class, () -> FilePluginUtils.resolveInside(root, "/link/marker.txt"));

			assertEquals(MESSAGE, e.getMessage());
			assertFalse(e.getMessage().contains("link"));
			assertFalse(e.getMessage().contains("outsidearea"));
			assertFalse(e.getMessage().contains("marker"));
		}
	}
}
