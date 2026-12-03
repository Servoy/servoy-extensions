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
package com.servoy.extensions.plugins.images;

import java.io.File;

import javax.imageio.ImageIO;

import com.servoy.extensions.plugins.file.JSFile;
import com.servoy.j2db.documentation.ServoyDocumented;
import com.servoy.j2db.scripting.IReturnedTypesProvider;
import com.servoy.j2db.scripting.IScriptable;

/**
 * <p>The <code>images</code> plugin enables manipulation of image resources in Servoy scripting.
 * It provides functionality to retrieve image objects from various sources like files, byte arrays,
 * These image objects can then be processed further, such as
 * resizing or retrieving metadata like dimensions and content types.</p>
 *
 * @author jcompagner
 */
@ServoyDocumented(publicName = ImagePlugin.PLUGIN_NAME, scriptingName = "plugins." + ImagePlugin.PLUGIN_NAME)
public class ImageProvider implements IScriptable, IReturnedTypesProvider
{
	private final ImagePlugin plugin;

	public ImageProvider(ImagePlugin plugin)
	{
		this.plugin = plugin;
		ClassLoader cl = Thread.currentThread().getContextClassLoader();
		try
		{
			Thread.currentThread().setContextClassLoader(getClass().getClassLoader());
			ImageIO.scanForPlugins();
		}
		finally
		{
			Thread.currentThread().setContextClassLoader(cl);
		}
	}

	public ImageProvider()
	{
		this.plugin = null;
	}

	public Class< ? >[] getAllReturnedTypes()
	{
		return new Class[] { JSImage.class };
	}


	/**
	 * Get a javascript image/resource object for the given file/bytearray/bean/applet/form_element.
	 *
	 * @sample
	 * var image = plugins.images.getImage(byteArray_or_File);
	 * var height = image.getHeight();
	 * var contentType = image.getContentType();
	 * var scaled_image = image.resize(30, 30);
	 *
	 * @param object file/byte_array
	 *
	 * @return a JSImage object for the given file, byte array.
	 */
	public JSImage js_getImage(Object object)
	{
		if (object instanceof JSFile)
		{
			object = ((JSFile)object).getFile();
		}
		else if (object instanceof String)
		{
			object = new File((String)object);
		}

		if (object instanceof File)
		{
			File file = (File)object;
			if (file.exists() && file.canRead() && file.length() > 0)
			{
				return new JSImage(file);
			}
		}


		if (object instanceof byte[])
		{
			return new JSImage((byte[])object);
		}

		plugin.getClientPluginAccess().reportWarningInStatus("could not generate a JSImage of input: " + object);
		return new JSImage();
	}
}
