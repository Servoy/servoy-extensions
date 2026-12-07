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
import static com.servoy.extensions.plugins.file.SymlinkSupport.isLink;
import static com.servoy.extensions.plugins.file.SymlinkSupport.markerIntact;
import static com.servoy.extensions.plugins.file.SymlinkSupport.outsideArea;
import static com.servoy.extensions.plugins.file.SymlinkSupport.symlink;
import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;

import com.servoy.j2db.plugins.IAllWebClientPluginAccess;
import com.servoy.j2db.plugins.IUploadData;

/**
 * Unit tests for {@link FileProvider} in a browser client (web/NG, mocked {@link IAllWebClientPluginAccess}): downloads, open in the
 * browser, reads/writes of server side JSFiles and streaming uploads into a temp folder that acts as the default upload folder.
 */
@ExtendWith(SymlinkSupport.JunctionCleanup.class)
public class FileProviderWebClientTest
{
	private static final byte[] PDF = "%PDF-1.4 body".getBytes(StandardCharsets.US_ASCII);

	@TempDir
	Path tempDir;

	private IAllWebClientPluginAccess web;
	private FileProvider provider;
	private File serverFolder;

	@BeforeEach
	public void setUp() throws Exception
	{
		serverFolder = Files.createDirectory(tempDir.resolve("server")).toFile();
		IFileService service = mock(IFileService.class);
		when(service.getDefaultFolder(any())).thenReturn(serverFolder);

		web = mock(IAllWebClientPluginAccess.class);
		when(web.getClientID()).thenReturn("client-1");
		when(web.getRemoteService(IFileService.class.getName())).thenReturn(service);
		when(web.serveResource(anyString(), any(byte[].class), anyString())).thenReturn("resources/dl");
		when(web.serveResource(anyString(), any(byte[].class), anyString(), anyString())).thenReturn("resources/inline");

		FilePlugin plugin = new FilePlugin();
		plugin.initialize(web);
		provider = new FileProvider(plugin);
	}

	@AfterEach
	public void tearDown()
	{
		provider.unload();
	}

	private File write(String name, byte[] content) throws Exception
	{
		Path p = tempDir.resolve(name);
		Files.createDirectories(p.getParent());
		return Files.write(p, content).toFile();
	}

	private JSFile upload(String name, byte[] content)
	{
		IUploadData data = mock(IUploadData.class);
		when(data.getName()).thenReturn(name);
		when(data.getBytes()).thenReturn(content);
		when(data.getInputStream()).thenReturn(new ByteArrayInputStream(content));
		return new JSFile(data, web);
	}

	// --- downloads (file name only, no file on the server) ---

	@Test
	public void writeFileWithANameServesADownload() throws Exception
	{
		assertTrue(provider.js_writeFile("report.pdf", PDF, null));

		verify(web).serveResource("report.pdf", PDF, "application/pdf");
		verify(web).showURL("resources/dl", "_self", null, 0, false);
	}

	@Test
	public void writeFileUsesTheGivenMimeTypeTrimmed() throws Exception
	{
		assertTrue(provider.js_writeFile("data.bin", new byte[] { 1 }, " application/x-test "));

		verify(web).serveResource("data.bin", new byte[] { 1 }, "application/x-test");
	}

	@Test
	public void writeFileWithoutNameUsesADefaultName() throws Exception
	{
		assertTrue(provider.js_writeFile((String)null, PDF, "application/pdf"));

		verify(web).serveResource("file.bin", PDF, "application/pdf");
	}

	@Test
	public void writeFileWithoutDataFails() throws Exception
	{
		assertFalse(provider.js_writeFile("report.pdf", null, null));
		verify(web, never()).serveResource(anyString(), any(byte[].class), anyString());
	}

	@Test
	public void writeFileToAJSFileWritesTheFile() throws Exception
	{
		File f = tempDir.resolve("written.bin").toFile();

		assertTrue(provider.js_writeFile(new JSFile(f, web), new byte[] { 4, 5 }, null));

		assertArrayEquals(new byte[] { 4, 5 }, Files.readAllBytes(f.toPath()));
		verify(web, never()).serveResource(anyString(), any(byte[].class), anyString());
	}

	@Test
	public void writeTextWithANameServesADownloadWithTheCharset() throws Exception
	{
		assertTrue(provider.js_writeTXTFile("notes.txt", "caf\u00e9", "UTF-8"));

		ArgumentCaptor<byte[]> bytes = ArgumentCaptor.forClass(byte[].class);
		verify(web).serveResource(eq("notes.txt"), bytes.capture(), eq("text/plain; charset=\"UTF-8\""));
		assertEquals("caf\u00e9", new String(bytes.getValue(), StandardCharsets.UTF_8));
		verify(web).showURL("resources/dl", "_self", null, 0, false);
	}

	@Test
	public void writeXmlWithoutFileServesFileXml() throws Exception
	{
		assertTrue(provider.js_writeXMLFile((String)null, "<a/>"));

		verify(web).serveResource(eq("file.xml"), any(byte[].class), eq("text/xml; charset=\"UTF-8\""));
	}

