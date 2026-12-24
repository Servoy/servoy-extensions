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
package com.servoy.extensions.plugins.udp;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.net.DatagramPacket;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Reading and writing the binary content of a UDP packet. Pure in memory.
 */
public class JSPacketTest
{
	/** A packet as the socket delivers it: the sender address has no host name. */
	private static JSPacket received(byte[] data)
	{
		try
		{
			return new JSPacket(new DatagramPacket(data, data.length, InetAddress.getByAddress(new byte[] { 127, 0, 0, 1 }), 4321));
		}
		catch (java.net.UnknownHostException e)
		{
			throw new IllegalStateException(e);
		}
	}

	@Test
	public void numbersAreWrittenBigEndianAndReadBack()
	{
		JSPacket packet = new JSPacket();
		packet.js_writeByte(0xAB);
		packet.js_writeShort(0x1234);
		packet.js_writeInt(-2);

		assertEquals(7, packet.js_getLength());
		assertEquals(7, packet.js_getIndex());
		assertArrayEquals(new byte[] { (byte)0xAB, 0x12, 0x34, (byte)0xFF, (byte)0xFF, (byte)0xFF, (byte)0xFE }, packet.js_getByteArray());

		JSPacket read = received(packet.js_getByteArray());
		assertEquals(0xAB, read.js_readByte());
		assertEquals(0x1234, read.js_readShort());
		assertEquals(-2, read.js_readInt());
	}

	@Test
	public void bytesAreAppendedAtTheIndex()
	{
		JSPacket packet = new JSPacket();
		packet.js_writeBytes(new byte[] { 1, 2, 3 });
		packet.js_setIndex(1);
		packet.js_writeBytes(new byte[] { 9 });

		// overwriting does not change the length
		assertArrayEquals(new byte[] { 1, 9, 3 }, packet.js_getByteArray());
		assertEquals(2, packet.js_getIndex());
	}

	@Test
	public void tooManyOrNoBytesAreIgnored()
	{
		JSPacket packet = new JSPacket();

		packet.js_writeBytes(null);
		packet.js_writeBytes(new byte[JSPacket.MAX_PACKET_LENGTH + 1]);

		assertEquals(0, packet.js_getLength());
	}

	@Test
	public void theIndexCanOnlyBeSetInsideTheWrittenData()
	{
		JSPacket packet = new JSPacket();
		packet.js_writeInt(1);

		packet.js_setIndex(2);
		assertEquals(2, packet.js_getIndex());
		packet.js_setIndex(10);
		assertEquals(2, packet.js_getIndex());
	}

	@Test
	public void theSentPacketEndsAtTheIndex()
	{
		JSPacket packet = new JSPacket();
		packet.js_writeInt(1);
		packet.js_writeInt(2);
		packet.js_setIndex(4);

		assertEquals(4, packet.getRealPacket().getLength());
	}

	@Test
	public void asciiAndTwoByteStringsRoundTrip()
	{
		JSPacket packet = new JSPacket();
		packet.js_writeUTF("hello");
		packet.js_writeUTF("caf\u00e9");

		JSPacket read = received(packet.js_getByteArray());
		assertEquals("hello", read.js_readUTF());
		assertEquals("caf\u00e9", read.js_readUTF());
		assertEquals(packet.js_getLength(), read.js_getIndex());
	}

	@Test
	public void writeUTFWritesTheLengthOnFourBytes()
	{
		JSPacket packet = new JSPacket();

		int written = packet.js_writeUTF("abc");

		assertArrayEquals(new byte[] { 0, 0, 0, 3, 'a', 'b', 'c' }, packet.js_getByteArray());
		// the return is the number of bytes written: the 4 byte length prefix plus the string bytes
		assertEquals(7, written);
		assertEquals(7, packet.js_getIndex());
	}

	@Test
	public void writeUTFReturnsTheUtf8LengthPlusFour()
	{
		JSPacket packet = new JSPacket();

		int written = packet.js_writeUTF("a\u20ac\u00e9");

		// 1 + 3 + 2 utf8 bytes
		assertEquals(10, written);
		assertEquals(10, packet.js_getLength());
		assertArrayEquals(new byte[] { 0, 0, 0, 6, 'a', (byte)0xE2, (byte)0x82, (byte)0xAC, (byte)0xC3, (byte)0xA9 }, packet.js_getByteArray());
	}

