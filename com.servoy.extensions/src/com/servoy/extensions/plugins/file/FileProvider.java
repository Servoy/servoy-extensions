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

import java.awt.Desktop;
import java.io.BufferedOutputStream;
import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileFilter;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.net.URI;
import java.net.URL;
import java.nio.channels.FileChannel;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.Timer;
import java.util.UUID;

import org.apache.commons.io.ByteOrderMark;
import org.apache.commons.io.FileUtils;
import org.apache.commons.io.input.BOMInputStream;
import org.mozilla.javascript.Function;
import org.mozilla.javascript.NativeArray;
import org.mozilla.javascript.annotations.JSFunction;

import com.servoy.base.scripting.annotations.ServoyClientSupport;
import com.servoy.j2db.documentation.ServoyDocumented;
import com.servoy.j2db.plugins.IAllWebClientPluginAccess;
import com.servoy.j2db.plugins.IClientPluginAccess;
import com.servoy.j2db.plugins.IFile;
import com.servoy.j2db.plugins.IMediaUploadCallback;
import com.servoy.j2db.plugins.IUploadData;
import com.servoy.j2db.scripting.FunctionDefinition;
import com.servoy.j2db.scripting.IReturnedTypesProvider;
import com.servoy.j2db.scripting.IScriptable;
import com.servoy.j2db.util.Debug;
import com.servoy.j2db.util.MimeTypes;
import com.servoy.j2db.util.Settings;
import com.servoy.j2db.util.Utils;

/**
 * <p>The file management plugin offers a comprehensive toolkit for managing files and
 * folders both locally and remotely. It supports operations such as creating, reading,
 * modifying, and deleting files while accommodating various formats, including text, binary,
 * and XML. Advanced features like encoding, content streaming, and size management are also
 * integrated to enhance file interactions on both the client and server sides.</p>
 *
 * <p>Users can perform essential tasks such as <code>appendToTXTFile</code>, <code>writeFile</code>,
 * and <code>writeXMLFile</code>, which allow appending, creating, or modifying files efficiently.
 * The plugin also supports creating temporary files through <code>createTempFile</code> and
 * managing folder contents with <code>getFolderContents</code>. Folder operations include
 * recursive copying using <code>copyFolder</code> and deletion with <code>deleteFolder</code>,
 * all while providing detailed file attributes such as modification dates via
 * <code>getModificationDate</code> and sizes with <code>getFileSize</code>. Flexible filtering
 * options enable targeted retrieval of folder contents, enhancing workflow precision.</p>
 *
 * <p>For interactive use, the plugin facilitates file selection dialogs through
 * <code>showFileOpenDialog</code>, supporting multiselect and file type filters, with
 * customizable callback functionality. Large files can be streamed directly to the browser
 * using <code>streamFile</code> without consuming excessive memory, ensuring optimal performance
 * for downloads or inline viewing. Temporary file handling via <code>trackFileForDeletion</code>
 * automates cleanup processes upon solution closure, contributing to resource efficiency.</p>
 *
 * @author jcompagner
 * @author Servoy Stuff
 */
@ServoyDocumented(publicName = FilePlugin.PLUGIN_NAME, scriptingName = "plugins." + FilePlugin.PLUGIN_NAME)
public class FileProvider implements IReturnedTypesProvider, IScriptable
{
	private final Set<UUID> streamedFiles = new HashSet<>();
	protected final FilePlugin plugin;
	private final Map<String, File> tempFiles = new HashMap<String, File>(); //check this map when saving (txt/binary) files
	private static final JSFile[] EMPTY = new JSFile[0];
	private final Timer timer;
	private final List<JSFile> trackedFiles = new ArrayList<JSFile>();

	/**
	 * Line Separator constant, used to append to Text file
	 * @since Servoy 5.2
	 */
	private static final String LF = System.getProperty("line.separator"); //$NON-NLS-1$

	/**
	 * Size of the buffer used to stream files to the server
	 * @since Servoy 5.2
	 */
	static final int CHUNK_BUFFER_SIZE = 64 * 1024;

	/**
	 * File selection modes for {@link IClientPluginAccess#showFileOpenDialog}, the values of the javax.swing.JFileChooser constants it expects.
	 */
	private static final int SELECTION_FILES_ONLY = 0;
	private static final int SELECTION_DIRECTORIES_ONLY = 1;
	private static final int SELECTION_FILES_AND_DIRECTORIES = 2;

	public FileProvider(FilePlugin plugin)
	{
		this.plugin = plugin;
		this.timer = new Timer();
	}

	// default constructor, used for documentation generation
	public FileProvider()
	{
		this.plugin = null;
		this.timer = null; // do not create a Timer here, it will not be cleaned up
	}


	/**
	 * Returns a JSFile instance that corresponds to the Desktop folder of the currently logged in user.
	 *
	 * @sample
	 * var d = plugins.file.getDesktopFolder();
	 * application.output('desktop folder is: ' + d.getAbsolutePath());
	 */
	@Deprecated
	public JSFile js_getDesktopFolder()
	{
		// <user.home>/Desktop of the process running the client (the server for web/NG/headless clients)
		File desktopDir = new File(System.getProperty("user.home"), "Desktop"); //$NON-NLS-1$ //$NON-NLS-2$
		if (desktopDir.isDirectory())
		{
			return new JSFile(desktopDir, plugin.getClientPluginAccess());
		}
		return null;
	}

	/**
	 * Returns a JSFile instance corresponding to the home folder of the logged in used.
	 *
	 * @sample
	 * var d = plugins.file.getHomeFolder();
	 * application.output('home folder: ' + d.getAbsolutePath());
	 *
	 * @return a JSFile instance representing the home folder of the currently logged-in user.
	 */
	public JSFile js_getHomeFolder()
	{
		return new JSFile(new File(System.getProperty("user.home")), plugin.getClientPluginAccess()); //$NON-NLS-1$
	}

	/**
	 * @deprecated Replaced by {@link #getHomeFolder()}.
	 */
	@Deprecated
	public JSFile js_getHomeDirectory()
	{
		return new JSFile(new File(System.getProperty("user.home")), plugin.getClientPluginAccess()); //$NON-NLS-1$
	}

	protected File getFileFromArg(Object f, boolean createFileInstance)
	{
		File file = null;
		if (f instanceof String)
		{
			file = tempFiles.get(f);
			if (file == null && createFileInstance) file = new File((String)f);
		}
		else if (f instanceof JSFile)
		{
			file = ((JSFile)f).getFile();
		}
		else if (f instanceof File)
		{
			file = (File)f;
		}
		return file;
	}

	/**
	 * Shows a file open dialog. Filters can be applied on what type of files can be selected. (Web Enabled, you must set the callback method for this to work)
	 *
	 * @sample
	 * // This selects only files ('1'), previous dir must be used ('null'), no multiselect ('false') and
	 * // the filter "JPG and GIF" should be used: ('new Array("JPG and GIF","jpg","gif")').
	 * /** @type {JSFile} *&#47;
	 * var f = plugins.file.showFileOpenDialog(1, null, false, new Array("JPG and GIF", "jpg", "gif"));
	 * application.output('File: ' + f.getName());
	 * application.output('is dir: ' + f.isDirectory());
	 * application.output('is file: ' + f.isFile());
	 * application.output('path: ' + f.getAbsolutePath());
	 *
	 * // This allows mutliple selection of files, using previous dir and the same filter as above. This also casts the result to the JSFile type using JSDoc.
	 * // if filters are specified, "all file" filter will not show up unless "*" filter is present
	 * /** @type {JSFile[]} *&#47;
	 * var files = plugins.file.showFileOpenDialog(1, null, true, new Array("JPG and GIF", "jpg", "gif", "*"));
	 * for (var i = 0; i < files.length; i++)
	 * {
	 * 	 application.output('File: ' + files[i].getName());
	 * 	 application.output('content type: ' + files[i].getContentType());
	 * 	 application.output('last modified: ' + files[i].lastModified());
	 * 	 application.output('size: ' + files[i].size());
	 * }
	 * //for the web and NG you have to give a callback function that has a JSFile array as its first argument (also works in smart), only multi select and the title are used in the webclient, others are ignored
	 * plugins.file.showFileOpenDialog(null,null,false,new Array("JPG and GIF", "jpg", "gif"),mycallbackfunction,'Select some nice files')
	 *
	 * When handling big files please look at the admin page properties: "servoy.ng_web_client.tempfile.threshold" and "servoy.ng_web_client.temp.uploadir", so that big files are mapped to temp files and saved to a good temp dir
	 * so that in the callback method you can try to rename the temp generated file to something on the filesystem with a specific name. This way there is no need to stream anything again on the server side
	 * (or access the bytes which will load the big file completely in memory)
	 *
	 */
	@Deprecated
	@ServoyClientSupport(ng = false, wc = false, sc = true)
	public Object js_showFileOpenDialog()
	{
		return js_showFileOpenDialog(Integer.valueOf(1), (String)null, Boolean.FALSE, null, null, null);
	}

	/**
	 * @clonedesc js_showFileOpenDialog()
	 * @sampleas js_showFileOpenDialog()
	 *
	 * @param callbackfunction {(files:Array<plugins.file.JSFile>)=>void} A function that takes the (JSFile) array of the selected files as first argument
	 *
	 * @return a JSFile or an array of JSFiles selected by the user, or null if no file was selected.
	 */
	@ServoyClientSupport(ng = true, wc = true, sc = true)
	public Object js_showFileOpenDialog(Function callbackfunction)
	{
		return js_showFileOpenDialog(Integer.valueOf(1), (String)null, Boolean.FALSE, null, callbackfunction, null);
	}

	/**
	 * @clonedesc js_showFileOpenDialog()
	 * @sampleas js_showFileOpenDialog()
	 *
	 * @param selectionMode 0=both,1=Files,2=Dirs
	 */
	@Deprecated
	@ServoyClientSupport(ng = false, wc = false, sc = true)
	public Object js_showFileOpenDialog(Number selectionMode)
	{
		return js_showFileOpenDialog(selectionMode, (String)null, Boolean.FALSE, null, null, null);
	}

	/**
	 * @clonedesc js_showFileOpenDialog()
	 * @sampleas js_showFileOpenDialog()
	 *
	 * @param selectionMode 0=both,1=Files,2=Dirs
	 * @param callbackfunction {(files:Array<plugins.file.JSFile>)=>void} A function that takes the (JSFile) array of the selected files as first argument
	 *
	 * @return a JSFile or an array of JSFiles selected by the user, or null if no file was selected.
	 */
	@ServoyClientSupport(ng = true, wc = true, sc = true)
	public Object js_showFileOpenDialog(Number selectionMode, Function callbackfunction)
	{
		return js_showFileOpenDialog(selectionMode, (String)null, Boolean.FALSE, null, callbackfunction, null);
	}

	/**
	 * @clonedesc js_showFileOpenDialog()
	 * @sampleas js_showFileOpenDialog()
	 *
	 * @param selectionMode 0=both,1=Files,2=Dirs
	 * @param startDirectory JSFile instance of default folder; null=default/previous
	 *
	 * @return a JSFile or an array of JSFiles selected by the user, or null if no file was selected.
	 */
	@ServoyClientSupport(ng = false, wc = false, sc = true)
	public Object js_showFileOpenDialog(Number selectionMode, JSFile startDirectory)
	{
		return js_showFileOpenDialog(selectionMode, startDirectory, Boolean.FALSE, null, null, null);
	}

	/**
	 * @clonedesc js_showFileOpenDialog()
	 * @sampleas js_showFileOpenDialog()
	 *
	 * @param selectionMode 0=both,1=Files,2=Dirs
	 * @param startDirectory Path to default folder; null=default/previous
	 */
	@Deprecated
	@ServoyClientSupport(ng = false, wc = false, sc = true)
	public Object js_showFileOpenDialog(Number selectionMode, String startDirectory)
	{
		return js_showFileOpenDialog(selectionMode, startDirectory, Boolean.FALSE, null, null, null);
	}

	/**
	 * @clonedesc js_showFileOpenDialog()
	 * @sampleas js_showFileOpenDialog()
	 *
	 * @param selectionMode 0=both,1=Files,2=Dirs
	 * @param startDirectory JSFile instance of default folder,null=default/previous
	 * @param callbackfunction {(files:Array<plugins.file.JSFile>)=>void} A function that takes the (JSFile) array of the selected files as first argument
	 *
	 * @return a JSFile or an array of JSFiles selected by the user, or null if no file was selected.
	 */
	@ServoyClientSupport(ng = true, wc = true, sc = true)
	public Object js_showFileOpenDialog(Number selectionMode, JSFile startDirectory, Function callbackfunction)
	{
		return js_showFileOpenDialog(selectionMode, startDirectory, Boolean.FALSE, null, callbackfunction, null);
	}

	/**
	 * @clonedesc js_showFileOpenDialog()
	 * @sampleas js_showFileOpenDialog()
	 *
	 * @param selectionMode 0=both,1=Files,2=Dirs
	 * @param startDirectory Path to default folder,null=default/previous
	 * @param callbackfunction {(files:Array<plugins.file.JSFile>)=>void} A function that takes the (JSFile) array of the selected files as first argument
	 *
	 * @return a JSFile or an array of JSFiles selected by the user, or null if no file was selected.
	 */
	@ServoyClientSupport(ng = true, wc = true, sc = true)
	public Object js_showFileOpenDialog(Number selectionMode, String startDirectory, Function callbackfunction)
	{
		return js_showFileOpenDialog(selectionMode, startDirectory, Boolean.FALSE, null, callbackfunction, null);
	}

	/**
	 * @clonedesc js_showFileOpenDialog()
	 * @sampleas js_showFileOpenDialog()
	 *
	 * @param selectionMode 0=both,1=Files,2=Dirs
	 * @param startDirectory JSFile instance of default folder, null=default/previous
	 * @param multiselect true/false
	 */
	@Deprecated
	@ServoyClientSupport(ng = false, wc = false, sc = true)
	public Object js_showFileOpenDialog(Number selectionMode, JSFile startDirectory, Boolean multiselect)
	{
		return js_showFileOpenDialog(selectionMode, startDirectory, multiselect, null, null, null);
	}

	/**
	 * @clonedesc js_showFileOpenDialog()
	 * @sampleas js_showFileOpenDialog()
	 *
	 * @param selectionMode 0=both,1=Files,2=Dirs
	 * @param startDirectory Path to default folder, null=default/previous
	 * @param multiselect true/false
	 */
	@Deprecated
	@ServoyClientSupport(ng = false, wc = false, sc = true)
	public Object js_showFileOpenDialog(Number selectionMode, String startDirectory, Boolean multiselect)
	{
		return js_showFileOpenDialog(selectionMode, startDirectory, multiselect, null, null, null);
	}

	/**
	 * @clonedesc js_showFileOpenDialog()
	 * @sampleas js_showFileOpenDialog()
	 *
	 * @param selectionMode 0=both,1=Files,2=Dirs
	 * @param startDirectory JSFile instance of default folder,null=default/previous
	 * @param multiselect true/false
	 * @param callbackfunction {(files:Array<plugins.file.JSFile>)=>void} A function that takes the (JSFile) array of the selected files as first argument
	 *
	 * @return a JSFile or an array of JSFiles selected by the user, or null if no file was selected.
	 */
	@ServoyClientSupport(ng = true, wc = true, sc = true)
	public Object js_showFileOpenDialog(Number selectionMode, JSFile startDirectory, Boolean multiselect, Function callbackfunction)
	{
		return js_showFileOpenDialog(selectionMode, startDirectory, multiselect, null, callbackfunction, null);
	}