	@Test
	public void writeTextDownloadWithAnUnknownEncodingFails() throws Exception
	{
		assertFalse(provider.js_writeTXTFile("notes.txt", "x", "no-such-charset"));
		verify(web, never()).serveResource(anyString(), any(byte[].class), anyString());
	}

	@Test
	public void writeTextToAJSFileWritesTheFile() throws Exception
	{
		File f = tempDir.resolve("t.txt").toFile();

		assertTrue(provider.js_writeTXTFile(new JSFile(f, web), "hello"));

		assertEquals("hello", Files.readString(f.toPath()));
	}

	// --- open in the browser ---

	@Test
	public void openFileServesItInlineInANewWindowByDefault() throws Exception
	{
		File f = write("open.pdf", PDF);

		assertTrue(provider.js_openFile(new JSFile(f, web)));

		verify(web).serveResource("open.pdf", PDF, "application/pdf", "inline");
		verify(web).showURL("resources/inline", "_blank", null, 0, true);
	}

	@Test
	public void openFileUsesTheGivenTargetAndOptions() throws Exception
	{
		File f = write("open.pdf", PDF);

		assertTrue(provider.js_openFile(new JSFile(f, web), "_self", "width=200"));

		verify(web).showURL("resources/inline", "_self", "width=200", 0, true);
	}

	@Test
	public void openDataServesItInline() throws Exception
	{
		assertTrue(provider.js_openFile("data.pdf", PDF, null));
		assertTrue(provider.js_openFile(null, PDF, " text/plain ", "frame1", null));

		verify(web).serveResource("data.pdf", PDF, "application/pdf", "inline");
		verify(web).serveResource("file.bin", PDF, "text/plain", "inline");
		verify(web).showURL("resources/inline", "_blank", null, 0, true);
		verify(web).showURL("resources/inline", "frame1", null, 0, true);
	}

	// --- reading server side files ---

	@Test
	public void readTextOfAJSFileUsesItsStream() throws Exception
	{
		JSFile f = new JSFile(write("r.txt", "line1\r\nline2".getBytes(StandardCharsets.UTF_8)), web);

		assertEquals("line1\nline2", provider.js_readTXTFile(f, null));
		assertEquals("line1\nline2", provider.js_readTXTFile(f));
	}

	@Test
	public void readTextOfAJSFileSkipsTheUtfBom() throws Exception
	{
		JSFile f = new JSFile(write("bom.txt", new byte[] { (byte)0xEF, (byte)0xBB, (byte)0xBF, 'h', 'i' }), web);

		assertEquals("hi", provider.js_readTXTFile(f, "UTF-8"));
	}

	@Test
	public void readTextOfAnUploadWithoutStreamIsEmpty()
	{
		IUploadData data = mock(IUploadData.class);

		assertEquals("", provider.js_readTXTFile(new JSFile(data, web), null));
	}

	@Test
	public void readTextOfAJSFileWithAnUnknownEncodingIsNull() throws Exception
	{
		File f = write("u.txt", new byte[] { 'x' });

		assertNull(provider.js_readTXTFile(new JSFile(f, web), "no-such-charset"));
		assertTrue(f.delete()); // the stream was closed
	}

	@Test
	public void readTextOfAPathReadsTheFile() throws Exception
	{
		File f = write("p.txt", "path".getBytes(StandardCharsets.UTF_8));

		assertEquals("path", provider.js_readTXTFile(f.getPath(), "UTF-8"));
	}

	private static final byte[] FIVE = { 1, 2, 3, 4, 5 };

	/** size smaller than, equal to and larger than the length, 0, negative and the no-size overload for any kind of JSFile */
	private void assertReadHonoursTheSize(JSFile f)
	{
		assertAll(
			() -> assertArrayEquals(new byte[] { 1, 2 }, provider.js_readFile(f, 2), "size smaller than the length"),
			() -> assertArrayEquals(new byte[] { 1 }, provider.js_readFile(f, 1), "size 1"),
			() -> assertArrayEquals(FIVE, provider.js_readFile(f, 5), "size equal to the length"),
			() -> assertArrayEquals(FIVE, provider.js_readFile(f, 100), "size larger than the length"),
			() -> assertArrayEquals(new byte[0], provider.js_readFile(f, 0), "size 0 gives an empty array"),
			() -> assertArrayEquals(FIVE, provider.js_readFile(f, -1), "negative size gives everything"),
			() -> assertArrayEquals(FIVE, provider.js_readFile(f), "no size gives everything"));
	}

	@Test
	public void readFileOfALocalJSFileHonoursTheSize() throws Exception
	{
		assertReadHonoursTheSize(new JSFile(write("b.bin", FIVE), web));
	}

	@Test
	public void readFileOfARemoteJSFileHonoursTheSize() throws Exception
	{
		File f = new File(serverFolder, "sub/r.bin");
		Files.createDirectories(f.getParentFile().toPath());
		Files.write(f.toPath(), FIVE);

		assertReadHonoursTheSize(new JSFile(new RemoteFile(f, serverFolder, web), web));
	}

	@Test
	public void readFileOfAnUploadWithoutBackingFileHonoursTheSize() throws Exception
	{
		assertReadHonoursTheSize(upload("u.bin", FIVE));
	}