	@Test
	public void threeByteCharactersRoundTrip()
	{
		JSPacket packet = new JSPacket();
		packet.js_writeUTF("\u20ac");

		JSPacket read = received(packet.js_getByteArray());

		assertEquals("\u20ac", read.js_readUTF());
		assertEquals(packet.js_getLength(), read.js_getIndex());
	}

	@Test
	public void mixedOneTwoAndThreeByteCharactersRoundTrip()
	{
		JSPacket packet = new JSPacket();
		packet.js_writeUTF("a\u20ac\u00e9");
		packet.js_writeUTF("\u4e2d\u6587");
		packet.js_writeUTF("x");

		JSPacket read = received(packet.js_getByteArray());
		assertEquals("a\u20ac\u00e9", read.js_readUTF());
		assertEquals("\u4e2d\u6587", read.js_readUTF());
		assertEquals("x", read.js_readUTF());
		assertEquals(packet.js_getLength(), read.js_getIndex());
	}

	@Test
	public void aStringThatDoesNotFitIsNotWritten()
	{
		JSPacket packet = new JSPacket();
		packet.js_writeBytes(new byte[JSPacket.MAX_PACKET_LENGTH - 2]);

		assertEquals(0, packet.js_writeUTF("abc"));
		assertEquals(JSPacket.MAX_PACKET_LENGTH - 2, packet.js_getLength());
		assertEquals(JSPacket.MAX_PACKET_LENGTH - 2, packet.js_getIndex());
	}

	@Test
	public void theLengthPrefixMustFitToo()
	{
		// 3 string bytes fit in the 6 remaining bytes, but not together with the 4 byte prefix
		JSPacket packet = new JSPacket();
		packet.js_writeBytes(new byte[JSPacket.MAX_PACKET_LENGTH - 6]);

		assertEquals(0, packet.js_writeUTF("abc"));
		assertEquals(JSPacket.MAX_PACKET_LENGTH - 6, packet.js_getLength());
		assertEquals(JSPacket.MAX_PACKET_LENGTH - 6, packet.js_getIndex());
	}

	@Test
	public void aStringThatExactlyFitsIsWritten()
	{
		JSPacket packet = new JSPacket();
		packet.js_writeBytes(new byte[JSPacket.MAX_PACKET_LENGTH - 7]);

		assertEquals(7, packet.js_writeUTF("abc"));
		assertEquals(JSPacket.MAX_PACKET_LENGTH, packet.js_getLength());
		// one byte more does not fit any more
		assertEquals(0, packet.js_writeUTF(""));
	}

	@Test
	public void aStringOfAGivenLength()
	{
		JSPacket read = received("abcdef".getBytes(StandardCharsets.US_ASCII));

		assertEquals("abc", read.js_readUTF(3));
		assertEquals("def", read.js_readUTF(3));
		// nothing left
		assertNull(read.js_readUTF(1));
	}

	@Test
	public void twoByteCharactersOfAGivenLength()
	{
		JSPacket read = received("\u00e9t\u00e9".getBytes(StandardCharsets.UTF_8));

		assertEquals("\u00e9t\u00e9", read.js_readUTF(5));
	}

	@Test
	public void malformedInputIsNull()
	{
		assertNull(received(new byte[] { (byte)0x80, 'a' }).js_readUTF(2));
		assertNull(received(new byte[] { (byte)0xC3, 'a' }).js_readUTF(2));
		assertNull(received(new byte[] { 'a', (byte)0xC3 }).js_readUTF(2));
		assertNull(received(new byte[] { 0, 0, 0, 0 }).js_readUTF());
	}

	@Test
	public void hostAndPortOfAReceivedPacket()
	{
		JSPacket read = received(new byte[] { 1 });

		assertEquals("127.0.0.1", read.js_getHost());
		assertEquals(4321, read.js_getPort());
		assertEquals(1, read.js_getLength());
	}

	@Test
	public void anAddressWithAHostNameGivesTheLiteralIp() throws Exception
	{
		JSPacket named = new JSPacket(new DatagramPacket(new byte[1], 1, InetAddress.getByAddress("myhost", new byte[] { 127, 0, 0, 1 }), 1));
		JSPacket loopback = new JSPacket(new DatagramPacket(new byte[1], 1, InetAddress.getLoopbackAddress(), 1));

		assertEquals("127.0.0.1", named.js_getHost());
		assertEquals("127.0.0.1", loopback.js_getHost());
	}

