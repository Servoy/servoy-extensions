package com.servoy.extensions.plugins.http;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.zip.GZIPOutputStream;

import org.apache.hc.core5.concurrent.FutureCallback;
import org.apache.hc.core5.http.EntityDetails;
import org.junit.jupiter.api.Test;

import com.servoy.j2db.util.Pair;

/**
 * The decompressed size limit of {@link FileOrBinAsyncEntityConsumer}: a small gzip body that expands past the limit is a failure of the
 * request, a body within the limit is delivered unchanged.
 */
public class FileOrBinAsyncEntityConsumerTest
{
	private static byte[] gzip(byte[] data) throws IOException
	{
		ByteArrayOutputStream bytes = new ByteArrayOutputStream();
		try (GZIPOutputStream zip = new GZIPOutputStream(bytes))
		{
			zip.write(data);
		}
		return bytes.toByteArray();
	}

	@SuppressWarnings("unchecked")
	private static FileOrBinAsyncEntityConsumer start(long limit, String encoding) throws Exception
	{
		FileOrBinAsyncEntityConsumer consumer = new FileOrBinAsyncEntityConsumer(limit);
		EntityDetails details = mock(EntityDetails.class);
		when(details.getContentEncoding()).thenReturn(encoding);
		consumer.streamStart(details, mock(FutureCallback.class));
		return consumer;
	}

	@Test
	public void aGzipBodyWithinTheLimitIsDeliveredUnchanged() throws Exception
	{
		byte[] plain = "hello compressed world".getBytes(StandardCharsets.UTF_8);
		FileOrBinAsyncEntityConsumer consumer = start(1024, "gzip");

		consumer.data(ByteBuffer.wrap(gzip(plain)), true);
		consumer.completed();

		Pair<byte[], java.io.File> content = consumer.getContent();
		assertNotNull(content);
		assertArrayEquals(plain, content.getLeft());
	}

	@Test
	public void aGzipBodyThatExpandsPastTheLimitFailsTheRequest() throws Exception
	{
		// 2 MB of zeros is a few kb compressed: the classic decompression bomb shape
		byte[] bomb = gzip(new byte[2 * 1024 * 1024]);
		FileOrBinAsyncEntityConsumer consumer = start(1024 * 1024, "gzip");

		assertThrows(IOException.class, () -> consumer.data(ByteBuffer.wrap(bomb), true));
	}

	@Test
	public void aLimitOfZeroMeansNoLimit() throws Exception
	{
		byte[] plain = new byte[200 * 1024];
		FileOrBinAsyncEntityConsumer consumer = start(0, "gzip");

		consumer.data(ByteBuffer.wrap(gzip(plain)), true);
		consumer.completed();

		// bigger than the 50kb in-memory threshold, so the content is in a file
		assertNotNull(consumer.getContent().getRight());
		consumer.getContent().getRight().delete();
	}

	@Test
	public void aBodyWithoutCompressionIsNotLimited() throws Exception
	{
		byte[] plain = new byte[4096];
		FileOrBinAsyncEntityConsumer consumer = start(10, null);

		consumer.data(ByteBuffer.wrap(plain), true);
		consumer.completed();

		assertArrayEquals(plain, consumer.getContent().getLeft());
	}
}