	@Test
	public void readFileOfAnEmptyUploadWithASizeIsEmpty() throws Exception
	{
		JSFile f = upload("e.bin", new byte[0]);

		assertArrayEquals(new byte[0], provider.js_readFile(f, 3));
		assertArrayEquals(new byte[0], provider.js_readFile(f, 0));
	}

	@Test
	public void readFileOfAnUploadWithoutBytesIsNull() throws Exception
	{
		IUploadData data = mock(IUploadData.class);

		assertNull(provider.js_readFile(new JSFile(data, web), 3));
	}

	@Test
	public void readFileOfAMissingLocalJSFileIsNull() throws Exception
	{
		assertNull(provider.js_readFile(new JSFile(tempDir.resolve("missing.bin").toFile(), web), 3));
	}

	@Test
	public void readFileOfAPathHonoursTheSize() throws Exception
	{
		File f = write("b.bin", new byte[] { 1, 2, 3 });

		assertArrayEquals(new byte[] { 1, 2 }, provider.js_readFile(f.getPath(), 2));
	}

	// --- streaming uploads to the server folder ---

	@Test
	public void uploadWithoutServerNameIsStoredUnderItsOwnName() throws Exception
	{
		assertNull(provider.js_streamFilesToServer(upload("doc.pdf", PDF), null, null));

		assertArrayEquals(PDF, Files.readAllBytes(new File(serverFolder, "doc.pdf").toPath()));
	}

	@Test
	public void uploadNameWithAClientPathOnlyKeepsTheName() throws Exception
	{
		provider.js_streamFilesToServer(upload("C:\\Users\\me\\doc.pdf", PDF), null, null);

		assertTrue(new File(serverFolder, "doc.pdf").exists());
	}

	@Test
	public void uploadToAServerPathCreatesTheFolders() throws Exception
	{
		provider.js_streamFilesToServer(upload("doc.pdf", PDF), "/a/b/renamed.pdf", null);

		assertArrayEquals(PDF, Files.readAllBytes(new File(serverFolder, "a/b/renamed.pdf").toPath()));
	}

	@Test
	public void uploadToAServerFolderKeepsTheUploadName() throws Exception
	{
		provider.js_streamFilesToServer(upload("doc.pdf", PDF), "/folder", null);
		provider.js_streamFilesToServer(upload("other.pdf", PDF), "/folder/", null);

		assertTrue(new File(serverFolder, "folder/doc.pdf").exists());
		assertTrue(new File(serverFolder, "folder/other.pdf").exists());
	}

	@Test
	public void severalUploadsAreMatchedWithTheirServerNamesByIndex() throws Exception
	{
		Object[] uploads = { upload("one.txt", new byte[] { 1 }), upload("two.txt", new byte[] { 2 }) };

		provider.js_streamFilesToServer(uploads, new Object[] { "/first.txt" }, null);

		assertArrayEquals(new byte[] { 1 }, Files.readAllBytes(new File(serverFolder, "first.txt").toPath()));
		assertArrayEquals(new byte[] { 2 }, Files.readAllBytes(new File(serverFolder, "two.txt").toPath()));
	}

	@Test
	public void uploadOverwritesAnExistingServerFile() throws Exception
	{
		Files.writeString(serverFolder.toPath().resolve("doc.pdf"), "old content that is longer");

		provider.js_streamFilesToServer(upload("doc.pdf", PDF), "/doc.pdf", null);

		assertArrayEquals(PDF, Files.readAllBytes(new File(serverFolder, "doc.pdf").toPath()));
	}

	private JSFile remoteTarget(String relativePath)
	{
		return new JSFile(new RemoteFile(new File(serverFolder, relativePath), serverFolder, web), web);
	}

	@Test
	public void uploadToARemoteJSFileKeepsItsFolder() throws Exception
	{
		provider.js_streamFilesToServer(upload("doc.pdf", PDF), remoteTarget("sub/target.pdf"), null);

		assertArrayEquals(PDF, Files.readAllBytes(new File(serverFolder, "sub/target.pdf").toPath()));
		assertFalse(new File(serverFolder, "target.pdf").exists());
		assertFalse(new File(serverFolder, "doc.pdf").exists());
	}

	@Test
	public void uploadToARemoteJSFileWithoutExtensionIsAFolder() throws Exception
	{
		provider.js_streamFilesToServer(upload("doc.pdf", PDF), remoteTarget("sub/folder"), null);

		assertArrayEquals(PDF, Files.readAllBytes(new File(serverFolder, "sub/folder/doc.pdf").toPath()));
		assertFalse(new File(serverFolder, "sub/folder").isFile());
	}

	@Test
	public void uploadToARemoteJSFileInTheRootUsesItsName() throws Exception
	{
		provider.js_streamFilesToServer(upload("doc.pdf", PDF), remoteTarget("renamed.pdf"), null);

		assertArrayEquals(PDF, Files.readAllBytes(new File(serverFolder, "renamed.pdf").toPath()));
		assertFalse(new File(serverFolder, "doc.pdf").exists());
	}