	@Test
	public void aNewPacketHasNoHost()
	{
		JSPacket packet = new JSPacket();

		assertEquals(0, packet.js_getPort());
		assertNull(packet.js_getHost());
	}

	@Test
	public void aHugeLengthPrefixReturnsNull()
	{
		// prefix 0x7FFFFFFD: index (4) + utflen wrapped to a negative number and passed the old check
		JSPacket read = received(new byte[] { 0x7F, (byte)0xFF, (byte)0xFF, (byte)0xFD, 1, 2, 3, 4 });

		assertNull(read.js_readUTF());
		// only the 4 byte prefix is consumed
		assertEquals(4, read.js_getIndex());
	}

	@Test
	public void aHugeGivenLengthAfterTheIndexMovedReturnsNull()
	{
		JSPacket read = received(new byte[] { 1, 2, 3, 4, 5, 6, 7, 8 });
		read.js_setIndex(4);

		assertNull(read.js_readUTF(Integer.MAX_VALUE - 2));
		assertEquals(4, read.js_getIndex());
	}

	@ParameterizedTest
	@ValueSource(ints = { Integer.MAX_VALUE, 0x7FFFFFF0, Integer.MAX_VALUE - 3, Integer.MAX_VALUE - 4, Integer.MIN_VALUE, -1, 0 })
	public void otherWrappingOrInvalidLengthsReturnNull(int utflen)
	{
		JSPacket read = received(new byte[] { 1, 2, 3, 4, 5, 6, 7, 8 });
		read.js_setIndex(4);

		assertNull(read.js_readUTF(utflen));
		assertEquals(4, read.js_getIndex());
	}

	@Test
	public void aLengthExactlyTheRemainingBytesIsRead()
	{
		JSPacket read = received("abcdef".getBytes(StandardCharsets.US_ASCII));
		read.js_setIndex(2);

		assertEquals("cdef", read.js_readUTF(4));
		assertEquals(6, read.js_getIndex());
	}

	@Test
	public void aLengthOneMoreThanTheRemainingBytesIsRejected()
	{
		JSPacket read = received("abcdef".getBytes(StandardCharsets.US_ASCII));
		read.js_setIndex(2);

		assertNull(read.js_readUTF(5));
		assertEquals(2, read.js_getIndex());
	}

	@Test
	public void aLengthWithIndexBeyondTheLengthIsRejected() throws Exception
	{
		DatagramPacket dp = new DatagramPacket(new byte[] { 1, 2, 3, 4, 5, 6, 7, 8 }, 8, InetAddress.getByAddress(new byte[] { 127, 0, 0, 1 }), 4321);
		JSPacket read = new JSPacket(dp);
		read.js_setIndex(6);
		// the datagram is now shorter than the index (the buffer is not)
		dp.setLength(4);

		assertNull(read.js_readUTF(1));
		assertEquals(6, read.js_getIndex());
	}

	@Test
	public void aNegativeIndexIsIgnoredBySetIndex()
	{
		JSPacket fresh = new JSPacket();
		fresh.js_setIndex(-1);
		assertEquals(0, fresh.js_getIndex());

		JSPacket read = received("abcdef".getBytes(StandardCharsets.US_ASCII));
		read.js_setIndex(2);
		read.js_setIndex(-1);
		assertEquals(2, read.js_getIndex());
		read.js_setIndex(-5);
		assertEquals(2, read.js_getIndex());

		// reading still works from the unchanged index
		assertEquals("cd", read.js_readUTF(2));

		read.js_setIndex(0);
		assertEquals(0, read.js_getIndex());
	}

	@Test
	public void aThreeByteStringOfAGivenLengthAfterTheIndexMovedIsRead()
	{
		JSPacket read = received("a\u20ac\u00e9".getBytes(StandardCharsets.UTF_8));
		read.js_setIndex(1);

		assertEquals("\u20ac\u00e9", read.js_readUTF(5));
		assertEquals(6, read.js_getIndex());
	}

	@Test
	public void aTruncatedThreeByteCharacterAtTheEndIsNull()
	{
		assertNull(received(new byte[] { (byte)0xE2, (byte)0x82 }).js_readUTF(2));

		JSPacket read = received(new byte[] { 'x', (byte)0xE2, (byte)0x82 });
		read.js_setIndex(1);
		assertNull(read.js_readUTF(2));
		assertEquals(1, read.js_getIndex());
	}
}