	/**
	 * @clonedesc js_showFileOpenDialog()
	 * @sampleas js_showFileOpenDialog()
	 *
	 * @param selectionMode 0=both,1=Files,2=Dirs
	 * @param startDirectory Path to default folder,null=default/previous
	 * @param multiselect true/false
	 * @param callbackfunction {(files:Array<plugins.file.JSFile>)=>void} A function that takes the (JSFile) array of the selected files as first argument
	 *
	 * @return a JSFile or an array of JSFiles selected by the user, or null if no file was selected.
	 */
	@ServoyClientSupport(ng = true, wc = true, sc = true)
	public Object js_showFileOpenDialog(Number selectionMode, String startDirectory, Boolean multiselect, Function callbackfunction)
	{
		return js_showFileOpenDialog(selectionMode, startDirectory, multiselect, null, callbackfunction, null);
	}

	/**
	 * @clonedesc js_showFileOpenDialog()
	 * @sampleas js_showFileOpenDialog()
	 *
	 * @param selectionMode 0=both,1=Files,2=Dirs
	 * @param startDirectory JSFile instance of default folder,null=default/previous
	 * @param multiselect true/false
	 * @param filter A filter or array of filters on the folder files.
	 */
	@Deprecated
	@ServoyClientSupport(ng = false, wc = false, sc = true)
	public Object js_showFileOpenDialog(Number selectionMode, JSFile startDirectory, Boolean multiselect, Object filter)
	{
		return js_showFileOpenDialog(selectionMode, startDirectory, multiselect, filter, null, null);
	}

	/**
	 * @clonedesc js_showFileOpenDialog()
	 * @sampleas js_showFileOpenDialog()
	 *
	 * @param selectionMode 0=both,1=Files,2=Dirs
	 * @param startDirectory Path to default folder,null=default/previous
	 * @param multiselect true/false
	 * @param filter A filter or array of filters on the folder files.
	 */
	@Deprecated
	@ServoyClientSupport(ng = false, wc = false, sc = true)
	public Object js_showFileOpenDialog(Number selectionMode, String startDirectory, Boolean multiselect, Object filter)
	{

		return js_showFileOpenDialog(selectionMode, startDirectory, multiselect, filter, null, null);
	}

	/**
	 * @clonedesc js_showFileOpenDialog()
	 * @sampleas js_showFileOpenDialog()
	 *
	 * @param selectionMode 0=both,1=Files,2=Dirs
	 * @param startDirectory JSFile instance of default folder,null=default/previous
	 * @param multiselect true/false
	 * @param filter A filter or array of filters on the folder files.
	 * @param callbackfunction {(files:Array<plugins.file.JSFile>)=>void} A function that takes the (JSFile) array of the selected files as first argument
	 *
	 * @return a JSFile or an array of JSFiles selected by the user, or null if no file was selected.
	 */
	@ServoyClientSupport(ng = true, wc = true, sc = true)
	public Object js_showFileOpenDialog(Number selectionMode, JSFile startDirectory, Boolean multiselect, Object filter, Function callbackfunction)
	{
		return js_showFileOpenDialog(selectionMode, startDirectory, multiselect, filter, callbackfunction, null);
	}

	/**
	 * @clonedesc js_showFileOpenDialog()
	 * @sampleas js_showFileOpenDialog()
	 *
	 * @param selectionMode 0=both,1=Files,2=Dirs
	 * @param startDirectory Path to default folder,null=default/previous
	 * @param multiselect true/false
	 * @param filter A filter or array of filters on the folder files.
	 * @param callbackfunction {(files:Array<plugins.file.JSFile>)=>void} A function that takes the (JSFile) array of the selected files as first argument
	 *
	 * @return a JSFile or an array of JSFiles selected by the user, or null if no file was selected.
	 */
	@ServoyClientSupport(ng = true, wc = true, sc = true)
	public Object js_showFileOpenDialog(Number selectionMode, String startDirectory, Boolean multiselect, Object filter, Function callbackfunction)
	{
		return js_showFileOpenDialog(selectionMode, startDirectory, multiselect, filter, callbackfunction, null);
	}

	/**
	 * @clonedesc js_showFileOpenDialog()
	 * @sampleas js_showFileOpenDialog()
	 *
	 * @param selectionMode 0=both,1=Files,2=Dirs
	 * @param startDirectory JSFile instance of default folder, null=default/previous
	 * @param multiselect true/false
	 * @param filter A filter or array of filters on the folder files.
	 * @param callbackfunction {(files:Array<plugins.file.JSFile>)=>void} A function that takes the (JSFile) array of the selected files as first argument
	 * @param title The tile of the dialog
	 *
	 * @return a JSFile or an array of JSFiles selected by the user, or null if no file was selected.
	 */
	@ServoyClientSupport(ng = true, wc = true, sc = true)
	public Object js_showFileOpenDialog(Number selectionMode, JSFile startDirectory, Boolean multiselect, Object filter, Function callbackfunction,
		String title)
	{
		return showFileOpenDialog(selectionMode, startDirectory, multiselect, filter, callbackfunction, title);
	}

	/**
	 * @clonedesc js_showFileOpenDialog()
	 * @sampleas js_showFileOpenDialog()
	 *
	 * @param selectionMode 0=both,1=Files,2=Dirs
	 * @param startDirectory Path to default folder, null=default/previous
	 * @param multiselect true/false
	 * @param filter A filter or array of filters on the folder files.
	 * @param callbackfunction {(files:Array<plugins.file.JSFile>)=>void} A function that takes the (JSFile) array of the selected files as first argument
	 * @param title The tile of the dialog
	 *
	 * @return a JSFile or an array of JSFiles selected by the user, or null if no file was selected.
	 */
	@ServoyClientSupport(ng = true, wc = true, sc = true)
	public Object js_showFileOpenDialog(Number selectionMode, String startDirectory, Boolean multiselect, Object filter, Function callbackfunction,
		String title)
	{
		return showFileOpenDialog(selectionMode, startDirectory, multiselect, filter, callbackfunction, title);
	}


	private Object showFileOpenDialog(Number selectionMode, Object startDirectory, Boolean multiselect, Object filter, Function callbackfunction, String title)
	{
		int _selectionMode = getNumberAsInt(selectionMode, 1);
		boolean _multiselect = getBooleanAsbool(multiselect, false);

		// values of the javax.swing.JFileChooser selection modes, as expected by IClientPluginAccess.showFileOpenDialog
		int selection;
		switch (_selectionMode)
		{
			case 0 :
				selection = SELECTION_FILES_AND_DIRECTORIES;
				break;
			case 2 :
				selection = SELECTION_DIRECTORIES_ONLY;
				break;
			default :
				selection = SELECTION_FILES_ONLY;
		}
		IClientPluginAccess access = plugin.getClientPluginAccess();
		File file = startDirectory != null ? getFileFromArg(startDirectory, true) : null;
		FunctionDefinition fd = callbackfunction != null ? new FunctionDefinition(callbackfunction) : null;
		String[] filterA = null;

		//get value as in setMaxUploadFileSize
		Long maxUpload = (Long)access.getRuntimeProperties().get("servoy.runtime.maxuploadfilesize"); // always clean it up //$NON-NLS-1$
		long maxUploadSize = maxUpload != null ? maxUpload.longValue() : 0;
		if (maxUploadSize == 0)
		{
			maxUploadSize = Utils.getAsLong(Settings.getInstance().getProperty("servoy.webclient.maxuploadsize", "0"), false);
		}
		if (filter == null)
		{
			if (maxUploadSize > 0)
			{
				filterA = new String[] { "Max size(KB)", "maxUploadFileSize=" + maxUploadSize };
			}
		}
		else if (filter instanceof String)
		{
			if (maxUploadSize > 0)
			{
				filterA = new String[] { (String)filter, "maxUploadFileSize=" + maxUploadSize };
			}
			else
			{
				filterA = new String[] { (String)filter };
			}

		}
		else if (filter instanceof Object[])
		{
			Object[] array = (Object[])filter;
			int lenArray = maxUploadSize > 0 ? array.length + 1 : array.length;
			filterA = new String[lenArray];

			for (int i = 0; i < array.length; i++)
			{
				filterA[i] = array[i].toString();
			}
			if (maxUploadSize > 0)
			{
				filterA[lenArray - 1] = "maxUploadFileSize=" + maxUploadSize;
			}
		}

		if (fd != null)
		{
			final FunctionDefinition functionDef = fd;
			final List<JSFile> returnList = new ArrayList<JSFile>();
			IMediaUploadCallback callback = new IMediaUploadCallback()
			{
				public void uploadComplete(IUploadData[] fu)
				{
					if (fu.length > 0)
					{
						JSFile[] files = new JSFile[fu.length];
						for (int i = 0; i < fu.length; i++)
						{
							files[i] = new JSFile(fu[i], access);
							returnList.add(files[i]);
						}
						functionDef.executeSync(plugin.getClientPluginAccess(), new Object[] { files });
					}
				}

				public void onSubmit()
				{
					// submit without uploaded files
				}
			};
			access.showFileOpenDialog(callback, file != null ? file.getAbsolutePath() : null, _multiselect, filterA, selection, title);
			if (returnList.size() > 0) return returnList.toArray(new JSFile[returnList.size()]);
		}
		else
		{
			// a modal (blocking) file dialog only existed in the smart client
			throw new UnsupportedMethodException("showFileOpenDialog requires a callback function (the modal file dialog was only supported in the SmartClient)"); //$NON-NLS-1$
		}
		return null;
	}

	/**
	 * Returns an array of JSFile instances corresponding to content of the specified folder. The content can be filtered by optional name filter(s), by type, by visibility and by lock status.
	 *
	 * @sample
	 * var files = plugins.file.getFolderContents('stories', '.txt');
	 * for (var i=0; i<files.length; i++)
	 * 	application.output(files[i].getAbsolutePath());
	 *
	 * @param targetFolder JSFile object.
	 * @param fileFilter Filter or array of filters for files in folder.
	 * @param fileOption 1=files, 2=dirs
	 * @param visibleOption 1=visible, 2=nonvisible
	 * @param lockedOption 1=locked, 2=nonlocked
	 *
	 * @return an array of JSFile instances representing the contents of the specified folder that match the given filters.
	 */
	public JSFile[] js_getFolderContents(JSFile targetFolder, Object fileFilter, final Number fileOption, final Number visibleOption, final Number lockedOption)
	{
		return getFolderContents(targetFolder, fileFilter, fileOption, visibleOption, lockedOption);
	}

	/**
	 * @clonedesc js_getFolderContents(JSFile,Object,Number,Number,Number)
	 * @sampleas js_getFolderContents(JSFile,Object,Number,Number,Number)
	 *
	 * @param targetFolder File path.
	 * @param fileFilter Filter or array of filters for files in folder.
	 * @param fileOption 1=files, 2=dirs
	 * @param visibleOption 1=visible, 2=nonvisible
	 * @param lockedOption 1=locked, 2=nonlocked
	 *
	 * @return an array of JSFile instances representing the contents of the specified folder that match the given filters.
	 */
	public JSFile[] js_getFolderContents(String targetFolder, Object fileFilter, final Number fileOption, final Number visibleOption, final Number lockedOption)
	{
		return getFolderContents(targetFolder, fileFilter, fileOption, visibleOption, lockedOption);
	}

	private JSFile[] getFolderContents(Object targetFolder, Object fileFilter, final Number fileOption, final Number visibleOption, final Number lockedOption)
	{
		final int _fileOption = getNumberAsInt(fileOption, AbstractFile.ALL);
		final int _visibleOption = getNumberAsInt(visibleOption, AbstractFile.ALL);
		final int _lockedOption = getNumberAsInt(lockedOption, AbstractFile.ALL);

		if (targetFolder == null) return EMPTY;

		final String[] fileFilterOptions;

		if (fileFilter != null)
		{
			if (fileFilter.getClass().isArray())
			{
				Object[] tmp = (Object[])fileFilter;
				fileFilterOptions = new String[tmp.length];
				for (int i = 0; i < tmp.length; i++)
				{
					fileFilterOptions[i] = ((String)tmp[i]).toLowerCase();
				}
			}
			else
			{
				fileFilterOptions = new String[] { ((String)fileFilter).toLowerCase() };
			}
		}
		else
		{
			fileFilterOptions = null;
		}

		File file = convertToFile(targetFolder);

		FileFilter ff = new FileFilter()
		{
			public boolean accept(File pathname)
			{
				boolean retVal = true;
				if (fileFilterOptions != null)
				{
					String name = pathname.getName().toLowerCase();
					for (String element : fileFilterOptions)
					{
						retVal = name.endsWith(element);
						if (retVal) break;
					}
				}
				if (!retVal) return retVal;

				// file or folder
				if (_fileOption == AbstractFile.FILES)
				{
					retVal = pathname.isFile();
				}
				else if (_fileOption == AbstractFile.FOLDERS)
				{
					retVal = pathname.isDirectory();
				}
				if (!retVal) return false;

				boolean hidden = pathname.isHidden();
				if (_visibleOption == AbstractFile.VISIBLE) retVal = !hidden;
				else if (_visibleOption == AbstractFile.NON_VISIBLE) retVal = hidden;
				if (!retVal) return false;

				boolean canWrite = pathname.canWrite();
				if (_lockedOption == AbstractFile.LOCKED) retVal = !canWrite;
				else if (_lockedOption == AbstractFile.NON_LOCKED) retVal = canWrite;
				return retVal;
			}
		};
		File[] children = file.listFiles(ff);
		RemoteFile guard = remoteOf(targetFolder);
		if (guard != null && children != null)
		{
			// entries that are links pointing out of the default folder are not handed out
			List<File> inside = new ArrayList<File>();
			for (File child : children)
			{
				if (guard.contains(child)) inside.add(child);
			}
			children = inside.toArray(new File[0]);
		}
		return convertToJSFiles(children);
	}

	/**
	 * @clonedesc js_getFolderContents(JSFile,Object,Number,Number,Number)
	 * @sampleas js_getFolderContents(JSFile,Object,Number,Number,Number)
	 *
	 * @param targetFolder JSFile object.
	 * @param fileFilter Filter or array of filters for files in folder.
	 * @param fileOption 1=files, 2=dirs
	 * @param visibleOption 1=visible, 2=nonvisible
	 *
	 * @return an array of JSFile instances representing the contents of the specified folder that match the given filters.
	 */
	public JSFile[] js_getFolderContents(JSFile targetFolder, Object fileFilter, final Number fileOption, final Number visibleOption)
	{
		return js_getFolderContents(targetFolder, fileFilter, fileOption, visibleOption, AbstractFile.ALL_INTEGER);
	}

	/**
	 * @clonedesc js_getFolderContents(JSFile,Object,Number,Number,Number)
	 * @sampleas js_getFolderContents(JSFile,Object,Number,Number,Number)
	 *
	 * @param targetFolder File path.
	 * @param fileFilter Filter or array of filters for files in folder.
	 * @param fileOption 1=files, 2=dirs
	 * @param visibleOption 1=visible, 2=nonvisible
	 *
	 * @return an array of JSFile instances representing the contents of the specified folder that match the given filters.
	 */
	public JSFile[] js_getFolderContents(String targetFolder, Object fileFilter, final Number fileOption, final Number visibleOption)
	{
		return js_getFolderContents(targetFolder, fileFilter, fileOption, visibleOption, AbstractFile.ALL_INTEGER);
	}

	/**
	 * @clonedesc js_getFolderContents(JSFile,Object,Number,Number,Number)
	 * @sampleas js_getFolderContents(JSFile,Object,Number,Number,Number)
	 *
	 * @param targetFolder JSFile object.
	 * @param fileFilter Filter or array of filters for files in folder.
	 * @param fileOption 1=files, 2=dirs
	 *
	 * @return an array of JSFile instances representing the contents of the specified folder that match the given filters.
	 */
	public JSFile[] js_getFolderContents(JSFile targetFolder, Object fileFilter, final Number fileOption)
	{
		return js_getFolderContents(targetFolder, fileFilter, fileOption, AbstractFile.ALL_INTEGER, AbstractFile.ALL_INTEGER);
	}