	@Test
	public void uploadToARemoteJSFileMatchesTheStringForm() throws Exception
	{
		provider.js_streamFilesToServer(upload("doc.pdf", PDF), remoteTarget("x/y/z.pdf"), null);
		provider.js_streamFilesToServer(upload("doc.pdf", PDF), "/x/y/s.pdf", null);

		assertTrue(new File(serverFolder, "x/y/z.pdf").isFile());
		assertTrue(new File(serverFolder, "x/y/s.pdf").isFile());
	}

	@Test
	public void uploadToANonRemoteJSFileOnlyUsesItsName() throws Exception
	{
		JSFile target = new JSFile(tempDir.resolve("elsewhere/other.pdf").toFile(), web);

		provider.js_streamFilesToServer(upload("doc.pdf", PDF), target, null);

		assertArrayEquals(PDF, Files.readAllBytes(new File(serverFolder, "other.pdf").toPath()));
		assertFalse(tempDir.resolve("elsewhere").toFile().exists());
	}

	@Test
	public void uploadToARemoteJSFileWithDotDotIsRejectedAndWritesNothingOutside() throws Exception
	{
		JSFile upload = upload("doc.pdf", PDF);
		JSFile target = remoteTarget("../outside.pdf");

		assertThrows(SecurityException.class, () -> provider.js_streamFilesToServer(upload, target, null));
		assertFalse(tempDir.resolve("outside.pdf").toFile().exists());
		assertFalse(new File(serverFolder, "outside.pdf").exists());
	}

	@Test
	public void uploadToARemoteJSFileWithDotDotInTheMiddleIsRejected() throws Exception
	{
		JSFile upload = upload("doc.pdf", PDF);
		JSFile target = remoteTarget("sub/../../outside2.pdf");

		assertThrows(SecurityException.class, () -> provider.js_streamFilesToServer(upload, target, null));
		assertFalse(tempDir.resolve("outside2.pdf").toFile().exists());
	}

	@Test
	public void uploadToARemoteJSFileOfTheRootFolderStaysInsideTheServerFolder() throws Exception
	{
		provider.js_streamFilesToServer(upload("doc.pdf", PDF), new JSFile(new RemoteFile(serverFolder, serverFolder, web), web), null);

		// nothing is written next to the server folder, and the server folder is still a folder
		assertTrue(serverFolder.isDirectory());
		assertArrayEquals(new String[] { "server" }, tempDir.toFile().list());
	}


	@Test
	public void uploadServerNameMustStartWithASlash()
	{
		JSFile upload = upload("doc.pdf", PDF);

		assertThrows(IllegalArgumentException.class, () -> provider.js_streamFilesToServer(upload, "doc.pdf", null));
	}

	@Test
	public void uploadWithoutContentWritesNothing() throws Exception
	{
		IUploadData data = mock(IUploadData.class);
		when(data.getName()).thenReturn("empty.pdf");

		provider.js_streamFilesToServer(new JSFile(data, web), null, null);

		assertFalse(new File(serverFolder, "empty.pdf").exists());
	}

	@Test
	public void uploadWithoutFilesOrServerFolderDoesNothing() throws Exception
	{
		assertNull(provider.js_streamFilesToServer(null, null, null));

		when(web.getRemoteService(IFileService.class.getName())).thenThrow(new IllegalStateException("no server"));
		assertNull(provider.js_streamFilesToServer(upload("doc.pdf", PDF), null, null));
		assertFalse(new File(serverFolder, "doc.pdf").exists());
	}

	@Test
	public void defaultUploadLocationIsTheCanonicalServerFolder() throws Exception
	{
		assertEquals(serverFolder.getCanonicalPath(), provider.js_getDefaultUploadLocation());
	}

	@Test
	public void uploadOutsideTheServerFolderIsRejected()
	{
		JSFile upload = upload("doc.pdf", PDF);

		assertThrows(SecurityException.class, () -> provider.js_streamFilesToServer(upload, "/../escaped.pdf", null));
		assertFalse(tempDir.resolve("escaped.pdf").toFile().exists());
	}

	@Test
	public void showUrlIsNotUsedForServerSideWrites() throws Exception
	{
		provider.js_writeFile(new JSFile(tempDir.resolve("x.bin").toFile(), web), new byte[] { 1 }, null);

		verify(web, never()).showURL(anyString(), anyString(), isNull(), anyInt(), anyBoolean());
	}

	// --- SVY-21860: server paths must stay inside the server folder (lexically and through symbolic links) ---

	/** the folder next to the server folder, with marker.txt: nothing in it may ever be created, listed, read, modified or deleted */
	private Path outside() throws Exception
	{
		return outsideArea(tempDir);
	}

	private void assertOutsideUntouched(Path outside) throws Exception
	{
		assertTrue(markerIntact(outside));
		assertArrayEquals(new String[] { "marker.txt" }, outside.toFile().list(), "nothing was created next to the marker file");
	}

	private JSFile remoteJS(String relativePath)
	{
		return new JSFile(new RemoteFile(new File(serverFolder, relativePath), serverFolder, web), web);
	}

	private void assertRejection(SecurityException e)
	{
		assertEquals(MESSAGE, e.getMessage());
	}

