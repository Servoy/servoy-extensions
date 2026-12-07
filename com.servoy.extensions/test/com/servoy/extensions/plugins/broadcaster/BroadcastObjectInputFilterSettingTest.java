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
package com.servoy.extensions.plugins.broadcaster;

import static com.servoy.extensions.plugins.broadcaster.BroadcastFilterTestSupport.deserialize;
import static com.servoy.extensions.plugins.broadcaster.BroadcastFilterTestSupport.serialize;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.InvalidClassException;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import com.servoy.extensions.plugins.broadcaster.BroadcastFilterTestSupport.ExtraType;
import com.servoy.extensions.plugins.broadcaster.BroadcastFilterTestSupport.Outer;

/**
 * SVY-21887, spec 3.7 C: the escape-hatch setting amqpbroadcaster.deserializationfilter.extraallowed. Exact binary class
 * names only, no wildcards, can only add.
 */
@SuppressWarnings("nls")
public class BroadcastObjectInputFilterSettingTest
{
	private static final String EXTRA = ExtraType.class.getName();

	private static Set<String> parse(String setting, List<String> ignored)
	{
		return BroadcastObjectInputFilter.parseExtraAllowed(setting, ignored);
	}

	@Test
	public void anExactNameAllowsTheClassThatIsRejectedWithoutTheSetting() throws Exception
	{
		byte[] body = serialize(new ExtraType("v"));

		assertThrows(InvalidClassException.class, () -> deserialize(body));
		assertThrows(InvalidClassException.class, () -> deserialize(body, new ArrayList<>()));
		assertEquals(new ExtraType("v"), deserialize(body, parse(EXTRA, null)));
	}

	@Test
	public void anExtraClassAlsoWorksNestedInAValidNotifyData() throws Exception
	{
		byte[] body = serialize(new NotifyData("other", "crm", "orders", null, 2, new Object[] { new ExtraType("v") }, null));

		assertThrows(InvalidClassException.class, () -> deserialize(body));
		NotifyData read = (NotifyData)deserialize(body, parse(EXTRA, null));
		assertEquals(new ExtraType("v"), read.insertColumnData[0]);
	}

	@Test
	public void anArrayOfAnExtraClassIsAllowed() throws Exception
	{
		byte[] body = serialize(new ExtraType[][] { { new ExtraType("a") }, { new ExtraType("b"), null } });

		assertThrows(InvalidClassException.class, () -> deserialize(body));
		ExtraType[][] read = (ExtraType[][])deserialize(body, parse(EXTRA, null));
		assertEquals(new ExtraType("b"), read[1][0]);
	}

	@Test
	public void aNestedClassMustBeListedOnItsOwn() throws Exception
	{
		byte[] body = serialize(new Outer.Inner("v"));
		assertEquals(Outer.class.getName() + "$Inner", Outer.Inner.class.getName());

		// listing Outer does not allow Outer$Inner
		assertThrows(InvalidClassException.class, () -> deserialize(body, parse(Outer.class.getName(), null)));
		// listing Outer$Inner does
		assertEquals(Outer.Inner.class, deserialize(body, parse(Outer.Inner.class.getName(), null)).getClass());
	}

	@Test
	public void aListedNameAllowsOnlyThatClassNotItsNeighbours() throws Exception
	{
		byte[] body = serialize(new Outer.Inner("v"));

		assertThrows(InvalidClassException.class, () -> deserialize(body, parse(EXTRA, null)));
	}

	@Test
	public void whitespaceAndEmptyEntriesAreTolerated()
	{
		List<String> ignored = new ArrayList<>();

		Set<String> result = parse("  com.acme.Foo ,, \t com.acme.Foo$Bar\n, ,", ignored);

		assertEquals(new LinkedHashSet<>(List.of("com.acme.Foo", "com.acme.Foo$Bar")), result);
		assertTrue(ignored.isEmpty());
	}

	@ParameterizedTest
	@ValueSource(strings = { "com.acme.*", "com.acme.**", "*", "**", "com.*.Foo", "com.acme.Foo*", " com.acme.* " })
	public void everyEntryWithAStarIsIgnoredAndReported(String entry)
	{
		List<String> ignored = new ArrayList<>();

		Set<String> result = parse(entry, ignored);

		assertTrue(result.isEmpty(), "result: " + result);
		assertEquals(List.of(entry.trim()), ignored);
	}

	@Test
	public void validEntriesSurviveNextToWildcardEntries()
	{
		List<String> ignored = new ArrayList<>();

		Set<String> result = parse("com.acme.Good, com.acme.*, *, com.acme.Other", ignored);

		assertEquals(new LinkedHashSet<>(List.of("com.acme.Good", "com.acme.Other")), result);
		assertEquals(List.of("com.acme.*", "*"), ignored);
	}

	@Test
	public void aPackageWildcardEntryDoesNotAllowAClassInThatPackage() throws Exception
	{
		String packageWildcard = ExtraType.class.getPackageName() + ".*";
		byte[] body = serialize(new ExtraType("v"));
		List<String> ignored = new ArrayList<>();

		Set<String> extra = parse(packageWildcard, ignored);

		assertEquals(List.of(packageWildcard), ignored);
		assertThrows(InvalidClassException.class, () -> deserialize(body, extra));
		assertThrows(InvalidClassException.class, () -> deserialize(body, parse(ExtraType.class.getPackageName() + ".**", null)));
		assertThrows(InvalidClassException.class, () -> deserialize(body, parse("*", null)));
	}

	@Test
	public void extrasCanOnlyAddAndNeverRemoveBuiltInEntries() throws Exception
	{
		Set<String> extra = parse(EXTRA + ", com.acme.Foo", null);
		BroadcastObjectInputFilter filter = new BroadcastObjectInputFilter(1000, extra);

		for (String builtIn : BroadcastObjectInputFilter.BUILT_IN_ALLOWED)
		{
			assertTrue(filter.isAllowed(builtIn), builtIn);
		}
		assertTrue(filter.isAllowed("com.acme.Foo"));
		assertFalse(filter.isAllowed("com.acme.Foo$Bar"));
		assertFalse(filter.isAllowed("java.util.HashMap"));
		// a regular message still passes with extras configured
		assertEquals("hello", ((BroadcastMessage)deserialize(serialize(new BroadcastMessage("o", "hello", "n", "c")), extra)).getMessage());
	}

	@ParameterizedTest
	@NullAndEmptySource
	@ValueSource(strings = { " ", ",", " , ,, " })
	public void aNullOrEmptySettingYieldsAnEmptySet(String setting)
	{
		List<String> ignored = new ArrayList<>();

		assertTrue(parse(setting, ignored).isEmpty());
		assertTrue(ignored.isEmpty());
		assertTrue(BroadcastObjectInputFilter.parseExtraAllowed(setting).isEmpty());
	}

	@Test
	public void theSingleArgumentParserDropsWildcardsToo()
	{
		assertEquals(Set.of("a.B"), BroadcastObjectInputFilter.parseExtraAllowed("a.B, a.*"));
	}
}