	/**
	 * @clonedesc js_getFolderContents(JSFile,Object,Number,Number,Number)
	 * @sampleas js_getFolderContents(JSFile,Object,Number,Number,Number)
	 *
	 * @param targetFolder File path.
	 * @param fileFilter Filter or array of filters for files in folder.
	 * @param fileOption 1=files, 2=dirs
	 *
	 * @return an array of JSFile instances representing the contents of the specified folder that match the given filters.
	 */
	public JSFile[] js_getFolderContents(String targetFolder, Object fileFilter, final Number fileOption)
	{
		return js_getFolderContents(targetFolder, fileFilter, fileOption, AbstractFile.ALL_INTEGER, AbstractFile.ALL_INTEGER);
	}

	/**
	 * @clonedesc js_getFolderContents(JSFile,Object,Number,Number,Number)
	 * @sampleas js_getFolderContents(JSFile,Object,Number,Number,Number)
	 *
	 * @param targetFolder JSFile object.
	 * @param fileFilter Filter or array of filters for files in folder.
	 *
	 * @return an array of JSFile instances representing the contents of the specified folder that match the given filters.
	 */
	public JSFile[] js_getFolderContents(JSFile targetFolder, Object fileFilter)
	{
		return js_getFolderContents(targetFolder, fileFilter, AbstractFile.ALL_INTEGER, AbstractFile.ALL_INTEGER, AbstractFile.ALL_INTEGER);
	}

	/**
	 * @clonedesc js_getFolderContents(JSFile,Object,Number,Number,Number)
	 * @sampleas js_getFolderContents(JSFile,Object,Number,Number,Number)
	 *
	 * @param targetFolder File path.
	 * @param fileFilter Filter or array of filters for files in folder.
	 *
	 * @return an array of JSFile instances representing the contents of the specified folder that match the given filters.
	 */
	public JSFile[] js_getFolderContents(String targetFolder, Object fileFilter)
	{
		return js_getFolderContents(targetFolder, fileFilter, AbstractFile.ALL_INTEGER, AbstractFile.ALL_INTEGER, AbstractFile.ALL_INTEGER);
	}

	/**
	 * @clonedesc js_getFolderContents(JSFile,Object,Number,Number,Number)
	 * @sampleas js_getFolderContents(JSFile,Object,Number,Number,Number)
	 *
	 * @param targetFolder JSFile object.
	 *
	 * @return an array of JSFile instances representing the contents of the specified folder that match the given filters.
	 */
	public JSFile[] js_getFolderContents(JSFile targetFolder)
	{
		return js_getFolderContents(targetFolder, null, AbstractFile.ALL_INTEGER, AbstractFile.ALL_INTEGER, AbstractFile.ALL_INTEGER);
	}

	/**
	 * @clonedesc js_getFolderContents(JSFile,Object,Number,Number,Number)
	 * @sampleas js_getFolderContents(JSFile,Object,Number,Number,Number)
	 *
	 * @param targetFolder File path.
	 *
	 * @return an array of JSFile instances representing the contents of the specified folder that match the given filters.
	 */
	public JSFile[] js_getFolderContents(String targetFolder)
	{
		return js_getFolderContents(targetFolder, null, AbstractFile.ALL_INTEGER, AbstractFile.ALL_INTEGER, AbstractFile.ALL_INTEGER);
	}

	/**
	 * @param files
	 * @return
	 */
	private JSFile[] convertToJSFiles(File[] files)
	{
		if (files == null) return EMPTY;
		JSFile[] jsFiles = new JSFile[files.length];
		for (int i = 0; i < files.length; i++)
		{
			jsFiles[i] = new JSFile(files[i], plugin.getClientPluginAccess());
		}
		return jsFiles;
	}

	/**
	 * Moves the file from the source to the destination place. Returns true on success, false otherwise.
	 *
	 * @sample
	 * // Move file based on names.
	 * if (!plugins.file.moveFile('story.txt','story.txt.new'))
	 * 	application.output('File move failed.');
	 * // Move file based on JSFile instances.
	 * var f = plugins.file.convertToJSFile('story.txt.new');
	 * var fmoved = plugins.file.convertToJSFile('story.txt');
	 * if (!plugins.file.moveFile(f, fmoved))
	 * 	application.output('File move back failed.');
	 *
	 * @param source
	 * @param destination
	 *
	 * @return true if the file was moved successfully; false otherwise.
	 */
	public boolean js_moveFile(Object source, Object destination)
	{
		File sourceFile = convertToFile(source);
		File destFile = convertToFile(destination);
		if (sourceFile == null || destFile == null) return false;

		// check before deleting the destination, else moving a file onto itself deletes it
		if (isSameFile(sourceFile, destFile)) return false;

		if (destFile.exists())
		{
			destFile.delete();
		}
		else
		{
			destFile.getAbsoluteFile().getParentFile().mkdirs();
		}

		if (!sourceFile.renameTo(destFile))
		{
			// rename wouldn't work copy it
			if (!js_copyFile(sourceFile, destFile))
			{
				return false;
			}
			sourceFile.delete();
		}
		return true;
	}

	/**
	 * returns a JSFile for the given string
	 *
	 * @deprecated Replaced by {@link #convertToJSFile(Object)}.
	 *
	 * @param fileName
	 */
	@Deprecated
	public JSFile js_convertStringToJSFile(String fileName)
	{
		return new JSFile(new File(fileName), plugin.getClientPluginAccess());
	}

	/**
	 * Returns a JSFile instance corresponding to an alternative representation of a file (for example a string).
	 *
	 * @sample
	 * var f = plugins.file.convertToJSFile("story.txt");
	 * if (f.canRead())
	 * 	application.output("File can be read.");
	 *
	 * @param file
	 *
	 * @return a JSFile instance corresponding to the given file representation, or null if conversion is not possible.
	 */
	public JSFile js_convertToJSFile(Object file)
	{
		if (file instanceof JSFile) return (JSFile)file;
		if (file instanceof File) return new JSFile((File)file, plugin.getClientPluginAccess());
		if (file instanceof IUploadData) return new JSFile((IUploadData)file, plugin.getClientPluginAccess());
		if (file != null) return new JSFile(new File(file.toString()), plugin.getClientPluginAccess());
		return null;
	}

	/**
	 * True if both point to the same file, also when spelled differently (relative vs absolute, "./", "..", case on Windows).
	 */
	static boolean isSameFile(File a, File b)
	{
		if (a.equals(b)) return true;
		try
		{
			if (a.exists() && b.exists()) return java.nio.file.Files.isSameFile(a.toPath(), b.toPath());
		}
		catch (IOException | SecurityException e)
		{
			// fall back to comparing the normalized paths
		}
		return a.toPath().toAbsolutePath().normalize().equals(b.toPath().toAbsolutePath().normalize());
	}

	/**
	 * True for null (platform default) or a charset this JVM supports; false for unknown or illegal names.
	 */
	static boolean isSupportedEncoding(String encoding)
	{
		if (encoding == null) return true;
		try
		{
			return Charset.isSupported(encoding);
		}
		catch (IllegalArgumentException e)
		{
			return false;
		}
	}

	private File convertToFile(Object source)
	{
		if (source instanceof JSFile) return ((JSFile)source).getFile();
		else if (source instanceof File) return (File)source;
		else if (source != null) return new File(source.toString());
		return null;
	}

	/**
	 * Copies the sourcefolder to the destination folder, recursively. Returns true if the copy succeeds, false if any error occurs.
	 *
	 * @sample
	 * // Copy folder based on names.
	 * if (!plugins.file.copyFolder("stories", "stories_copy"))
	 * 	application.output("Folder copy failed.");
	 * // Copy folder based on JSFile instances.
	 * var d = plugins.file.createFile("stories");
	 * var dcopy = plugins.file.createFile("stories_copy_2");
	 * if (!plugins.file.copyFolder(d, dcopy))
	 * 	application.output("Folder copy failed.");
	 *
	 * @param source
	 * @param destination
	 *
	 * @return true if the folder was copied successfully; false otherwise.
	 */
	public boolean js_copyFolder(Object source, Object destination)
	{
		File sourceDir = convertToFile(source);
		File destDir = convertToFile(destination);
		if (sourceDir == null || destDir == null) return false;
		return copyFolder(sourceDir, destDir, remoteOf(source), remoteOf(destination));
	}

	/**
	 * The RemoteFile behind the given argument, or null when it is not a remote JSFile. Used as a guard: every element found while recursing
	 * below a remote folder must be checked (a symbolic link in a sub folder can point out of the default folder).
	 */
	private static RemoteFile remoteOf(Object o)
	{
		if (o instanceof JSFile && ((JSFile)o).getAbstractFile() instanceof RemoteFile) return (RemoteFile)((JSFile)o).getAbstractFile();
		return null;
	}

	@SuppressWarnings("nls")
	private static void checkGuard(RemoteFile guard, File f)
	{
		if (guard != null && !guard.contains(f))
		{
			throw new SecurityException("Browsing on the server out of the defaultFolder is not allowed");
		}
	}

	private boolean copyFolder(File sourceDir, File destDir, RemoteFile sourceGuard, RemoteFile destGuard)
	{

		if (sourceDir.equals(destDir)) return false;

		if (!sourceDir.exists()) return false;
		if (!sourceDir.isDirectory())
		{
			return js_copyFile(sourceDir, destDir);
		}

		if (destDir.exists())
		{
			if (!destDir.isDirectory())
			{
				return false;
			}
		}
		else if (!destDir.mkdirs())
		{
			return false;
		}

		boolean succes = true;
		File[] files = sourceDir.listFiles();
		if (files != null && files.length > 0)
		{
			for (File file : files)
			{
				File dest = new File(destDir, file.getName());
				// every element is checked before it is read or written (symbolic links in sub folders), the SecurityException reaches the script
				checkGuard(sourceGuard, file);
				checkGuard(destGuard, dest);
				if (file.isDirectory())
				{
					if (!file.equals(destDir))
					{
						succes = (copyFolder(file, dest, sourceGuard, destGuard) && succes);
						if (!succes) return false;
					}
				}
				else
				{
					succes = (js_copyFile(file, dest) && succes);
					if (!succes) return false;
				}
			}
		}
		return succes;
	}

	/**
	 * Copies the source file to the destination file. Returns true if the copy succeeds, false if any error occurs.
	 *
	 * @sample
	 * // Copy based on file names.
	 * if (!plugins.file.copyFile("story.txt", "story.txt.copy"))
	 * 	application.output("Copy failed.");
	 * // Copy based on JSFile instances.
	 * var f = plugins.file.createFile("story.txt");
	 * var fcopy = plugins.file.createFile("story.txt.copy2");
	 * if (!plugins.file.copyFile(f, fcopy))
	 * 	application.output("Copy failed.");
	 *
	 * @param source
	 * @param destination
	 *
	 * @return true if the file was copied successfully; false otherwise.
	 */
	public boolean js_copyFile(Object source, Object destination)
	{
		File sourceFile = convertToFile(source);
		File destFile = convertToFile(destination);
		if (sourceFile == null || destFile == null) return false;

		// the destination is deleted below, so also catch the same file under another path spelling
		if (isSameFile(sourceFile, destFile)) return false;

		try
		{
			if (destFile.exists())
			{
				destFile.delete();
			}
			else
			{
				destFile.getAbsoluteFile().getParentFile().mkdirs();
			}
			if (destFile.createNewFile())
			{
				FileInputStream fis = null;
				FileOutputStream fos = null;
				FileChannel sourceChannel = null;
				FileChannel destinationChannel = null;


				try
				{
					fis = new FileInputStream(sourceFile);
					fos = new FileOutputStream(destFile);
					sourceChannel = fis.getChannel();
					destinationChannel = fos.getChannel();
					// Copy source file to destination file
					destinationChannel.transferFrom(sourceChannel, 0, sourceChannel.size());
				}
				catch (Exception e1)
				{
					throw e1;
				}
				finally
				{
					try
					{
						if (sourceChannel != null) sourceChannel.close();
					}
					catch (Exception e)
					{
					}
					try
					{
						if (destinationChannel != null) destinationChannel.close();
					}
					catch (Exception e)
					{
					}
					try
					{
						if (fis != null) fis.close();
					}
					catch (Exception e)
					{
					}
					try
					{
						if (fos != null) fos.close();
					}
					catch (Exception e)
					{
					}
				}
				return true;
			}
		}
		catch (Exception e)
		{
			// handle any IOException
			Debug.error(e);
		}
		return false;

	}

	/**
	 * Creates the folder by the given pathname, including any necessary but nonexistent parent folders.
	 * Note that if this operation fails it may have succeeded in creating some of the necessary parent folders.
	 * Will return true if it could make this folder or if the folder did already exist.
	 *
	 * @sample
	 * var d = plugins.file.convertToJSFile("newfolder");
	 * if (!plugins.file.createFolder(d))
	 * 	application.output("Folder could not be created.");
	 *
	 * @param destination
	 *
	 * @return true if the folder was created successfully or already exists; false otherwise.
	 */
	public boolean js_createFolder(Object destination)
	{
		File destFile = convertToFile(destination);
		if (destFile == null) return false;

		boolean b = (destFile.exists() && destFile.isDirectory());
		if (!b)
		{
			b = destFile.mkdirs();
		}
		return b;
	}

	/**
	 * Removes a file from disk. Returns true on success, false otherwise.
	 *
	 * @sample
	 * if (plugins.file.deleteFile('story.txt'))
	 * 	application.output('File deleted.');
	 *
	 * //In case the file to delete is a remote file:
	 * var file = plugins.file.convertToRemoteJSFile('/story.txt');
	 * plugins.file.deleteFile(file);
	 *
	 * @param destination
	 *
	 * @return true if the file was successfully deleted; false otherwise.
	 */
	public boolean js_deleteFile(Object destination)
	{
		if (destination instanceof JSFile && ((JSFile)destination).getAbstractFile() instanceof RemoteFile)
		{
			return ((JSFile)destination).js_deleteFile();
		}
		return js_deleteFolder(destination, true);
	}

	/**
	 * Deletes a folder from disk recursively. Returns true on success, false otherwise. If the second parameter is set to true, then a warning will be issued to the user before actually removing the folder.
	 *
	 * @sample
	 * if (plugins.file.deleteFolder('stories', true))
	 * 	application.output('Folder deleted.');
	 *
	 * //In case the file to delete is a remote folder:
	 * plugins.file.deleteFolder(plugins.file.convertToRemoteJSFile('/stories'), true);
	 *
	 * @param destination
	 * @param showWarning
	 *
	 * @return true if the file was successfully deleted; false otherwise.
	 */
	public boolean js_deleteFolder(Object destination, boolean showWarning)
	{
		File destFile = convertToFile(destination);
		if (destFile == null) return false;
		return deleteFolder(destFile, remoteOf(destination));
	}

	private boolean deleteFolder(File destFile, RemoteFile guard)
	{
		if (destFile.isDirectory())
		{
			// showWarning only showed a confirm dialog in the smart client, it is ignored in the other clients
			File[] files = destFile.listFiles();
			if (files != null)
			{
				// check all entries of this level first, so nothing is deleted when one of them (a link) points out of the default folder
				for (File element : files)
				{
					checkGuard(guard, element);
				}
				for (File element : files)
				{
					deleteFolder(element, guard);
				}
			}
		}
		return destFile.delete();
	}