	@Test
	public void uploadToAStringTargetOutsideIsRejectedForEveryEscapeForm() throws Exception
	{
		Path outside = outside();
		JSFile upload = upload("doc.pdf", PDF);

		for (String target : new String[] { "/../outsidearea/x.pdf", "/a/../../outsidearea/x.pdf", "/../outsidearea/marker.txt" })
		{
			assertRejection(assertThrows(SecurityException.class, () -> provider.js_streamFilesToServer(upload, target, null), target));
		}
		assertOutsideUntouched(outside);
		assertEquals(0, serverFolder.list().length, "no folder was created in the server folder either");
	}

	@Test
	public void uploadThroughASymlinkedSubFolderIsRejectedAndWritesNothingOutside() throws Exception
	{
		Path outside = outside();
		directoryLink(serverFolder.toPath().resolve("link"), outside);
		JSFile upload = upload("doc.pdf", PDF);

		assertRejection(assertThrows(SecurityException.class, () -> provider.js_streamFilesToServer(upload, "/link/x.pdf", null)));
		assertRejection(assertThrows(SecurityException.class, () -> provider.js_streamFilesToServer(upload, "/link/sub/x.pdf", null)));
		assertRejection(assertThrows(SecurityException.class, () -> provider.js_streamFilesToServer(upload, "/link/marker.txt", null)));
		assertRejection(assertThrows(SecurityException.class, () -> provider.js_streamFilesToServer(upload, remoteTarget("link/x.pdf"), null)));
		assertOutsideUntouched(outside);
	}

	@Test
	public void uploadDotDotAfterAnOutsideLinkIsNormalizedAndWrittenInsideOnly() throws Exception
	{
		Path outside = outside();
		directoryLink(serverFolder.toPath().resolve("link"), outside);
		JSFile upload = upload("doc.pdf", PDF);

		// /link/../x.pdf: the OS would resolve it through the link (to the parent of the outside area), resolveInside returns the normalized
		// file (what is checked is what is used), so the file is written INSIDE the server folder as x.pdf
		provider.js_streamFilesToServer(upload, "/link/../x.pdf", null);

		assertArrayEquals(PDF, Files.readAllBytes(new File(serverFolder, "x.pdf").toPath()));
		assertOutsideUntouched(outside);
		assertFalse(tempDir.resolve("x.pdf").toFile().exists(), "nothing next to the server folder");
	}

	@Test
	public void uploadThroughASymlinkToAnotherInsideFolderIsAllowed() throws Exception
	{
		Files.createDirectories(serverFolder.toPath().resolve("real"));
		directoryLink(serverFolder.toPath().resolve("alias"), serverFolder.toPath().resolve("real"));

		provider.js_streamFilesToServer(upload("doc.pdf", PDF), "/alias/n.pdf", null);

		assertArrayEquals(PDF, Files.readAllBytes(new File(serverFolder, "real/n.pdf").toPath()));
	}

	@Test
	public void uploadWithDotDotThatStaysInsideIsAllowed() throws Exception
	{
		provider.js_streamFilesToServer(upload("doc.pdf", PDF), "/a/../b.pdf", null);

		assertArrayEquals(PDF, Files.readAllBytes(new File(serverFolder, "b.pdf").toPath()));
	}

	@Test
	public void convertToRemoteJSFileRejectsEscapingPaths() throws Exception
	{
		Path outside = outside();

		assertRejection(assertThrows(SecurityException.class, () -> provider.js_convertToRemoteJSFile("/../outsidearea/marker.txt")));
		assertRejection(assertThrows(SecurityException.class, () -> provider.js_convertToRemoteJSFile("/a/../../x")));
		assertOutsideUntouched(outside);
	}

	@Test
	public void convertToRemoteJSFileRejectsPathsThroughAnOutsideSymlink() throws Exception
	{
		Path outside = outside();
		directoryLink(serverFolder.toPath().resolve("link"), outside);

		assertRejection(assertThrows(SecurityException.class, () -> provider.js_convertToRemoteJSFile("/link/x")));
		assertRejection(assertThrows(SecurityException.class, () -> provider.js_convertToRemoteJSFile("/link")));
		assertRejection(assertThrows(SecurityException.class, () -> provider.js_convertToRemoteJSFile("/link/marker.txt")));
		assertOutsideUntouched(outside);
	}

	@Test
	public void convertToRemoteJSFileKeepsWorkingForLegitimatePaths() throws Exception
	{
		Files.createDirectories(serverFolder.toPath().resolve("a/b"));
		Files.createDirectories(serverFolder.toPath().resolve("real"));
		directoryLink(serverFolder.toPath().resolve("alias"), serverFolder.toPath().resolve("real"));

		assertEquals("/doc.pdf", provider.js_convertToRemoteJSFile("/doc.pdf").js_getAbsolutePath());
		assertEquals("/a/b/c.txt", provider.js_convertToRemoteJSFile("/a/b/c.txt").js_getAbsolutePath());
		assertEquals("/b.txt", provider.js_convertToRemoteJSFile("/a/../b.txt").js_getAbsolutePath());
		assertEquals("/alias/n.txt", provider.js_convertToRemoteJSFile("/alias/n.txt").js_getAbsolutePath());
	}

