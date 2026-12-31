/*
 This file belongs to the Servoy development and deployment environment, Copyright (C) 1997-2026 Servoy BV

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

package com.servoy.extensions.plugins.http;

import java.io.ObjectInputFilter;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

/**
 * Deserialization filter for the servoy.ks file of {@link AllowedCertTrustStrategy}: only the classes of a serialized
 * {@link CertificatesHolder} are allowed, by exact binary name (no wildcards, no packages). Arrays are judged by their innermost
 * component type. Everything else is REJECTED, the filter never answers UNDECIDED.
 * <p>
 * The allow list is the set of classes a real round trip of a CertificatesHolder with X509Certificate chains hands to the filter
 * (the X509Certificate instances are written as Certificate$CertificateRep; sun.security.x509.X509CertImpl is the readResolve result,
 * which newer JDKs also pass through the filter; Object[] is checked by ArrayList.readObject). Strings are not passed to a filter.
 * <p>
 * The limits are fixed caps, derived from the length of the file that is read: a stream can't legitimately hold more bytes, references or
 * array elements than the file has bytes.
 */
final class CertificatesObjectInputFilter implements ObjectInputFilter
{
	/** Files bigger than this are not read at all. */
	static final long MAX_FILE_LENGTH = 10L * 1024 * 1024;

	/** A holder is at depth 1, its list 2, a chain array 3, a CertificateRep 4 and its byte[] 5. */
	static final long MAX_DEPTH = 10;

	/** Exact binary names of the (non-array) classes in the stream. */
	static final Set<String> ALLOWED_CLASSES = Collections.unmodifiableSet(new HashSet<String>(Arrays.asList( //
		"com.servoy.extensions.plugins.http.CertificatesHolder", //
		"java.util.ArrayList", //
		"java.security.cert.Certificate$CertificateRep", // how an X509Certificate is written (writeReplace)
		"sun.security.x509.X509CertImpl" // readResolve result of CertificateRep
	)));

	/** Exact binary names of the innermost component types of the arrays in the stream. */
	static final Set<String> ALLOWED_ARRAY_COMPONENTS = Collections.unmodifiableSet(new HashSet<String>(Arrays.asList( //
		"byte", // the encoded certificate, byte[]
		"java.security.cert.X509Certificate", // a chain, X509Certificate[]
		"java.lang.Object" // the backing array that ArrayList.readObject checks, Object[]
	)));

	private final long maxBytes;

	/**
	 * @param fileLength the length of the file that is read, the caps of the stream bytes, references and array lengths
	 */
	CertificatesObjectInputFilter(long fileLength)
	{
		this.maxBytes = Math.max(0, Math.min(fileLength, MAX_FILE_LENGTH));
	}

	@Override
	public Status checkInput(FilterInfo filterInfo)
	{
		if (filterInfo == null) return Status.REJECTED;
		if (filterInfo.depth() > MAX_DEPTH) return Status.REJECTED;
		if (filterInfo.references() > maxBytes) return Status.REJECTED;
		if (filterInfo.streamBytes() > maxBytes) return Status.REJECTED;
		if (filterInfo.arrayLength() > maxBytes) return Status.REJECTED;

		Class< ? > serialClass = filterInfo.serialClass();
		// null class: only a limit check (back reference, block data), the limits above passed
		if (serialClass == null) return Status.ALLOWED;

		if (!serialClass.isArray()) return ALLOWED_CLASSES.contains(serialClass.getName()) ? Status.ALLOWED : Status.REJECTED;
		Class< ? > component = serialClass;
		while (component.isArray())
		{
			component = component.getComponentType();
		}
		return ALLOWED_ARRAY_COMPONENTS.contains(component.getName()) ? Status.ALLOWED : Status.REJECTED;
	}
}