	/**
	 * Returns the size of the specified file.
	 *
	 * @sample
	 * var f = plugins.file.convertToJSFile('story.txt');
	 * application.output('file size: ' + plugins.file.getFileSize(f));
	 *
	 * //In case the file is remote, located on the server side inside the default upload folder:
	 * var f = plugins.file.convertToRemoteJSFile('/story.txt');
	 * application.output('file size: ' + plugins.file.getFileSize(f));
	 *
	 * @param fileOrPath can be a (remote) JSFile or a local file path
	 *
	 * @return the size of the specified file in bytes, or -1 if the file is invalid.
	 */
	public long js_getFileSize(Object fileOrPath)
	{
		if (fileOrPath instanceof JSFile && ((JSFile)fileOrPath).getAbstractFile() instanceof RemoteFile)
		{
			return ((JSFile)fileOrPath).js_size();
		}
		File file = convertToFile(fileOrPath);
		if (file == null) return -1;
		return file.length();
	}

	/**
	 * Returns the modification date of a file.
	 *
	 * @sample
	 * var f = plugins.file.convertToJSFile('story.txt');
	 * application.output('last changed: ' + plugins.file.getModificationDate(f));
	 *
	 * //In case the file is remote, located on the server side inside the default upload folder:
	 * var f = plugins.file.convertToRemoteJSFile('/story.txt');
	 * application.output('file size: ' + plugins.file.getModificationDate(f));
	 *
	 * @param fileOrPath can be a (remote) JSFile or a local file path
	 *
	 * @return the last modification date of the specified file, or null if the file is invalid.
	 */
	public Date js_getModificationDate(Object fileOrPath)
	{
		if (fileOrPath instanceof JSFile && ((JSFile)fileOrPath).getAbstractFile() instanceof RemoteFile)
		{
			return ((JSFile)fileOrPath).js_lastModified();
		}
		File file = convertToFile(fileOrPath);
		if (file == null) return null;
		return new Date(file.lastModified());
	}

	/**
	 * Returns an Array of JSFile instances correponding to the file system root folders.
	 *
	 * @sample
	 * var roots = plugins.file.getDiskList();
	 * for (var i = 0; i < roots.length; i++)
	 * 	application.output(roots[i].getAbsolutePath());
	 *
	 * @return an array of JSFile instances representing the root folders of the file system.
	 */
	public JSFile[] js_getDiskList()
	{
		File[] roots = File.listRoots();
		JSFile[] jsRoots = new JSFile[roots.length];
		for (int i = 0; i < roots.length; i++)
		{
			jsRoots[i] = new JSFile(roots[i], plugin.getClientPluginAccess());
		}
		return jsRoots;
	}

	/**
	 * Creates a temporary file on disk. A prefix and an extension are specified and they will be part of the file name.
	 *
	 * @sample
	 * var tempFile = plugins.file.createTempFile('myfile','.txt');
	 * application.output('Temporary file created as: ' + tempFile.getAbsolutePath());
	 * plugins.file.writeTXTFile(tempFile, 'abcdefg');
	 *
	 * @param prefix
	 * @param suffix
	 *
	 * @return a JSFile instance representing the created temporary file.
	 */
	@SuppressWarnings("nls")
	public JSFile js_createTempFile(String prefix, String suffix)
	{
		try
		{
			// If shorter than three, then pad with something, so that we don't get exception.
			File f = File.createTempFile((prefix.length() < 3) ? (prefix + "svy") : prefix, suffix);
			f.deleteOnExit();
			String name = f.getAbsolutePath();
			tempFiles.put(name, f);
			return new JSFile(f, plugin.getClientPluginAccess());
		}
		catch (Exception e)
		{
			Debug.error(e);
			return null;
		}
	}

	/**
	 * Creates a JSFile instance. Does not create the file on disk.
	 *
	 * @sample
	 * // Create the JSFile instance based on the file name.
	 * var f = plugins.file.createFile("newfile.txt");
	 * // Create the file on disk.
	 * if (!f.createNewFile())
	 * 	application.output("The file could not be created.");
	 *
	 * @param targetFile
	 *
	 * @return a JSFile instance representing the specified target file.
	 */
	public JSFile js_createFile(Object targetFile)
	{
		return js_convertToJSFile(targetFile);
	}

	/**
	 * Writes data into a text file. (Web Enabled: file parameter can be a string 'mytextfile.txt' to hint the browser what it is, if it is a JSFile instance it will be saved on the server)
	 *
	 * @sample
	 * var fileNameSuggestion = 'myspecialexport.tab'
	 * var textData = 'load of data...'
	 * var success = plugins.file.writeTXTFile(fileNameSuggestion, textData);
	 * if (!success) application.output('Could not write file.');
	 * // For file-encoding parameter options (default OS encoding is used), http://download.oracle.com/javase/1.4.2/docs/guide/intl/encoding.doc.html
	 * // mimeType variable can be left null, and is used for webclient only. Specify one of any valid mime types as referenced here: http://www.w3schools.com/media/media_mimeref.asp'
	 *
	 * @param file JSFile
	 * @param text_data Text to be written.
	 *
	 * @return true if the text data was successfully written to the file; false otherwise.
	 */
	public boolean js_writeTXTFile(JSFile file, String text_data)
	{
		return js_writeTXTFile(file, text_data, null, null);
	}

	/**
	 * @clonedesc js_writeTXTFile(JSFile, String)
	 * @sampleas js_writeTXTFile(JSFile, String)
	 *
	 * @param file The file path.
	 * @param text_data Text to be written.
	 *
	 * @return true if the text data was successfully written to the specified file path; false otherwise.
	 */
	public boolean js_writeTXTFile(String file, String text_data)
	{
		return js_writeTXTFile(file, text_data, null, null);
	}

	/**
	 * @clonedesc js_writeTXTFile(JSFile, String)
	 * @sampleas js_writeTXTFile(JSFile, String)
	 *
	 * @param file JSFile
	 * @param text_data Text to be written.
	 * @param charsetname Charset name.
	 *
	 * @return true if the text data was successfully written to the specified file; false otherwise.
	 */
	public boolean js_writeTXTFile(JSFile file, String text_data, String charsetname)
	{
		return js_writeTXTFile(file, text_data, charsetname, null);
	}

	/**
	 * @clonedesc js_writeTXTFile(JSFile, String)
	 * @sampleas js_writeTXTFile(JSFile, String)
	 *
	 * @param file The file path.
	 * @param text_data Text to be written.
	 * @param charsetname Charset name.
	 *
	 * @return true if the text data was successfully written to the specified file path; false otherwise.
	 */
	public boolean js_writeTXTFile(String file, String text_data, String charsetname)
	{
		return js_writeTXTFile(file, text_data, charsetname, null);
	}

	/**
	 * @clonedesc js_writeTXTFile(JSFile, String)
	 * @sampleas js_writeTXTFile(JSFile, String)
	 *
	 * @param file JSFile
	 * @param text_data Text to be written.
	 * @param charsetname Charset name.
	 * @param mimeType Content type (used only on web).
	 *
	 * @return true if the text data was successfully written to the specified file; false otherwise.
	 */
	public boolean js_writeTXTFile(JSFile file, String text_data, String charsetname, String mimeType)
	{
		return writeTXTFile(file, text_data, charsetname, mimeType);
	}

	/**
	 * @clonedesc js_writeTXTFile(JSFile, String)
	 * @sampleas js_writeTXTFile(JSFile, String)
	 *
	 * @param file The file path.
	 * @param text_data Text to be written.
	 * @param charsetname Charset name.
	 * @param mimeType Content type (used only on web).
	 *
	 * @return true if the text data was successfully written to the specified file path; false otherwise.
	 */
	public boolean js_writeTXTFile(String file, String text_data, String charsetname, String mimeType)
	{
		return writeTXTFile(file, text_data, charsetname, mimeType);
	}

	@SuppressWarnings("nls")
	private boolean writeTXTFile(Object file, String text_data, String charsetname, String mimeType)
	{
		if (file == null) return false;
		return writeTXT(file, text_data == null ? "" : text_data, charsetname, mimeType == null ? "text/plain" : mimeType);
	}


	/**
	 * @param f
	 * @param data
	 * @param encoding
	 * @return
	 */
	@SuppressWarnings("nls")
	protected boolean writeTXT(Object f, String data, String encoding, String contentType)
	{
		// check before the file is opened, opening it truncates the current content
		if (!isSupportedEncoding(encoding)) return false;
		try
		{
			IClientPluginAccess access = plugin.getClientPluginAccess();
			if ((f == null || getFileFromArg(f, false) == null) && access instanceof IAllWebClientPluginAccess webAccess)
			{
				// no file on the server side: send the data as a download to the browser
				ByteArrayOutputStream baos = new ByteArrayOutputStream(data.length());
				if (writeToOutputStream(baos, data, encoding))
				{
					String mimeType = contentType;
					if (encoding != null)
					{
						mimeType += "; charset=\"" + encoding + "\"";
					}
					String name = f == null ? "file.txt" : f instanceof JSFile ? ((JSFile)f).js_getName() : f.toString();
					String url = webAccess.serveResource(name, baos.toByteArray(), mimeType);
					webAccess.showURL(url, "_self", null, 0, false);
					return true;
				}
				return false;
			}

			// without a file there is nothing to write to (the smart client showed a file save dialog here)
			File file = getFileFromArg(f, true);
			if (file != null)
			{
				FileOutputStream fos = new FileOutputStream(file);
				try
				{
					return writeToOutputStream(fos, data, encoding);
				}
				finally
				{
					fos.close();
				}
			}
			return false;
		}
		catch (Exception e)
		{
			Debug.error(e);
			return false;
		}
	}

	/**
	 * @param data
	 * @param encoding
	 * @param file
	 * @throws FileNotFoundException
	 * @throws IOException
	 */
	protected boolean writeToOutputStream(OutputStream os, String data, String encoding) throws FileNotFoundException, IOException
	{
		if (!isSupportedEncoding(encoding)) return false;//unknown encoding
		Charset cs = encoding != null ? Charset.forName(encoding) : null;

		OutputStreamWriter writer = null;
		if (cs != null)
		{
			writer = new OutputStreamWriter(os, cs);
		}
		else
		{
			writer = new OutputStreamWriter(os);//default char encoding
		}
		BufferedWriter bw = new BufferedWriter(writer);
		bw.write(data);
		bw.close();
		return true;
	}

	/**
	 * @clonedesc js_writeXMLFile(JSFile, String)
	 * @sampleas js_writeXMLFile(JSFile, String)
	 *
	 * @param file a local JSFile
	 * @param xml_data the xml data to write
	 * @param encoding the specified encoding
	 *
	 * @return true if the XML data was successfully written to the file; false otherwise.
	 */
	public boolean js_writeXMLFile(JSFile file, String xml_data, String encoding)
	{
		return writeXMLFile(file, xml_data, encoding);
	}

	/**
	 * @clonedesc js_writeXMLFile(JSFile, String)
	 * @sampleas js_writeXMLFile(JSFile, String)
	 *
	 * @param file the file path as a String
	 * @param xml_data the xml data to write
	 * @param encoding the specified encoding
	 *
	 * @return true if the XML data was successfully written to the specified file path; false otherwise.
	 */
	public boolean js_writeXMLFile(String file, String xml_data, String encoding)
	{
		return writeXMLFile(file, xml_data, encoding);
	}

	@SuppressWarnings("nls")
	private boolean writeXMLFile(Object file, String xml_data, String encoding)
	{
		if (xml_data == null) return false;
		return writeTXT(file == null ? "file.xml" : file, xml_data, encoding, "text/xml");
	}

	/**
	 * Writes data into an XML file. The file is saved with the encoding specified by the XML itself. (Web Enabled: file parameter can be a string 'myxmlfile.xml' to hint the browser what it is, if it is a JSFile instance it will be saved on the server)
	 *
	 * @sample
	 * var fileName = 'form.xml'
	 * var xml = controller.printXML()
	 * var success = plugins.file.writeXMLFile(fileName, xml);
	 * if (!success) application.output('Could not write file.');
	 *
	 * @param file a local JSFile
	 * @param xml_data the xml data to write
	 *
	 * @return true if the XML data was successfully written to the specified file; false otherwise.
	 */
	public boolean js_writeXMLFile(JSFile file, String xml_data)
	{
		return writeXMLFile(file, xml_data);
	}

	/**
	 * @clonedesc js_writeXMLFile(JSFile,String)
	 * @sampleas js_writeXMLFile(JSFile,String)
	 *
	 * @param file the file path as a String
	 * @param xml_data the xml data to write
	 *
	 * @return true if the XML data was successfully written to the specified file path; false otherwise.
	 */
	public boolean js_writeXMLFile(String file, String xml_data)
	{
		return writeXMLFile(file, xml_data);
	}

	@SuppressWarnings("nls")
	private boolean writeXMLFile(Object file, String xml_data)
	{
		if (xml_data == null) return false;

		String encoding = "UTF-8";
		int idx1 = xml_data.indexOf("encoding=");
		if (idx1 != -1 && xml_data.length() > idx1 + 10)
		{
			// the value is quoted with ' or ", read up to the matching closing quote
			char quote = xml_data.charAt(idx1 + 9);
			if (quote == '"' || quote == '\'')
			{
				int end = xml_data.indexOf(quote, idx1 + 10);
				if (end != -1)
				{
					encoding = xml_data.substring(idx1 + 10, end);
				}
			}
		}
		return writeTXT(file == null ? "file.xml" : file, xml_data, encoding, "text/xml");
	}

	/**
	 * Writes the given file to disk.
	 *
	 * If "file" is a String (like 'mypdffile.pdf' to hint the browser what it is) the user will get
	 * prompted by the browser to save the file (sent using "Content-disposition: attachment" HTTP header). If it is a JSFile instance
	 * in this case it will be saved as a file on the server.
	 *
	 * @sample
	 * /**@type {Array<byte>}*&#47;
	 * var bytes = new Array();
	 * for (var i=0; i<1024; i++)
	 * 	bytes[i] = i % 100;
	 * var f = plugins.file.convertToJSFile('bin.dat');
	 * if (!plugins.file.writeFile(f, bytes))
	 * 	application.output('Failed to write the file.');
	 * // mimeType variable can be left null, and is used for webclient only. Specify one of any valid mime types as referenced here: https://developer.mozilla.org/en-US/docs/Properly_Configuring_Server_MIME_Types
	 * var mimeType = 'application/vnd.ms-excel'
	 * if (!plugins.file.writeFile(f, bytes, mimeType))
	 * 	application.output('Failed to write the file.');
	 *
	 * @param file a local JSFile
	 * @param data the data to be written
	 *
	 * @return true if the binary data was successfully written to the file; false otherwise
	 */
	public boolean js_writeFile(JSFile file, byte[] data)
	{
		return js_writeFile(file, data, null);
	}

	/**
	 * @clonedesc js_writeFile(JSFile,byte[])
	 * @sampleas js_writeFile(JSFile,byte[])
	 *
	 * @param file the file path as a String
	 * @param data the data to be written
	 *
	 * @return true if the binary data was successfully written to the file path; false otherwise.
	 */
	public boolean js_writeFile(String file, byte[] data)
	{
		return js_writeFile(file, data, null);
	}

	/**
	 * @clonedesc js_writeFile(JSFile, byte[])
	 * @sampleas js_writeFile(JSFile, byte[])
	 *
	 * @param file a local JSFile
	 * @param data the data to be written
	 * @param mimeType the mime type (used in Web-Client)
	 *
	 * @return true if the binary data was successfully written to the file; false otherwise.
	 */
	public boolean js_writeFile(JSFile file, byte[] data, String mimeType)
	{
		return writeFile(file, data, mimeType);
	}

	/**
	 * @clonedesc js_writeFile(JSFile, byte[])
	 * @sampleas js_writeFile(JSFile, byte[])
	 *
	 * @param file the file path as a String
	 * @param data the data to be written
	 * @param mimeType the mime type (used in Web-Client)
	 *
	 * @return true if the binary data was successfully written to the file path; false otherwise.
	 */
	public boolean js_writeFile(String file, byte[] data, String mimeType)
	{
		return writeFile(file, data, mimeType);
	}