	@Test
	public void getRemoteFolderContentsRejectsEscapingFolders() throws Exception
	{
		Path outside = outside();

		assertRejection(assertThrows(SecurityException.class, () -> provider.js_getRemoteFolderContents("/../outsidearea")));
		assertRejection(assertThrows(SecurityException.class, () -> provider.js_getRemoteFolderContents("/a/../..")));
		assertOutsideUntouched(outside);
	}

	@Test
	public void getRemoteFolderContentsRejectsAnOutsideSymlinkedFolder() throws Exception
	{
		Path outside = outside();
		directoryLink(serverFolder.toPath().resolve("link"), outside);

		assertRejection(assertThrows(SecurityException.class, () -> provider.js_getRemoteFolderContents("/link")));
		assertRejection(assertThrows(SecurityException.class, () -> provider.js_getRemoteFolderContents(remoteJS("link"))));
		assertOutsideUntouched(outside);
	}

	@Test
	public void getRemoteFolderContentsOfAnInsideFolderStillListsIt() throws Exception
	{
		write("server/sub/one.txt", new byte[] { 1 });
		write("server/sub/two.txt", new byte[] { 2 });

		JSFile[] files = provider.js_getRemoteFolderContents("/sub");

		assertEquals(2, files.length);
		assertEquals(2, provider.js_getRemoteFolderContents("/x/../sub").length);
	}

	@Test
	public void streamFilesFromServerRejectsEscapingServerPathsAndLeavesTheLocalTargetAlone() throws Exception
	{
		Path outside = outside();
		JSFile local = new JSFile(tempDir.resolve("download.txt").toFile(), web);

		assertRejection(assertThrows(SecurityException.class, () -> provider.js_streamFilesFromServer(local, "/../outsidearea/marker.txt")));
		assertRejection(assertThrows(SecurityException.class, () -> provider.js_streamFilesFromServer(local, "/a/../../outsidearea/marker.txt")));
		assertFalse(tempDir.resolve("download.txt").toFile().exists(), "the local target is not created");
		assertOutsideUntouched(outside);
	}

	@Test
	public void streamFilesFromServerRejectsPathsThroughAnOutsideSymlink() throws Exception
	{
		Path outside = outside();
		directoryLink(serverFolder.toPath().resolve("link"), outside);
		JSFile local = new JSFile(tempDir.resolve("download.txt").toFile(), web);

		assertRejection(assertThrows(SecurityException.class, () -> provider.js_streamFilesFromServer(local, "/link/marker.txt")));
		assertRejection(assertThrows(SecurityException.class, () -> provider.js_streamFilesFromServer(local, remoteJS("link/marker.txt"))));
		assertFalse(tempDir.resolve("download.txt").toFile().exists(), "the local target is not created or truncated");
		assertOutsideUntouched(outside);
	}

	@Test
	public void deleteFolderOfARemoteFolderWithAnOutsideSymlinkedSubFolderIsRejected() throws Exception
	{
		Path outside = outside();
		// safe files named before and after the link: listFiles order is not guaranteed, so whichever comes first, nothing may be deleted
		// before the bad entry of the level is rejected
		String[] safe = { "dir/a-ok.txt", "dir/b-ok.txt", "dir/y-ok.txt", "dir/z-ok.txt" };
		for (String s : safe)
		{
			write("server/" + s, new byte[] { 1 });
		}
		directoryLink(serverFolder.toPath().resolve("dir/m-link"), outside);

		assertRejection(assertThrows(SecurityException.class, () -> provider.js_deleteFolder(remoteJS("dir"), false)));

		assertOutsideUntouched(outside);
		for (String s : safe)
		{
			assertTrue(new File(serverFolder, s).exists(), "all entries of the level are checked before anything is deleted: " + s);
		}
		assertTrue(isLink(serverFolder.toPath().resolve("dir/m-link")));
	}

	@Test
	public void deleteFolderOfARemoteFolderWithANestedOutsideLinkIsRejectedAndKeepsTheOutsideFile() throws Exception
	{
		Path outside = outside();
		String[] safe = { "dir/deeper/a-ok.txt", "dir/deeper/b-ok.txt", "dir/deeper/y-ok.txt", "dir/deeper/z-ok.txt" };
		for (String s : safe)
		{
			write("server/" + s, new byte[] { 1 });
		}
		directoryLink(serverFolder.toPath().resolve("dir/deeper/m-link"), outside);

		assertRejection(assertThrows(SecurityException.class, () -> provider.js_deleteFolder(remoteJS("dir"), false)));

		assertOutsideUntouched(outside);
		for (String s : safe)
		{
			assertTrue(new File(serverFolder, s).exists(), "nothing of the level with the bad entry is deleted: " + s);
		}
	}

	@Test
	public void deleteFolderOfARemoteFolderWithoutLinksDeletesEverything() throws Exception
	{
		write("server/dir/ok.txt", new byte[] { 1 });
		write("server/dir/deeper/ok2.txt", new byte[] { 2 });

		assertTrue(provider.js_deleteFolder(remoteJS("dir"), false));

		assertFalse(new File(serverFolder, "dir").exists());
	}