	@SuppressWarnings("nls")
	protected boolean writeFile(Object f, byte[] data, String mimeType)
	{
		if (data == null) return false;
		IClientPluginAccess access = plugin.getClientPluginAccess();
		if ((f == null || getFileFromArg(f, false) == null) && access instanceof IAllWebClientPluginAccess webAccess)
		{
			// no file on the server side: send the data as a download to the browser
			String name = "file.bin";
			if (f instanceof JSFile) name = ((JSFile)f).js_getName();
			else if (f != null) name = f.toString();
			String type = (mimeType == null) ? MimeTypes.getContentType(data, name) : mimeType.trim();
			String url = webAccess.serveResource(name, data, type);
			webAccess.showURL(url, "_self", null, 0, false);
			return true;
		}
		try
		{
			// without a file there is nothing to write to (the smart client showed a file save dialog here)
			File file = getFileFromArg(f, true);
			if (file != null && !file.isDirectory())
			{
				FileUtils.writeByteArrayToFile(file, data);
				return true;
			}
			return false;
		}
		catch (Exception e)
		{
			Debug.error(e);
			return false;
		}
	}

	/**
	 * Opens the given local file.
	 *
	 * The (server local) file will open inside the browser - if supported (sent using "Content-disposition: inline" HTTP header).
	 *
	 * @param file the local file to open. The file should exist and be accessible.
	 * @return success status of the open operation
	 *
	 * @sample
	 * 	var myPDF = plugins.file.createFile('my.pdf');
	 *  myPDF.setBytes(data, true)
	 *	plugins.file.openFile(myPDF);
	 *
	 * @since 7.3
	 *
	 */
	public boolean js_openFile(JSFile file)
	{
		return js_openFile(file, null, null);
	}

	/**
	 * @clonedesc {@link #js_openFile(JSFile)}
	 *
	 * @param file the local file to open. The file should exist and be accessible.
	 * @param webClientTarget Target frame or named dialog/window. For example "_self" to open in the same browser window, "_blank" for another browser window. By default "_blank" is used.
	 * @param webClientTargetOptions window options used when a new browser window is to be shown; see browser JS 'window.open(...)' documentation.
	 * @return success status of the open operation
	 *
	 * @sample
	 * 	var myPDF = plugins.file.createFile('my.pdf');
	 *  myPDF.setBytes(data, true)
	 *	plugins.file.openFile(myPDF, "_self", null); // show in the same browser window
	 *
	 * @since 7.3.1
	 */
	public boolean js_openFile(JSFile file, String webClientTarget, String webClientTargetOptions)
	{
		IClientPluginAccess access = plugin.getClientPluginAccess();
		if (access instanceof IAllWebClientPluginAccess webAccess)
		{
			String fileName = file.js_getName();
			byte[] data = file.jsFunction_getBytes();
			String url = webAccess.serveResource(fileName, data, MimeTypes.getContentType(data, fileName), "inline"); //$NON-NLS-1$
			webAccess.showURL(url, webClientTarget != null ? webClientTarget : "_blank", webClientTargetOptions, 0, true); //$NON-NLS-1$
			return true;
		}
		// not a browser client (headless): open it with the application of the operating system
		try
		{
			Desktop.getDesktop().open(file.getFile());
			return true;
		}
		catch (Exception ex)
		{
			Debug.error(ex);
			return false;
		}
	}

	/**
	 * Opens the given data as a file.
	 *
	 * The data will open as a file inside the browser - if supported (sent using "Content-disposition: inline" HTTP header).
	 *
	 * @param fileName the name of the file that should open with the given data. Can be null.
	 * @param data the file's binary content.
	 * @param mimeType can be left null, and is used for webclient only. Specify one of any valid mime types:
	 * https://developer.mozilla.org/en-US/docs/Properly_Configuring_Server_MIME_Types
	 * http://www.iana.org/assignments/media-types/media-types.xhtml
	 * http://www.w3.org/Protocols/rfc2616/rfc2616-sec3.html#sec3.7
	 *
	 * @return success status of the open operation
	 *
	 * @sample
	 * // read or generate pdf file bytes
	 * var bytes = plugins.file.readFile("c:/ExportedPdfs/13542.pdf");
	 *
	 * // mimeType variable can be left null
	 * var mimeType = 'application/pdf'
	 *
	 * if (!plugins.file.openFile("MonthlyStatistics.pdf", bytes, mimeType))
	 * 	application.output('Failed to open the file.');
	 *
	 * @since 7.3.1
	 */
	public boolean js_openFile(String fileName, byte[] data, String mimeType)
	{
		return js_openFile(fileName, data, mimeType, null, null);
	}

	/**
	 * @clonedesc {@link #js_openFile(String, byte[], String)}
	 *
	 * @param fileName the name of the file that should open with the given data. Can be null.
	 * @param data the file's binary content.
	 * @param mimeType can be left null, and is used for webclient only. Specify one of any valid mime types:
	 * https://developer.mozilla.org/en-US/docs/Properly_Configuring_Server_MIME_Types
	 * http://www.iana.org/assignments/media-types/media-types.xhtml
	 * http://www.w3.org/Protocols/rfc2616/rfc2616-sec3.html#sec3.7
	 * @param webClientTarget Target frame or named dialog/window. For example "_self" to open in the same browser window, "_blank" for another browser window. By default "_blank" is used.
	 * @param webClientTargetOptions window options used when a new browser window is to be shown; see browser JS 'window.open(...)' documentation.
	 *
	 * @return success status of the open operation
	 *
	 * @sample
	 * // read or generate pdf file bytes
	 * var bytes = plugins.file.readFile("c:/ExportedPdfs/13542.pdf");
	 *
	 * // mimeType variable can be left null
	 * var mimeType = 'application/pdf'
	 *
	 * if (!plugins.file.openFile("MonthlyStatistics.pdf", bytes, mimeType, "_self", null))
	 * 	application.output('Failed to open the file.');
	 *
	 * @since 7.3.1
	 */
	public boolean js_openFile(String fileName, byte[] data, String mimeType, String webClientTarget, String webClientTargetOptions)
	{
		IClientPluginAccess access = plugin.getClientPluginAccess();
		if (access instanceof IAllWebClientPluginAccess webAccess)
		{
			String name = (fileName == null ? "file.bin" : fileName); //$NON-NLS-1$
			String type = (mimeType == null) ? MimeTypes.getContentType(data, name) : mimeType.trim();
			String url = webAccess.serveResource(name, data, type, "inline"); //$NON-NLS-1$
			webAccess.showURL(url, webClientTarget != null ? webClientTarget : "_blank", webClientTargetOptions, 0, true); //$NON-NLS-1$
			return true;
		}
		// not a browser client (headless): write a temp file and open it with the application of the operating system
		try
		{
			String suffix, prefix;
			if (fileName != null)
			{
				int idx = fileName.lastIndexOf('.');
				if (idx >= 0)
				{
					suffix = fileName.substring(idx);
					prefix = fileName.substring(0, idx);
				}
				else
				{
					suffix = null;
					prefix = fileName;
				}
			}
			else
			{
				suffix = "bin"; //$NON-NLS-1$
				prefix = "file"; //$NON-NLS-1$
			}
			JSFile file = js_createTempFile(prefix, suffix);
			js_writeFile(file, data);

			Desktop.getDesktop().open(file.getFile());
			return true;
		}
		catch (Exception ex)
		{
			Debug.error(ex);
			return false;
		}
	}

	/**
	 * Read all content from a text file. If a file name is not specified, then a file selection dialog pops up for selecting a file. The encoding can be also specified. (Web Enabled only for a JSFile argument)
	 *
	 * @sample
	 * // Read content from a known text file.
	 * var txt = plugins.file.readTXTFile('story.txt');
	 * application.output(txt);
	 * // Read content from a text file selected from the file open dialog.
	 * var txtUnknown = plugins.file.readTXTFile();
	 * application.output(txtUnknown);
	 *
	 * @return the content of the selected text file as a String, or null if no file was selected.
	 */
	public String js_readTXTFile()
	{
		return js_readTXTFile((String)null, null);
	}

	/**
	 * @clonedesc js_readTXTFile()
	 * @sampleas js_readTXTFile()
	 *
	 * @param file JSFile.
	 *
	 * @return the content of the specified file path as a String, or null if the file is invalid.
	 */
	public String js_readTXTFile(JSFile file)
	{
		return js_readTXTFile(file, null);
	}

	/**
	 * @clonedesc js_readTXTFile()
	 * @sampleas js_readTXTFile()
	 *
	 * @param file the file path.
	 *
	 * @return the content of the specified file path as a String, or null if the file is invalid.
	 */
	public String js_readTXTFile(String file)
	{
		return js_readTXTFile(file, null);
	}

	/**
	 * @clonedesc js_readTXTFile()
	 * @sampleas js_readTXTFile()
	 *
	 * @param file JSFile.
	 * @param charsetname Charset name.
	 *
	 * @return the content of the specified file as a String, or null if the file is invalid.
	 */
	public String js_readTXTFile(JSFile file, String charsetname)
	{
		return readTXTFile(file, charsetname);
	}

	/**
	 * @clonedesc js_readTXTFile()
	 * @sampleas js_readTXTFile()
	 *
	 * @param file the file path.
	 * @param charsetname Charset name.
	 *
	 * @return the content of the specified file path as a String, or null if the file is invalid.
	 */
	public String js_readTXTFile(String file, String charsetname)
	{
		return readTXTFile(file, charsetname);
	}

	private String readTXTFile(Object file, String charsetname)
	{
		try
		{
			InputStream is;
			if (file instanceof JSFile && plugin.getClientPluginAccess() instanceof IAllWebClientPluginAccess)
			{
				// browser client: local, remote or uploaded file
				is = ((JSFile)file).getInputStream();
				if (is == null) return ""; //$NON-NLS-1$
			}
			else
			{
				// without an existing file there is nothing to read (the smart client showed a file open dialog here)
				File f = file != null ? getFileFromArg(file, true) : null;
				if (f == null || !f.isFile()) return null;
				is = new FileInputStream(f);
			}
			if (charsetname != null && charsetname.contains("UTF")) //$NON-NLS-1$
			{
				is = new BOMInputStream(is, false, ByteOrderMark.UTF_8, ByteOrderMark.UTF_16LE, ByteOrderMark.UTF_16BE, ByteOrderMark.UTF_32LE,
					ByteOrderMark.UTF_32BE);
			}
			return readTXTFile(charsetname, is);
		}
		catch (Exception e)
		{
			Debug.error(e);
			return null;
		}
	}

	/**
	 * @param args
	 * @param file
	 * @return
	 * @throws FileNotFoundException
	 * @throws IOException
	 */
	protected String readTXTFile(String encoding, InputStream file) throws FileNotFoundException, IOException
	{
		// the stream is always closed, also for an unknown encoding (an open file stays locked on Windows)
		try (InputStream in = file)
		{
			if (!isSupportedEncoding(encoding)) return null;//unknown enc.

			InputStreamReader reader = encoding != null ? new InputStreamReader(in, Charset.forName(encoding))
				: new InputStreamReader(in);//default char encoding

			StringBuilder sb = new StringBuilder();
			BufferedReader br = new BufferedReader(reader);
			String line;
			while ((line = br.readLine()) != null)
			{
				sb.append(line);
				sb.append('\n');
			}
			if (sb.length() > 0) sb.setLength(sb.length() - 1); // remove newline
			return sb.toString();
		}
	}

	/**
	 * Shows a file save dialog. File save is only supported in the SmartClient.
	 *
	 * @sample
	 * var file = plugins.file.showFileSaveDialog();
	 * application.output("you've selected file: " + file.getAbsolutePath());
	 *
	 * @return a JSFile instance representing the saved file, or null if no file was saved.
	 */
	@Deprecated
	@ServoyClientSupport(mc = false, wc = false, sc = true, ng = false)
	public JSFile js_showFileSaveDialog()
	{
		return js_showFileSaveDialog((String)null, null);
	}

	/**
	 * @clonedesc js_showFileSaveDialog()
	 * @sampleas js_showFileSaveDialog()
	 *
	 * @param fileNameDir JSFile to save.
	 *
	 * @return a JSFile instance representing the saved file, or null if no file was saved.
	 */
	@Deprecated
	@ServoyClientSupport(mc = false, wc = false, sc = true, ng = false)
	public JSFile js_showFileSaveDialog(JSFile fileNameDir)
	{
		return js_showFileSaveDialog(fileNameDir, null);
	}

	/**
	 * @clonedesc js_showFileSaveDialog()
	 * @sampleas js_showFileSaveDialog()
	 *
	 * @param fileNameDir File (give as file path) to save.
	 *
	 * @return a JSFile instance representing the saved file, or null if no file was saved.
	 */
	@Deprecated
	@ServoyClientSupport(mc = false, wc = false, sc = true, ng = false)
	public JSFile js_showFileSaveDialog(String fileNameDir)
	{
		return js_showFileSaveDialog(fileNameDir, null);
	}

	/**
	 * @clonedesc js_showFileSaveDialog()
	 * @sampleas js_showFileSaveDialog()
	 * @param fileNameDir JSFile to save
	 * @param title Dialog title.
	 *
	 * @return a JSFile instance representing the saved file, or null if no file was saved.
	 */
	@Deprecated
	@ServoyClientSupport(mc = false, wc = false, sc = true, ng = false)
	public JSFile js_showFileSaveDialog(JSFile fileNameDir, String title)
	{
		return showFileSaveDialog(fileNameDir, title);
	}

	/**
	 * @clonedesc js_showFileSaveDialog()
	 * @sampleas js_showFileSaveDialog()
	 * @param fileNameDir File to save (specified as file path)
	 * @param title Dialog title.
	 *
	 * @return a JSFile instance representing the saved file, or null if no file was saved.
	 */
	@Deprecated
	@ServoyClientSupport(mc = false, wc = false, sc = true, ng = false)
	public JSFile js_showFileSaveDialog(String fileNameDir, String title)
	{
		return showFileSaveDialog(fileNameDir, title);
	}

	private JSFile showFileSaveDialog(Object fileNameDir, String title)
	{
		// a modal file save dialog only existed in the smart client
		throw new UnsupportedMethodException("File save is only supported in the SmartClient (not in web or headless client)"); //$NON-NLS-1$
	}

	/**
	 * Shows a directory selector dialog.
	 *
	 * @sample
	 * var dir = plugins.file.showDirectorySelectDialog();
	 * application.output("you've selected folder: " + dir.getAbsolutePath());
	 *
	 * @return A `JSFile` object representing the selected directory, or null if no directory was selected.
	 */
	@ServoyClientSupport(ng = false, wc = false, sc = true)
	public JSFile js_showDirectorySelectDialog()
	{
		return js_showDirectorySelectDialog((String)null, null);
	}

	/**
	 * @clonedesc js_showDirectorySelectDialog()
	 * @sampleas js_showDirectorySelectDialog()
	 *
	 * @param directory Default directory as JSFile.
	 *
	 * @return a JSFile instance representing the selected directory, or null if no directory was selected.
	 */
	@ServoyClientSupport(ng = false, wc = false, sc = true)
	public JSFile js_showDirectorySelectDialog(JSFile directory)
	{
		return js_showDirectorySelectDialog(directory, null);
	}

	/**
	 * @clonedesc js_showDirectorySelectDialog()
	 * @sampleas js_showDirectorySelectDialog()
	 *
	 * @param directory Default directory as file path.
	 *
	 * @return a JSFile instance representing the selected directory, or null if no directory was selected.
	 */
	@ServoyClientSupport(ng = false, wc = false, sc = true)
	public JSFile js_showDirectorySelectDialog(String directory)
	{
		return js_showDirectorySelectDialog(directory, null);
	}

	/**
	 * @clonedesc js_showDirectorySelectDialog()
	 * @sampleas js_showDirectorySelectDialog()
	 *
	 * @param directory Default directory as JSFile.
	 * @param title Dialog title.
	 *
	 * @return a JSFile instance representing the selected directory, or null if no directory was selected.
	 */
	@ServoyClientSupport(ng = false, wc = false, sc = true)
	public JSFile js_showDirectorySelectDialog(JSFile directory, String title)
	{
		return showDirectorySelectDialog(directory, title);
	}

	/**
	 * @clonedesc js_showDirectorySelectDialog()
	 * @sampleas js_showDirectorySelectDialog()
	 *
	 * @param directory Default directory as file path.
	 * @param title Dialog title.
	 *
	 * @return a JSFile instance representing the selected directory, or null if no directory was selected.
	 */
	@ServoyClientSupport(ng = false, wc = false, sc = true)
	public JSFile js_showDirectorySelectDialog(String directory, String title)
	{
		return showDirectorySelectDialog(directory, title);
	}

	private JSFile showDirectorySelectDialog(Object directory, String title)
	{
		// a modal directory selection dialog only existed in the smart client
		throw new UnsupportedMethodException("Directory selection is only supported in the SmartClient (not in web or headless client)"); //$NON-NLS-1$
	}

	/**
	 * Reads all or part of the content from a binary file. If a file name is not specified, then a file selection dialog pops up for selecting a file. (Web Enabled only for a JSFile argument)
	 *
	 * @sample
	 * // Read all content from the file.
	 * var bytes = plugins.file.readFile('big.jpg');
	 * application.output('file size: ' + bytes.length);
	 * // Read only the first 1KB from the file.
	 * var bytesPartial = plugins.file.readFile('big.jpg', 1024);
	 * application.output('partial file size: ' + bytesPartial.length);
	 * // Read all content from a file selected from the file open dialog.
	 * var bytesUnknownFile = plugins.file.readFile();
	 * application.output('unknown file size: ' + bytesUnknownFile.length);
	 *
	 * @return the content of the selected binary file as a byte array, or null if no file is selected or an error occurs.
	 *
	 */
	public byte[] js_readFile()
	{
		return js_readFile((String)null, -1);
	}

	/**
	 * @clonedesc js_readFile()
	 * @sampleas js_readFile()
	 *
	 * @param file JSFile.
	 *
	 * @return the content of the specified binary file as a byte array, or null if the file cannot be read or an error occurs.
	 */
	public byte[] js_readFile(JSFile file)
	{
		return js_readFile(file, -1);
	}

	/**
	 * @clonedesc js_readFile()
	 * @sampleas js_readFile()
	 *
	 * @param file the file path.
	 *
	 * @return the content of the binary file located at the specified file path as a byte array, or null if the file cannot be read or an error occurs.
	 */
	public byte[] js_readFile(String file)
	{
		return js_readFile(file, -1);
	}

	/**
	 * @clonedesc js_readFile()
	 * @sampleas js_readFile()
	 *
	 * @param file JSFile.
	 * @param size Number of bytes to read.
	 *
	 * @return a byte array containing up to the specified number of bytes from the given binary file, or null if the file cannot be read or an error occurs.
	 */
	public byte[] js_readFile(JSFile file, long size)
	{
		return readFile(file, size);
	}

	/**
	 * @clonedesc js_readFile()
	 * @sampleas js_readFile()
	 *
	 * @param file the file path.
	 * @param size Number of bytes to read.
	 *
	 * @return a byte array containing up to the specified number of bytes from the binary file located at the given file path, or null if the file cannot be read or an error occurs.
	 */
	public byte[] js_readFile(String file, long size)
	{
		return readFile(file, size);
	}

	private byte[] readFile(Object file, long size)
	{
		// browser client: local, remote or uploaded file; size is honoured for all of them (SVY-21865)
		if (file instanceof JSFile && plugin.getClientPluginAccess() instanceof IAllWebClientPluginAccess)
		{
			JSFile jsFile = (JSFile)file;
			File backingFile = jsFile.getFile();
			// a file on disk (local or remote) can be read partially, without loading everything in memory
			if (backingFile != null && backingFile.isFile())
			{
				return Utils.readFile(backingFile, size);
			}
			// an upload without a backing file only has its bytes, cut them to size (same semantics as Utils.readFile)
			byte[] bytes = jsFile.jsFunction_getBytes();
			if (bytes != null && size >= 0 && size < bytes.length)
			{
				return Arrays.copyOf(bytes, (int)size);
			}
			return bytes;
		}

		// without an existing file there is nothing to read (the smart client showed a file open dialog here)
		File f = file != null ? getFileFromArg(file, true) : null;
		if (f == null || !f.isFile()) return null;
		return Utils.readFile(f, size);
	}

	public Class< ? >[] getAllReturnedTypes()
	{
		return new Class[] { JSFile.class, JSProgressMonitor.class };
	}


	/**
	 * Appends a string given in parameter to a file, using default platform encoding.
	 *
	 * @sample
	 * // append some text to a text file:
	 * 	var ok = plugins.file.appendToTXTFile('myTextFile.txt', '\nMy fantastic new line of text\n');
	 *
	 * @since Servoy 5.2
	 *
	 * @param file a local {@link JSFile}
	 * @param text the text to append to the file
	 * @return true if appending worked
	 */
	public boolean js_appendToTXTFile(JSFile file, String text)
	{
		return js_appendToTXTFile(file, text, null);
	}

	/**
	 * @clonedesc js_appendToTXTFile(JSFile,String)
	 * @sampleas js_appendToTXTFile(JSFile,String)
	 *
	 * @since Servoy 5.2
	 *
	 * @param file the file path as a String
	 * @param text the text to append to the file
	 * @return true if appending worked
	 */
	public boolean js_appendToTXTFile(String file, String text)
	{
		return js_appendToTXTFile(file, text, null);
	}

	/**
	 * Appends a string given in parameter to a file, using the specified encoding.
	 *
	 * @sampleas js_appendToTXTFile(JSFile, String)
	 *
	 * @since Servoy 5.2
	 *
	 * @param file a local {@link JSFile}
	 * @param text the text to append to the file
	 * @param encoding the encoding to use
	 *
	 * @return true if appending worked
	 */
	public boolean js_appendToTXTFile(JSFile file, String text, String encoding)
	{
		return appendToTXTFile(file, text, encoding);
	}

	/**
	 * @clonedesc js_appendToTXTFile(JSFile,String,String)
	 * @sampleas js_appendToTXTFile(JSFile,String,String)
	 *
	 * @param file the file path as a String
	 * @param text the text to append to the file
	 * @param encoding the encoding to use
	 *
	 * @return true if the text is successfully appended to the file located at the specified file path using the given encoding; false otherwise.
	 */
	public boolean js_appendToTXTFile(String file, String text, String encoding)
	{
		return appendToTXTFile(file, text, encoding);
	}

	@SuppressWarnings("nls")
	private boolean appendToTXTFile(Object file, String text, String encoding)
	{
		// check before the file is opened, opening it creates a missing file
		if (text != null && isSupportedEncoding(encoding))
		{
			try
			{
				File f = getFileFromArg(file, true);
				// without a file there is nothing to append to (the smart client showed a file save dialog here)
				if (f == null) return false;
				FileOutputStream fos = new FileOutputStream(f, true);
				try
				{
					return writeToOutputStream(fos, text.replaceAll("\\n", LF), encoding);
				}
				finally
				{
					fos.close();
				}
			}
			catch (final Exception ex)
			{
				Debug.error(ex);
			}
		}
		return false;
	}

	/**
	 * Convenience return to get a JSFile representation of a server file based on its path.
	 *
	 * @sample
	 * var f = plugins.file.convertToRemoteJSFile('/story.txt');
	 * if (f && f.canRead())
	 * 	application.output('File can be read.');
	 *
	 * @since Servoy 5.2
	 *
	 * @param path the path representing a file on the server (should start with "/")
	 * @return the {@link JSFile}
	 */
	@SuppressWarnings("nls")
	public JSFile js_convertToRemoteJSFile(final String path)
	{
		if (path == null)
		{
			throw new IllegalArgumentException("Server path cannot be null");
		}
		if (path.charAt(0) != '/')
		{
			throw new IllegalArgumentException("Remote path should start with '/'");
		}
		try
		{
			File mainFolder = getDefaultFolder(plugin.getClientPluginAccess().getClientID());
			return new JSFile(new RemoteFile(FilePluginUtils.resolveInside(mainFolder, path), mainFolder, plugin.getClientPluginAccess()),
				plugin.getClientPluginAccess());
		}
		catch (SecurityException se)
		{
			throw se;
		}
		catch (Exception ex)
		{
			Debug.error(ex);
		}
		return null;
	}

	/**
	 * Returns an array of JSFile instances corresponding to content of the specified folder on the server side. The content can be filtered by optional name filter(s), by type, by visibility and by lock status.
	 *
	 * @sample
	 * // retrieves an array of files located on the server side inside the default upload folder:
	 * var files = plugins.file.getRemoteFolderContents(plugins.file.convertToRemoteJSFile('/'), '.txt');
	 *
	 * @since Servoy 5.2.1
	 *
	 * @param targetFolder
	 * @return the array of file names
	 */
	public JSFile[] js_getRemoteFolderContents(JSFile targetFolder)
	{
		return js_getRemoteFolderContents(targetFolder, null, AbstractFile.ALL_INTEGER, AbstractFile.ALL_INTEGER, AbstractFile.ALL_INTEGER);
	}

	/**
	 * Returns an array of JSFile instances corresponding to content of the specified folder on the server side. The content can be filtered by optional name filter(s), by type, by visibility and by lock status.
	 *
	 * @sample
	 * // retrieves an array of files located on the server side inside the default upload folder:
	 * var files = plugins.file.getRemoteFolderContents('/', '.txt');
	 *
	 * @since Servoy 5.2.1
	 *
	 * @param targetFolder
	 * @return the array of file names
	 */
	public JSFile[] js_getRemoteFolderContents(String targetFolder)
	{
		return js_getRemoteFolderContents(targetFolder, null, AbstractFile.ALL_INTEGER, AbstractFile.ALL_INTEGER, AbstractFile.ALL_INTEGER);
	}

	/**
	 * @clonedesc js_getRemoteFolderContents(JSFile)
	 * @sampleas js_getRemoteFolderContents(JSFile)
	 * @param targetFolder Folder as JSFile object.
	 * @param fileFilter Filter or array of filters for files in folder.
	 * @return the array of file names
	 */
	public JSFile[] js_getRemoteFolderContents(JSFile targetFolder, Object fileFilter)
	{
		return js_getRemoteFolderContents(targetFolder, fileFilter, AbstractFile.ALL_INTEGER, AbstractFile.ALL_INTEGER, AbstractFile.ALL_INTEGER);
	}

	/**
	 * @clonedesc js_getRemoteFolderContents(String)
	 * @sampleas js_getRemoteFolderContents(String)
	 * @param targetFolder Folder path.
	 * @param fileFilter Filter or array of filters for files in folder.
	 * @return the array of file names
	 */
	public JSFile[] js_getRemoteFolderContents(String targetFolder, Object fileFilter)
	{
		return js_getRemoteFolderContents(targetFolder, fileFilter, AbstractFile.ALL_INTEGER, AbstractFile.ALL_INTEGER, AbstractFile.ALL_INTEGER);
	}

	/**
	 * @clonedesc js_getRemoteFolderContents(JSFile)
	 * @sampleas js_getRemoteFolderContents(JSFile)
	 * @param targetFolder Folder as JSFile object.
	 * @param fileFilter Filter or array of filters for files in folder.
	 * @param fileOption 1=files, 2=dirs
	 * @return the array of file names
	 */
	public JSFile[] js_getRemoteFolderContents(JSFile targetFolder, Object fileFilter, Number fileOption)
	{
		return js_getRemoteFolderContents(targetFolder, fileFilter, fileOption, AbstractFile.ALL_INTEGER, AbstractFile.ALL_INTEGER);
	}

	/**
	 * @clonedesc js_getRemoteFolderContents(String)
	 * @sampleas js_getRemoteFolderContents(String)
	 * @param targetFolder Folder path.
	 * @param fileFilter Filter or array of filters for files in folder.
	 * @param fileOption 1=files, 2=dirs
	 * @return the array of file names
	 */
	public JSFile[] js_getRemoteFolderContents(String targetFolder, Object fileFilter, Number fileOption)
	{
		return js_getRemoteFolderContents(targetFolder, fileFilter, fileOption, AbstractFile.ALL_INTEGER, AbstractFile.ALL_INTEGER);
	}

	/**
	 * @clonedesc js_getRemoteFolderContents(JSFile)
	 * @sampleas js_getRemoteFolderContents(JSFile)
	 * @param targetFolder Folder as JSFile object.
	 * @param fileFilter Filter or array of filters for files in folder.
	 * @param fileOption 1=files, 2=dirs
	 * @param visibleOption 1=visible, 2=nonvisible
	 * @return the array of file names
	 */
	public JSFile[] js_getRemoteFolderContents(JSFile targetFolder, Object fileFilter, Number fileOption, Number visibleOption)
	{
		return js_getRemoteFolderContents(targetFolder, fileFilter, fileOption, visibleOption, AbstractFile.ALL_INTEGER);
	}

	/**
	 * @clonedesc js_getRemoteFolderContents(String)
	 * @sampleas js_getRemoteFolderContents(String)
	 * @param targetFolder Folder path.
	 * @param fileFilter Filter or array of filters for files in folder.
	 * @param fileOption 1=files, 2=dirs
	 * @param visibleOption 1=visible, 2=nonvisible
	 * @return the array of file names
	 */
	public JSFile[] js_getRemoteFolderContents(String targetFolder, Object fileFilter, Number fileOption, Number visibleOption)
	{
		return js_getRemoteFolderContents(targetFolder, fileFilter, fileOption, visibleOption, AbstractFile.ALL_INTEGER);
	}

	/**
	 * @clonedesc js_getRemoteFolderContents(JSFile)
	 * @sampleas js_getRemoteFolderContents(JSFile)
	 * @param targetFolder Folder as JSFile object.
	 * @param fileFilter Filter or array of filters for files in folder.
	 * @param fileOption 1=files, 2=dirs
	 * @param visibleOption 1=visible, 2=nonvisible
	 * @param lockedOption 1=locked, 2=nonlocked
	 * @return the array of file names
	 */
	public JSFile[] js_getRemoteFolderContents(JSFile targetFolder, Object fileFilter, Number fileOption, Number visibleOption, Number lockedOption)
	{
		return getRemoteFolderContents(targetFolder, fileFilter, fileOption, visibleOption, lockedOption);
	}

	/**
	 * @clonedesc js_getRemoteFolderContents(String)
	 * @sampleas js_getRemoteFolderContents(String)
	 * @param targetFolder Folder path.
	 * @param fileFilter Filter or array of filters for files in folder.
	 * @param fileOption 1=files, 2=dirs
	 * @param visibleOption 1=visible, 2=nonvisible
	 * @param lockedOption 1=locked, 2=nonlocked
	 * @return the array of file names
	 */
	public JSFile[] js_getRemoteFolderContents(String targetFolder, Object fileFilter, Number fileOption, Number visibleOption, Number lockedOption)
	{
		return getRemoteFolderContents(targetFolder, fileFilter, fileOption, visibleOption, lockedOption);
	}