	@Test
	public void deleteFolderOfARemoteFolderWithAnInsideLinkAlsoEmptiesTheInsideTargetAndRemovesTheLink() throws Exception
	{
		// pre-existing, spec accepted behaviour (a link that points INSIDE cannot escape): deleteFolder follows the link (File.isDirectory follows it),
		// deletes what the target contains, then deletes the link itself; the target folder itself is not deleted
		Path outside = outside();
		write("server/real/keep.txt", new byte[] { 1 });
		write("server/dir/ok.txt", new byte[] { 1 });
		directoryLink(serverFolder.toPath().resolve("dir/alias"), serverFolder.toPath().resolve("real"));

		assertTrue(provider.js_deleteFolder(remoteJS("dir"), false));

		assertFalse(new File(serverFolder, "dir").exists(), "the folder and the link in it are gone");
		assertTrue(new File(serverFolder, "real").isDirectory(), "the target folder of the inside link is not deleted itself");
		assertFalse(new File(serverFolder, "real/keep.txt").exists(), "the content reached through the inside link is deleted (the link is followed)");
		assertOutsideUntouched(outside);
	}

	@Test
	public void deleteFileOfARemoteJSFileThroughAnOutsideLinkIsRejected() throws Exception
	{
		Path outside = outside();
		directoryLink(serverFolder.toPath().resolve("link"), outside);

		assertRejection(assertThrows(SecurityException.class, () -> provider.js_deleteFile(remoteJS("link/marker.txt"))));

		assertOutsideUntouched(outside);
	}

	@Test
	public void copyFolderOfARemoteFolderWithAnOutsideSymlinkedSubFolderIsRejected() throws Exception
	{
		Path outside = outside();
		write("server/dir/ok.txt", new byte[] { 1 });
		directoryLink(serverFolder.toPath().resolve("dir/link"), outside);

		assertRejection(assertThrows(SecurityException.class, () -> provider.js_copyFolder(remoteJS("dir"), remoteJS("copy"))));

		assertOutsideUntouched(outside);
		assertFalse(new File(serverFolder, "copy/link").exists(), "the outside content is not copied into the server folder");
		assertFalse(new File(serverFolder, "copy/link/marker.txt").exists(), "the outside content is not copied into the server folder");
	}

	@Test
	public void copyFolderChecksEveryElementOfARemoteSourceAtEveryLevel() throws Exception
	{
		// the top level folders pass the check, only the per element guard (source side) can see the link two levels down
		Path outside = outside();
		write("server/src/deeper/ok.txt", new byte[] { 1 });
		directoryLink(serverFolder.toPath().resolve("src/deeper/link"), outside);

		assertRejection(assertThrows(SecurityException.class, () -> provider.js_copyFolder(remoteJS("src"), remoteJS("copy"))));

		assertOutsideUntouched(outside);
		assertFalse(new File(serverFolder, "copy/deeper/link").exists());
		assertFalse(new File(serverFolder, "copy/deeper/link/marker.txt").exists());
	}

	@Test
	public void copyFolderChecksEveryElementOfARemoteDestination() throws Exception
	{
		// the destination guard: dest/sub is a link to the outside area, so copying src/sub into it must be rejected before anything is written
		Path outside = outside();
		write("server/src/sub/new.txt", new byte[] { 1 });
		write("server/dest/keep.txt", new byte[] { 1 });
		directoryLink(serverFolder.toPath().resolve("dest/sub"), outside);

		assertRejection(assertThrows(SecurityException.class, () -> provider.js_copyFolder(remoteJS("src"), remoteJS("dest"))));

		assertOutsideUntouched(outside);
		assertFalse(Files.exists(outside.resolve("new.txt")), "nothing is written through the destination link");
	}

	@Test
	public void copyFolderOfALocalSourceChecksEveryElementOfARemoteDestination() throws Exception
	{
		Path outside = outside();
		write("localsrc/sub/new.txt", new byte[] { 1 });
		write("server/dest/keep.txt", new byte[] { 1 });
		directoryLink(serverFolder.toPath().resolve("dest/sub"), outside);
		JSFile source = new JSFile(tempDir.resolve("localsrc").toFile(), web);

		assertRejection(assertThrows(SecurityException.class, () -> provider.js_copyFolder(source, remoteJS("dest"))));

		assertOutsideUntouched(outside);
	}

	@Test
	public void copyFolderToARemoteDestinationThroughAnOutsideLinkIsRejected() throws Exception
	{
		Path outside = outside();
		directoryLink(serverFolder.toPath().resolve("link"), outside);
		write("src/ok.txt", new byte[] { 1 });
		JSFile source = new JSFile(tempDir.resolve("src").toFile(), web);

		assertRejection(assertThrows(SecurityException.class, () -> provider.js_copyFolder(source, remoteJS("link/copy"))));

		assertOutsideUntouched(outside);
	}