	@SuppressWarnings("nls")
	private JSFile[] getRemoteFolderContents(Object targetFolder, Object fileFilter, Number fileOption, Number visibleOption, Number lockedOption)
	{
		final int _fileOption = getNumberAsInt(fileOption, AbstractFile.ALL);
		final int _visibleOption = getNumberAsInt(visibleOption, AbstractFile.ALL);
		final int _lockedOption = getNumberAsInt(lockedOption, AbstractFile.ALL);

		if (targetFolder == null) return EMPTY;

		String[] fileFilterA = null;
		if (fileFilter != null)
		{
			if (fileFilter instanceof String[])
			{
				fileFilterA = (String[])fileFilter;
				for (int i = 0; i < fileFilterA.length; i++)
				{
					fileFilterA[i] = fileFilterA[i].toLowerCase();
				}
			}
			else
			{
				fileFilterA = new String[] { fileFilter.toString().toLowerCase() };
			}
		}

		RemoteFile remoteFile = null;
		File mainFolder = null;
		try
		{
			mainFolder = getDefaultFolder(plugin.getClientPluginAccess().getClientID());
		}
		catch (Exception e)
		{
			Debug.error(e);
		}
		if (targetFolder instanceof JSFile)
		{
			IAbstractFile abstractFile = ((JSFile)targetFolder).getAbstractFile();
			if (abstractFile instanceof RemoteFile)
			{
				remoteFile = (RemoteFile)abstractFile;
			}
			else
			{
				throw new IllegalArgumentException("Local file path doesn't make sense for the getRemoteDirList method");
			}
		}
		else
		{
			// throws SecurityException when outside of the default folder (not inside a try/catch, so it reaches the script)
			remoteFile = new RemoteFile(FilePluginUtils.resolveInside(mainFolder, targetFolder.toString()), mainFolder, plugin.getClientPluginAccess());
		}
		try
		{
			final RemoteFile[] remoteList = remoteFile.getFolderContent(fileFilterA, _fileOption, _visibleOption,
				_lockedOption);
			if (remoteList != null)
			{
				final JSFile[] files = new JSFile[remoteList.length];
				for (int i = 0; i < files.length; i++)
				{
					files[i] = new JSFile(remoteList[i], plugin.getClientPluginAccess());
				}
				return files;
			}
			else
			{
				return EMPTY;
			}

		}
		catch (SecurityException se)
		{
			// must reach the script
			throw se;
		}
		catch (Exception ex)
		{
			Debug.error(ex);
		}

		return null;
	}

	/**
	 * Retrieves an array of files/folders from the server
	 *
	 * @deprecated Replaced by {@link #getRemoteFolderContents(Object[])}.
	 *
	 * @since Servoy 5.2
	 *
	 * @param serverPath the path of a remote directory (relative to the defaultFolder)
	 *
	 * @return the array of file names
	 */
	@Deprecated
	public JSFile[] js_getRemoteList(final Object serverPath)
	{
		return js_getRemoteList(serverPath, false);
	}

	/**
	 * Retrieves an array of files/folders from the server
	 *
	 * @deprecated Replaced by {@link #getRemoteFolderContents(Object[])}.
	 *
	 * @since Servoy 5.2
	 *
	 * @param serverPath a {@link JSFile} or String with the path of a remote directory (relative to the defaultFolder)
	 * @param filesOnly if true only files will be retrieve, if false, files and folders will be retrieved
	 *
	 * @return the array of file names
	 */
	@Deprecated
	public JSFile[] js_getRemoteList(final Object serverPath, final boolean filesOnly)
	{
		final int fileOption = (filesOnly) ? AbstractFile.FILES : AbstractFile.ALL;
		return getRemoteFolderContents(serverPath, null, (new Integer(fileOption)), AbstractFile.ALL_INTEGER, AbstractFile.ALL_INTEGER);
	}

	/**
	 * Overloaded method, only defines file(s) to be streamed
	 *
	 * @since Servoy 5.2
	 *
	 * @sample
	 * // send one file:
	 * var file = plugins.file.showFileOpenDialog( 1, null, false, null, null, 'Choose a file to transfer' );
	 * if (file) {
	 * 	plugins.file.streamFilesToServer( file, callbackFunction );
	 * }
	 * //plugins.file.streamFilesToServer( 'servoy.txt', callbackFunction );
	 *
	 * // send an array of files:
	 * var folder = plugins.file.showDirectorySelectDialog();
	 * if (folder) {
	 * 	var files = plugins.file.getFolderContents(folder);
	 * 	if (files) {
	 * 		var monitor = plugins.file.streamFilesToServer( files, callbackFunction );
	 * 	}
	 * }
	 * // var files = new Array()
	 * // files[0] = 'file1.txt';
	 * // files[1] = 'file2.txt';
	 * // var monitor = plugins.file.streamFilesToServer( files, callbackFunction );
	 *
	 * @param files file(s) to be streamed (can be a String path or a {@link JSFile}) or an Array of these
	 * @return a {@link JSProgressMonitor} object to allow client to subscribe to progress notifications
	 */
	@Deprecated
	public JSProgressMonitor js_streamFilesToServer(final Object files)
	{
		return js_streamFilesToServer(files, null, null);
	}

	/**
	 * Overloaded method, defines file(s) to be streamed and a callback function
	 *
	 * @since Servoy 5.2
	 *
	 * @sampleas js_streamFilesToServer(Object)
	 *
	 * @param files file(s) to be streamed (can be a String path or a {@link JSFile}) or an Array of these
	 * @param serverFiles can be a JSFile or JSFile[], a String or String[], representing the file name(s) to use on the server
	 * @return a {@link JSProgressMonitor} object to allow client to subscribe to progress notifications
	 */
	@Deprecated
	public JSProgressMonitor js_streamFilesToServer(final Object files, final Object serverFiles)
	{
		return js_streamFilesToServer(files, serverFiles, null);
	}

	/**
	 * Overloaded method, defines file(s) to be streamed and a callback function
	 *
	 * @since Servoy 5.2
	 *
	 * @sampleas js_streamFilesToServer(Object)
	 *
	 * @param files file(s) to be streamed (can be a String path or a {@link JSFile}) or an Array of these
	 * @param callback the {@link Function} to be called back at the end of the process (for every file); the callback function is invoked with argument the filename that was transfered; an extra second exception parameter can be given if an exception occured
	 * @return a {@link JSProgressMonitor} object to allow client to subscribe to progress notifications
	 */
	@Deprecated
	public JSProgressMonitor js_streamFilesToServer(final Object files, final Function callback)
	{
		return js_streamFilesToServer(files, null, callback);
	}

	/**
	 * Overloaded method, defines file(s) to be streamed, a callback function and file name(s) to use on the server
	 *
	 * @since Servoy 5.2
	 *
	 * @sampleas js_streamFilesToServer(Object)
	 *
	 * @param files file(s) to be streamed (can be a String path or a {@link JSFile}) or an Array of these)
	 * @param serverFiles can be a JSFile or JSFile[], a String or String[], representing the file name(s) to use on the server
	 * @param callback the {@link Function} to be called back at the end of the process (for every file); the callback function is invoked with argument the filename that was transfered; an extra second exception parameter can be given if an exception occured
	 * @return a {@link JSProgressMonitor} object to allow client to subscribe to progress notifications
	 */
	@Deprecated
	@SuppressWarnings("nls")
	public JSProgressMonitor js_streamFilesToServer(final Object files, final Object serverFiles, final Function callback)
	{
		// the client code already runs on the server: the files are copied into the default upload folder right away
		if (files != null)
		{
			// first get the default upload location (canonical path on the server):
			final String defaultLocation = js_getDefaultUploadLocation();
			if (defaultLocation != null)
			{
				final File serverFolder = new File(defaultLocation);
				final FunctionDefinition function = (callback == null) ? null : new FunctionDefinition(callback);

				final Object[] fileObjects = unwrap(files);
				final Object[] serverObjects = unwrap(serverFiles);

				if (fileObjects != null)
				{
					for (int i = 0; i < fileObjects.length; i++)
					{
						InputStream is = null;
						OutputStream os = null;
						Exception ex = null;
						File dest = null;
						try
						{
							// tries to retrieve an inputStream from the IUploadData:
							is = ((JSFile)fileObjects[i]).getAbstractFile().getInputStream();
							if (is != null)
							{
								String serverFileName = null;
								if (serverObjects != null && i < serverObjects.length)
								{
									if (serverObjects[i] instanceof JSFile)
									{
										JSFile jsFile = (JSFile)serverObjects[i];
										IAbstractFile abstractFile = jsFile.getAbstractFile();
										if (abstractFile instanceof RemoteFile)
										{
											// keep the folder of the remote file (path relative to the default folder, starting with '/'), like the String form
											serverFileName = ((RemoteFile)abstractFile).getAbsolutePath();
										}
										else
										{
											serverFileName = extractName(abstractFile.getName());
										}
									}
									else
									{
										serverFileName = serverObjects[i].toString();
										FilePluginUtils.filePathCheck(serverFileName);
									}
								}
								else
								{
									// no server file or server file name was provided, so create a default one:
									serverFileName = "/" + extractName(((JSFile)fileObjects[i]).getAbstractFile().getName());
								}
								// serverFileName can point to a folder or a file:
								String clientFileName = extractName(serverFileName);
								if (clientFileName.indexOf('.') < 0)
								{ // no extension, we assume it's a folder:
									if (serverFileName.charAt(serverFileName.length() - 1) != '/')
									{
										serverFileName += "/";
									}
									serverFileName += extractName(((JSFile)fileObjects[i]).getAbstractFile().getName());
								}
								// prevents case where serverFileName contains "../" in its path (or goes through a symbolic link pointing outside):
								// throws a SecurityException, nothing is created before this check
								dest = FilePluginUtils.resolveInside(serverFolder, serverFileName);
								if (!dest.exists())
								{
									// doesn't exist? try creating the folder hierarchy:
									dest.getParentFile().mkdirs();
								}
								if ((dest.exists() && dest.canWrite()) || dest.createNewFile())
								{
									os = new BufferedOutputStream(new FileOutputStream(dest));

									final byte[] buffer = new byte[CHUNK_BUFFER_SIZE];
									int read;
									while ((read = is.read(buffer)) != -1)
									{
										os.write(buffer, 0, read);
									}
									os.flush();
								}
							}
						}
						catch (final IOException e)
						{
							Debug.error(e);
							ex = e;
						}
						finally
						{
							if (is != null)
							{
								try
								{
									is.close();
								}
								catch (final IOException e)
								{
								}
							}
							if (os != null)
							{
								try
								{
									os.close();
								}
								catch (final IOException e)
								{
								}
							}
							if (function != null)
							{
								try
								{
									final JSFile returnedFile = (dest == null) ? null
										: new JSFile(new RemoteFile(dest, getDefaultFolder(plugin.getClientPluginAccess().getClientID()),
											plugin.getClientPluginAccess()), plugin.getClientPluginAccess());
									function.execute(plugin.getClientPluginAccess(), new Object[] { returnedFile, ex }, true);
								}
								catch (final Exception e)
								{
									Debug.error(e);
								}
							}
						}
					}
				}
			}
		}
		return null; // no JSProgressMonitor since there will be no Thread
	}

	/**
	 * Stream 1 or more files from the server to the client.
	 *
	 * @since Servoy 5.2
	 *
	 * @sample
	 * // transfer all the files of a chosen server folder to a directory on the client
	 * var dir = plugins.file.showDirectorySelectDialog();
	 * if (dir) {
	 * 	var list = plugins.file.getRemoteFolderContents('/images/user1/', null, 1);
	 * 	if (list) {
	 * 		var monitor = plugins.file.streamFilesFromServer(dir, list, callbackFunction);
	 * 	}
	 * }
	 *
	 * // transfer one file on the client
	 * var monitor = plugins.file.streamFilesFromServer('/path/to/file', 'path/to/serverFile', callbackFunction);
	 *
	 * // transfer an array of serverFiles to an array of files on the client
	 * var files = new Array();
	 * files[0] = '/path/to/file1';
	 * files[1] = '/path/to/file2';
	 * var serverFiles = new Array();
	 * serverFiles[0] = '/path/to/serverFile1';
	 * serverFiles[1] = '/path/to/serverFile2';
	 * var monitor = plugins.file.streamFilesFromServer(files, serverFiles, callbackFunction);
	 *
	 * @param files file(s) to be streamed into (can be a String path a {@link JSFile}) or an Array of these
	 * @param serverFiles the files on the server that will be transfered to the client, can be a String or a String[]
	 * @return a {@link JSProgressMonitor} object to allow client to subscribe to progress notifications
	 */
	@Deprecated
	public JSProgressMonitor js_streamFilesFromServer(final Object files, final Object serverFiles)
	{
		return js_streamFilesFromServer(files, serverFiles, null);
	}

	/**
	 * Stream 1 or more files from the server to the client, the callback method is invoked after every file, with as argument
	 * the filename that was transfered. An extra second exception parameter can be given if an exception did occur.
	 *
	 * @since Servoy 5.2
	 *
	 * @sampleas js_streamFilesFromServer(Object, Object)
	 *
	 * @param files file(s) to be streamed into (can be a String path or a {@link JSFile}) or an Array of these
	 * @param serverFiles the files on the server that will be transfered to the client, can be a JSFile or JSFile[], a String or String[]
	 * @param callback the {@link Function} to be called back at the end of the process (for every file); the callback function is invoked with argument the filename that was transfered; an extra second exception parameter can be given if an exception occured
	 * @return a {@link JSProgressMonitor} object to allow client to subscribe to progress notifications
	 */
	@Deprecated
	@SuppressWarnings("nls")
	public JSProgressMonitor js_streamFilesFromServer(final Object files, final Object serverFiles, final Function callback)
	{
		if (files != null && serverFiles != null)
		{
			final Object[] fileObjects = unwrap(files);
			final Object[] serverObjects = unwrap(serverFiles);
			if (fileObjects != null && serverObjects != null && serverObjects.length > 0)
			{
				final File firstFile = getFileFromArg(fileObjects[0], true);
				if (fileObjects.length != serverObjects.length)
				{
					// we may have a folder, but then it must be a single argument:
					if (fileObjects.length == 1)
					{
						if (!firstFile.isDirectory())
						{
							throw new IllegalArgumentException(
								"The first argument must represent an existing folder or an array of files to receive the server files.");
						}
					}
					else
					{
						throw new IllegalArgumentException("The number of files on the client side and on the server side don't match.");
					}
				}
				// the FunctionDefinition is only created once for all files:
				final FunctionDefinition function = (callback == null) ? null : new FunctionDefinition(callback);
				final File[] filesToBeStreamed = new File[serverObjects.length];
				long totalBytes = 0;

				try
				{
					final String clientId = plugin.getClientPluginAccess().getClientID();
					final RemoteFile[] remoteFiles = new RemoteFile[serverObjects.length];
					if (serverObjects[0] instanceof JSFile)
					{
						for (int i = 0; i < serverObjects.length; i++)
						{
							Object serverFile = serverObjects[i];
							if (serverFile != null)
							{
								IAbstractFile abstractFile = ((JSFile)serverFile).getAbstractFile();
								if (abstractFile instanceof RemoteFile)
								{
									remoteFiles[i] = (RemoteFile)abstractFile;
								}
								else
								{
									throw new IllegalArgumentException("Wrong file type provided: the JSFile to transfer must be a remote file!");
								}
							}
							if (remoteFiles[i] != null)
							{
								totalBytes += remoteFiles[i].size();
								// we can have a related local file, else a folder has been provided, thus we create a related local file to receive the transfer:
								filesToBeStreamed[i] = (i < fileObjects.length && !firstFile.isDirectory()) ? getFileFromArg(fileObjects[i], true)
									: new File(firstFile, remoteFiles[i].getName());
							}
						}
					}
					else
					{
						File mainFolder = getDefaultFolder(plugin.getClientPluginAccess().getClientID());
						for (int i = 0; i < serverObjects.length; i++)
						{
							remoteFiles[i] = new RemoteFile(FilePluginUtils.resolveInside(mainFolder, serverObjects[i].toString()), mainFolder,
								plugin.getClientPluginAccess());
							totalBytes += remoteFiles[i].size();
							filesToBeStreamed[i] = (i < fileObjects.length && !firstFile.isDirectory()) ? getFileFromArg(fileObjects[i], true)
								: new File(firstFile, remoteFiles[i].getName());
						}
					}
					JSProgressMonitor progressMonitor = new JSProgressMonitor(this, totalBytes, remoteFiles.length);
					plugin.getClientPluginAccess().getExecutor().execute(
						new FromServerWorker(filesToBeStreamed, remoteFiles, function, progressMonitor));
					return progressMonitor;
				}
				catch (SecurityException se)
				{
					// must reach the script
					throw se;
				}
				catch (Exception ex)
				{
					Debug.error(ex);
				}
			}
		}
		return null;
	}

	/**
	 * The name of a path (its last part), for both / and \\ separators.
	 */
	private static String extractName(String path)
	{
		String out = path;
		if (out != null)
		{
			out = out.replace('\\', '/');
			String[] tokens = out.split("/"); //$NON-NLS-1$
			out = tokens[tokens.length - 1];
		}
		return out;
	}

	protected File getDefaultFolder(String clientID) throws Exception
	{
		IFileService service = (IFileService)plugin.getClientPluginAccess().getRemoteService(IFileService.class.getName());
		return service.getDefaultFolder(clientID);
	}

	/**
	 * Utility method to unwrap a given object to Object[] array
	 * @since Servoy 5.2
	 *
	 * @param f The object to unwrap
	 * @return The Object[] array
	 */
	protected Object[] unwrap(Object f)
	{
		Object[] files = null;
		if (f != null)
		{
			if (f instanceof NativeArray)
			{
				files = (Object[])((NativeArray)f).unwrap();
			}
			else if (f instanceof Object[])
			{
				return (Object[])f;
			}
			else
			{
				files = new Object[] { f };
			}
		}
		return files;

	}

	/**
	 * Schedule a JSProgressMonitor to be run at fixed interval
	 *
	 * @param monitor the {@link JSProgressMonitor} to schedule
	 * @param interval the interval (in seconds) to run the callback
	 */
	public void scheduleMonitor(final JSProgressMonitor monitor, final float interval)
	{
		long delay = Math.round(interval * 1000);
		timer.scheduleAtFixedRate(monitor, 0L, delay);
	}


	/**
	 * Callback a Servoy {@link Function} passing a JSProgressMonitor
	 *
	 * @param monitor the {@link JSProgressMonitor} to return to the client
	 * @param function the client {@link FunctionDefinition} of a Servoy {@link Function} to callback
	 */
	public void callbackProgress(final JSProgressMonitor monitor, final FunctionDefinition function)
	{
		if (function != null)
		{
			function.executeAsync(plugin.getClientPluginAccess(), new Object[] { monitor });
		}
	}

	/**
	 * Returns the default upload location path of the server.
	 *
	 * @sample
	 * // get the (server-side) default upload location path:
	 * var serverPath = plugins.file.getDefaultUploadLocation();
	 *
	 * @return the location as canonical path
	 */
	public String js_getDefaultUploadLocation()
	{
		try
		{
			final File mainFolder = getDefaultFolder(plugin.getClientPluginAccess().getClientID());
			return (mainFolder == null) ? null : mainFolder.getCanonicalPath();
		}
		catch (final Exception ex)
		{
			Debug.error(ex);
		}
		return null;
	}

	/**
	 * Sets the maximum allowed file size for uploads in KB.
	 * Defaults to servoy.webclient.maxuploadsize parameter from Admin page if the value is set to 0;
	 *
	 * This sets the maximum file size uploads for the file plugin showFileOpenDialog but also for the file upload component.
	 *
	 * @sample
	 * // set maximum file size to 10 MB
	 * plugins.file.setMaxUploadFileSize(10000);
	 *
	 * // remove size limit, fallback to the admin page property
	 * plugins.file.setMaxUploadFileSize(0);
	 *
	 * @param size the maximum file size in KB;
	 * 		0 tis will use the default size from the admin page (servoy.webclient.maxuploadsize)
	 * 		> 0 max file size for upload (kb) overwriting the admin page value.
	 */
	@JSFunction
	@ServoyClientSupport(ng = true, wc = true, sc = true)
	public void setMaxUploadFileSize(long size)
	{
		plugin.getClientPluginAccess().getRuntimeProperties().put("servoy.runtime.maxuploadfilesize", Long.valueOf(size)); //$NON-NLS-1$
	}

	/**
	 * Returns the maximum allowed file size for uploads in KB.
	 * Defaults to servoy.webclient.maxuploadsize parameter from Admin page
	 * If this return 0 then this means there is no maximum set.
	 *
	 * @sample
	 * // get the current maximum file size
	 * var maxSize = plugins.file.getMaxUploadFileSize();
	 * application.output("Maximum file size: " + maxSize + " KB");
	 *
	 * @return the maximum file size in KB
	 */
	@SuppressWarnings("nls")
	@JSFunction
	@ServoyClientSupport(ng = true, wc = true, sc = true)
	public long getMaxUploadFileSize()
	{
		Object runtimeSize = plugin.getClientPluginAccess().getRuntimeProperties().get("servoy.runtime.maxuploadfilesize");
		if (runtimeSize instanceof Long retVal) return retVal.longValue();
		long retVal = Utils.getAsLong(Settings.getInstance().getProperty("servoy.webclient.maxuploadsize", "0"));
		return retVal;
	}

	/**
	 * Get a url from a remote file that can be used to download the file in a browser.
	 * This is a complete url with the server url that is get from application.getServerURL()
	 *
	 * @sample
	 * var file = plugins.file.convertToRemoteJSFile("aremotefile.pdf");
	 * var url = plugins.file.getUrlForRemoteFile(file);
	 * application.showURL(url);
	 *
	 * @param file the remote file where the url should be generated from. Must be a remote file
	 * @return the url as a string
	 * @deprecated replaced by JSFile.getRemoteUrl()
	 */
	@Deprecated
	@SuppressWarnings("nls")
	public String js_getUrlForRemoteFile(JSFile file) throws Exception
	{
		if (file.getAbstractFile() instanceof RemoteFile)
		{
			if (!file.js_exists()) throw new RuntimeException("File " + file.js_getName() + " does not exist on the server");
			URL serverUrl = plugin.getClientPluginAccess().getServerURL();
			String serverPath = serverUrl.getPath().endsWith("/") ? serverUrl.getPath() : serverUrl.getPath() + '/';
			return new URI(serverUrl.getProtocol(), serverUrl.getAuthority(), serverPath + "servoy-service/file" + file.js_getAbsolutePath(), null, null)
				.toURL().toString();
		}
		throw new RuntimeException("File " + file.js_getName() + " is not a remote file");
	}

	/**
	 * @clonedesc js_getUrlForRemoteFile(JSFile)
	 * @sampleas js_getUrlForRemoteFile(JSFile)
	 *
	 * @param file the remote file where the url should be generated from. Must be a remote file
	 * @return the url as a string
	 *
	 * @deprecated replaced by JSFile.getRemoteUrl()
	 */
	@Deprecated
	public String js_getUrlForRemoteFile(String file) throws Exception
	{
		return js_getUrlForRemoteFile(js_convertToRemoteJSFile(file));
	}

	/**
	 * Stream the given file(path) to the browser with content-disposition:attachment
	 * This will not load in the file fully into memory but only stream it right from disk.
	 * This can be any filepath on the server, but only the simple file name is exposed as the content disposition header filename.
	 * This will throw an exception if anything goes wrong, like the given file is not valid/found.
	 *
	 * @param file A path string, JSFile or RemoteFile
	 */
	@JSFunction
	@ServoyClientSupport(ng = true, wc = false, sc = false)
	public void streamFile(Object file) throws Exception
	{
		streamFile(file, "attachment"); //$NON-NLS-1$
	}

	/**
	 * String the given file(path) to the browser you can provide the content disposition how this should be send (inline or as an attachment)
	 * This will not load in the file fully into memory but only stream it right from disk.
	 * This can be any filepath on the server, but only the simple file name is exposed.
	 * This will throw an exception if anything goes wrong, like the given file is not valid/found.
	 *
	 * @param file A path string, JSFile or RemoteFile
	 * @param contentDisposition can be 'inline' or 'attachment'
	 */
	@SuppressWarnings("nls")
	@JSFunction
	@ServoyClientSupport(ng = true, wc = false, sc = false)
	public void streamFile(Object file, String contentDisposition) throws Exception
	{
		streamFile(file, contentDisposition, null);
	}

	/**
	 * String the given file(path) to the browser you can provide the content disposition how this should be send (inline or as an attachment)
	 * This will not load in the file fully into memory but only stream it right from disk.
	 * This can be any filepath on the server, but only the simple file name is exposed.
	 * This will throw an exception if anything goes wrong, like the given file is not valid/found.
	 * Give the browser target if you want to open the file inside another tab, most usefull in 'inline' content disposition mode.
	 *
	 * @param file A path string, JSFile or RemoteFile
	 * @param contentDisposition can be 'inline' or 'attachment'
	 * @param browserTarget _blank or a specific name to open this in a differnt tab (really only usefull in inline mode)
	 */
	@SuppressWarnings("nls")
	@JSFunction
	@ServoyClientSupport(ng = true, wc = false, sc = false)
	public void streamFile(Object file, String contentDisposition, String browserTarget) throws Exception
	{
		// first handle if it is a remote file
		if (file instanceof JSFile && ((JSFile)file).getAbstractFile() instanceof RemoteFile)
		{
			String url = js_getUrlForRemoteFile((JSFile)file);
			if ("attachment".equals(contentDisposition)) url += "?c=a";
			else if ("inline".equals(contentDisposition)) url += "?c=i";
			plugin.getClientPluginAccess().showUrl(url, browserTarget == null ? "_self" : browserTarget);
			return;
		}

		File realFile = null;
		if (file instanceof IFile)
		{
			realFile = ((IFile)file).getFile();
		}
		else if (file instanceof String)
		{
			realFile = new File((String)file);
		}
		if (realFile != null && realFile.exists())
		{
			UUID uuid = FileServlet.registerFile(realFile);
			streamedFiles.add(uuid);

			String serverURL = plugin.getClientPluginAccess().getServerURL().toURI().toString();
			serverURL = serverURL.endsWith("/") ? serverURL : serverURL + '/';
			String url = serverURL + "servoy-service/file/" + uuid.toString();
			if ("attachment".equals(contentDisposition)) url += "?c=a";
			else if ("inline".equals(contentDisposition)) url += "?c=i";
			plugin.getClientPluginAccess().showUrl(url, browserTarget == null ? "_self" : browserTarget);
		}
		else
		{
			throw new RuntimeException("Can't stream " + file + " because the file does not exists");
		}
	}

	/**
	 * If the client's solution is closed, the file given to this method will be deleted.
	 * This can be a remote or local file.
	 *
	 * This can be used to have temp files within a client that will be cleaned up when the solution is closed.
	 * So they live as long as the client has its solution open.
	 *
	 * @sample
	 * var file = plugins.file.createFile("newfile.txt");
	 * plugins.file.writeTXTFile(file, "some data");
	 * plugins.file.trackFileForDeletionfile(file);
	 *
	 * @param file the file to track
	 */
	public void js_trackFileForDeletion(JSFile file)
	{
		trackedFiles.add(file);
	}

	void deleteTrackedFiles()
	{
		for (JSFile file : trackedFiles)
		{
			if (!file.js_deleteFile())
			{
				Debug.log("File: " + file.js_getName() + " that was tracked for deletion didn't delete");
			}
		}
		trackedFiles.clear();
		for (File file : tempFiles.values())
		{
			file.delete();
		}
		tempFiles.clear();
	}


	public void unload()
	{
		if (timer != null)
		{
			timer.cancel();
		}
		streamedFiles.forEach(uuid -> FileServlet.unregisterFile(uuid));
		streamedFiles.clear();
	}

	private final class FromServerWorker implements Runnable
	{
		private final File[] files;
		private final RemoteFile[] remoteFiles;
		private final FunctionDefinition function;
		private final JSProgressMonitor progressMonitor;

		/**
		 * @param files
		 * @param remoteFiles
		 * @param function
		 * @param progressMonitor
		 * @param service
		 */
		public FromServerWorker(final File[] files, RemoteFile[] remoteFiles, final FunctionDefinition function, final JSProgressMonitor progressMonitor)
		{
			this.files = files;
			this.remoteFiles = remoteFiles;
			this.function = function;
			this.progressMonitor = progressMonitor;
		}

		public void run()
		{
			try
			{
				long totalTransfered = 0L;
				for (int i = 0; i < files.length; i++)
				{
					OutputStream os = null;
					InputStream is = null;
					Exception ex = null;
					File file = files[i];
					if (file != null)
					{
						RemoteFile remote = remoteFiles[i];
						try
						{
							// opened first: this is the containment check of the remote file, a rejected remote file must leave the local target untouched
							is = remote.getInputStream();
							if (file.exists() || file.createNewFile())
							{
								long currentTransferred = 0L;
								progressMonitor.setCurrentFileName(remote.getAbsolutePath());
								progressMonitor.setCurrentBytes(remote.size());
								progressMonitor.setCurrentFileIndex(i + 1);
								progressMonitor.setCurrentTransferred(0L);

								os = new FileOutputStream(file);
								if (is != null)
								{
									byte[] buffer = new byte[CHUNK_BUFFER_SIZE];
									int read;
									while (((read = is.read(buffer)) != -1) && !progressMonitor.js_isCanceled())
									{
										os.write(buffer);
										totalTransfered += read;
										currentTransferred += read;
										progressMonitor.setTotalTransferred(totalTransfered);
										progressMonitor.setCurrentTransferred(currentTransferred);
										if (progressMonitor.getDelay() > 0)
										{
											Thread.sleep(progressMonitor.getDelay()); // to test the process
										}
									}
								}
							}
						}
						catch (final Exception e)
						{
							Debug.error(e);
							ex = e;
						}
						finally
						{
							if (is != null)
							{
								try
								{
									is.close();
								}
								catch (final IOException e)
								{
								}
							}
							try
							{
								if (os != null) os.close();
							}
							catch (final IOException ignore)
							{
							}
							if (function != null && !progressMonitor.js_isCanceled())
							{
								function.executeAsync(plugin.getClientPluginAccess(), new Object[] { new JSFile(file, plugin.getClientPluginAccess()), ex });
							}
							if (progressMonitor.js_isCanceled())
							{
								file.delete();
								progressMonitor.run();
								break;
							}
						}
					}
				}
			}
			finally
			{
				if (!progressMonitor.js_isCanceled())
				{
					progressMonitor.setFinished(true);
					progressMonitor.run();
				}
				progressMonitor.cancel(); // stops the TimerTask
			}
		}
	}

	/**
	 * helper function to get int value of java.lang.Numeber object or default value in case of null
	 * @param numberObject
	 * @param defaultValue
	 * @return
	 */
	private int getNumberAsInt(Number numberObject, int defaultValue)
	{
		return numberObject == null ? defaultValue : numberObject.intValue();
	}

	/**
	 * helper function to get boolean value of java.lang.Boolean object or default value in case of null
	 * @param booleanObject
	 * @param defaultValue
	 * @return
	 */
	private boolean getBooleanAsbool(Boolean booleanObject, boolean defaultValue)
	{
		return booleanObject == null ? defaultValue : booleanObject.booleanValue();
	}
}