	@Test
	public void copyFolderOfAnOutsideRemoteSourceIsRejected() throws Exception
	{
		Path outside = outside();
		directoryLink(serverFolder.toPath().resolve("link"), outside);
		JSFile destination = new JSFile(tempDir.resolve("copied").toFile(), web);

		assertRejection(assertThrows(SecurityException.class, () -> provider.js_copyFolder(remoteJS("link"), destination)));

		assertFalse(tempDir.resolve("copied").toFile().exists());
		assertOutsideUntouched(outside);
	}

	@Test
	public void copyFolderOfARemoteFolderWithoutLinksStillCopies() throws Exception
	{
		write("server/dir/ok.txt", new byte[] { 1 });
		write("server/dir/deeper/ok2.txt", new byte[] { 2 });

		assertTrue(provider.js_copyFolder(remoteJS("dir"), remoteJS("copy")));

		assertTrue(new File(serverFolder, "copy/ok.txt").isFile());
		assertTrue(new File(serverFolder, "copy/deeper/ok2.txt").isFile());
	}

	@Test
	public void getFolderContentsOfARemoteFolderLeavesOutEntriesThatPointOutside() throws Exception
	{
		Path outside = outside();
		write("server/dir/ok.txt", new byte[] { 1 });
		write("server/real/inside.txt", new byte[] { 1 });
		directoryLink(serverFolder.toPath().resolve("dir/outlink"), outside);
		directoryLink(serverFolder.toPath().resolve("dir/inlink"), serverFolder.toPath().resolve("real"));

		JSFile[] entries = provider.js_getFolderContents(remoteJS("dir"));

		java.util.List<String> names = new java.util.ArrayList<>();
		for (JSFile entry : entries)
		{
			names.add(entry.js_getName());
		}
		java.util.Collections.sort(names);
		assertEquals(java.util.List.of("inlink", "ok.txt"), names, "entries that point outside are not handed out, inside links are");
		assertOutsideUntouched(outside);
	}

	@Test
	public void getFolderContentsOfARemoteFolderLeavesOutAFileSymlinkThatPointsOutside() throws Exception
	{
		Path outside = outside();
		write("server/dir/ok.txt", new byte[] { 1 });
		symlink(serverFolder.toPath().resolve("dir/outfile"), outside.resolve("marker.txt"));

		JSFile[] entries = provider.js_getFolderContents(remoteJS("dir"));

		assertEquals(1, entries.length, "the file link to the outside is not handed out");
		assertEquals("ok.txt", entries[0].js_getName());
		assertOutsideUntouched(outside);
	}

	@Test
	public void readFileOfAnEntryThatIsAnOutsideSymlinkIsRejected() throws Exception
	{
		Path outside = outside();
		symlink(serverFolder.toPath().resolve("outfile"), outside.resolve("marker.txt"));

		assertRejection(assertThrows(SecurityException.class, () -> provider.js_readFile(remoteJS("outfile"), 3)));
		assertRejection(assertThrows(SecurityException.class, () -> provider.js_readFile(remoteJS("outfile"))));

		assertOutsideUntouched(outside);
	}

	// --- lexical '..' twins: a remote entry that was handed a '..' path (no link privilege needed) ---

	@Test
	public void deleteFileReadFileAndFolderContentsOfARemoteEntryReachedWithDotDotAreRejected() throws Exception
	{
		Path outside = outside();

		assertRejection(assertThrows(SecurityException.class, () -> provider.js_deleteFile(remoteJS("../outsidearea/marker.txt"))));
		assertRejection(assertThrows(SecurityException.class, () -> provider.js_deleteFolder(remoteJS("../outsidearea"), false)));
		assertRejection(assertThrows(SecurityException.class, () -> provider.js_readFile(remoteJS("../outsidearea/marker.txt"))));
		assertRejection(assertThrows(SecurityException.class, () -> provider.js_readFile(remoteJS("../outsidearea/marker.txt"), 3)));
		assertRejection(assertThrows(SecurityException.class, () -> provider.js_getFolderContents(remoteJS("../outsidearea"))));
		assertRejection(assertThrows(SecurityException.class, () -> provider.js_copyFolder(remoteJS("../outsidearea"), remoteJS("copy"))));
		assertRejection(assertThrows(SecurityException.class, () -> provider.js_copyFolder(remoteJS("a"), remoteJS("../outsidearea/copy"))));

		assertOutsideUntouched(outside);
		assertFalse(new File(serverFolder, "copy").exists());
	}

	@Test
	public void readFileOfAnEntryThatIsAnInsideSymlinkStillWorks() throws Exception
	{
		write("server/real.bin", FIVE);
		symlink(serverFolder.toPath().resolve("alias.bin"), serverFolder.toPath().resolve("real.bin"));

		assertArrayEquals(FIVE, provider.js_readFile(remoteJS("alias.bin")));
	}

	@Test
	public void readFileOfAnEntryThroughAnInsideDirectoryLinkStillWorks() throws Exception
	{
		write("server/real/file.txt", FIVE);
		directoryLink(serverFolder.toPath().resolve("link"), serverFolder.toPath().resolve("real"));

		assertArrayEquals(FIVE, provider.js_readFile(remoteJS("link/file.txt")));
		assertArrayEquals(java.util.Arrays.copyOf(FIVE, 3), provider.js_readFile(remoteJS("link/file.txt"), 3));
	}
}
