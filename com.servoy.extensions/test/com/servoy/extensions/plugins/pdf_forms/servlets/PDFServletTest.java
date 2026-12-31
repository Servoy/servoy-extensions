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
package com.servoy.extensions.plugins.pdf_forms.servlets;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.ArgumentMatchers.startsWith;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;

import com.adobe.fdf.FDFDoc;
import com.lowagie.text.Document;
import com.lowagie.text.PageSize;
import com.lowagie.text.Paragraph;
import com.lowagie.text.pdf.PdfWriter;
import com.servoy.j2db.dataprocessing.BufferedDataSet;
import com.servoy.j2db.dataprocessing.IDataServer;
import com.servoy.j2db.dataprocessing.ISQLActionTypes;
import com.servoy.j2db.dataprocessing.ISQLStatement;
import com.servoy.j2db.persistence.IServer;
import com.servoy.j2db.persistence.ITable;
import com.servoy.j2db.plugins.IServerAccess;
import com.servoy.j2db.server.shared.ApplicationServerRegistry;
import com.servoy.j2db.server.shared.IApplicationServerSingleton;

import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.ServletOutputStream;
import jakarta.servlet.WriteListener;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * The pdf_forms servlet with mocked JDBC (GET: the pdf form as FDF/XDP and the template) and a mocked data server
 * (POST: storing the submitted values). The FDF data is created and read with the Adobe FDF toolkit. No database.
 */
public class PDFServletTest
{
	private final Properties settings = new Properties();
	private IServerAccess access;
	private Connection connection;
	private final Map<String, Object[][]> queries = new HashMap<>();
	private IDataServer dataServer;
	private HttpServletRequest request;
	private HttpServletResponse response;
	private final ByteArrayOutputStream body = new ByteArrayOutputStream();
	private final StringWriter writer = new StringWriter();

	@BeforeEach
	public void setUp() throws Exception
	{
		access = mock(IServerAccess.class);
		when(access.getSettings()).thenReturn(settings);
		connection = mock(Connection.class);
		when(connection.createStatement()).thenAnswer(inv -> statement());
		when(connection.prepareStatement(anyString())).thenAnswer(inv -> preparedStatement(inv.getArgument(0)));
		when(access.getDBServerConnection("pdf_forms", null)).thenReturn(connection);

		ApplicationServerRegistry.destroy();
		IApplicationServerSingleton server = mock(IApplicationServerSingleton.class);
		dataServer = mock(IDataServer.class);
		when(server.getDataServer()).thenReturn(dataServer);
		when(server.getClientId()).thenReturn("server-client");
		ApplicationServerRegistry.setApplicationServerSingleton(server);

		request = mock(HttpServletRequest.class);
		response = mock(HttpServletResponse.class);
		when(request.getScheme()).thenReturn("https");
		when(request.getServerName()).thenReturn("app.example");
		when(request.getServerPort()).thenReturn(Integer.valueOf(8443));
		when(response.getOutputStream()).thenReturn(new ServletOutputStream()
		{
			@Override
			public void write(int b)
			{
				body.write(b);
			}

			@Override
			public boolean isReady()
			{
				return true;
			}

			@Override
			public void setWriteListener(WriteListener writeListener)
			{
			}
		});
		when(response.getWriter()).thenReturn(new PrintWriter(writer));
	}

	@AfterEach
	public void tearDown()
	{
		ApplicationServerRegistry.destroy();
	}

	/** A statement that answers the registered query prefixes with rows. */
	private Statement statement() throws Exception
	{
		Statement statement = mock(Statement.class);
		when(statement.executeQuery(anyString())).thenAnswer(inv -> resultSet(inv.getArgument(0)));
		return statement;
	}

	/** A prepared statement that answers the registered query prefixes with rows; the parameters are set, not concatenated. */
	private PreparedStatement preparedStatement(String sql) throws Exception
	{
		PreparedStatement statement = mock(PreparedStatement.class);
		when(statement.executeQuery()).thenAnswer(inv -> resultSet(sql));
		return statement;
	}

	private ResultSet resultSet(String sql) throws Exception
	{
		Object[][] rows = queries.entrySet().stream().filter(e -> sql.startsWith(e.getKey())).map(Map.Entry::getValue).findFirst()
			.orElse(new Object[0][]);
		ResultSet rs = mock(ResultSet.class);
		int[] index = { -1 };
		when(Boolean.valueOf(rs.next())).thenAnswer(inv -> Boolean.valueOf(++index[0] < rows.length));
		when(Integer.valueOf(rs.getInt(anyInt()))).thenAnswer(inv -> Integer.valueOf(((Number)rows[index[0]][(int)inv.getArgument(0) - 1]).intValue()));
		when(rs.getString(anyInt())).thenAnswer(inv -> (String)rows[index[0]][(int)inv.getArgument(0) - 1]);
		when(rs.getBytes(anyInt())).thenAnswer(inv -> (byte[])rows[index[0]][(int)inv.getArgument(0) - 1]);
		when(Boolean.valueOf(rs.getBoolean(anyInt()))).thenAnswer(inv -> rows[index[0]][(int)inv.getArgument(0) - 1]);
		return rs;
	}

	private static byte[] pdf()
	{
		ByteArrayOutputStream out = new ByteArrayOutputStream();
		Document document = new Document(PageSize.A4);
		PdfWriter.getInstance(document, out);
		document.open();
		document.add(new Paragraph("form"));
		document.close();
		return out.toByteArray();
	}

	/** The FDF as text, with the (Flate compressed) JavaScript streams inflated. */
	private static String fdfText(byte[] fdf) throws Exception
	{
		String raw = new String(fdf, StandardCharsets.ISO_8859_1);
		StringBuilder text = new StringBuilder(raw);
		java.util.regex.Matcher m = java.util.regex.Pattern.compile("/Length (\\d+)[^>]*>>\\s*stream\\r?\\n").matcher(raw);
		while (m.find())
		{
			int start = m.end();
			// raw deflate without the zlib header and checksum (the FDF toolkit's adler32 does not always check out)
			java.util.zip.Inflater inflater = new java.util.zip.Inflater(true);
			inflater.setInput(fdf, start + 2, Integer.parseInt(m.group(1)) - 2);
			byte[] buffer = new byte[64 * 1024];
			int length = inflater.inflate(buffer);
			inflater.end();
			text.append(new String(buffer, 0, length, StandardCharsets.ISO_8859_1));
		}
		return text.toString();
	}

	private PDFServlet servlet()
	{
		return new PDFServlet(access);
	}

	private void get(String path) throws Exception
	{
		when(request.getPathInfo()).thenReturn(path);
		// the path info already starts with the servlet name (/pdf_forms/...)
		when(request.getRequestURI()).thenReturn(path == null ? "/servoy-service/pdf_forms" : "/servoy-service" + path);
		servlet().doGet(request, response);
	}

	/** action 7 for form 3 and template 5; editable (1) or view only (0); open (0) or closed (1). */
	private void action(int actionType, int closed)
	{
		queries.put("select form_id,template_id,action_type,closed from pdf_actions",
			new Object[][] { { Integer.valueOf(3), Integer.valueOf(5), Integer.valueOf(actionType), Integer.valueOf(closed) } });
		queries.put("select actual_pdf_form from pdf_templates", new Object[][] { { pdf() } });
		queries.put("select value_name,field_value from pdf_form_values",
			new Object[][] { { "name", "Servoy" }, { "city", "Amersfoort" }, { "empty", null } });
		queries.put("select filename,skip_placing_submit_button from pdf_templates", new Object[][] { { "order.pdf", Boolean.FALSE } });
	}

	// --- GET: routing ---

	@Test
	public void unknownPathsAreNotFound() throws Exception
	{
		get("/");
		get("/other");

		verify(response, times(2)).sendError(404);
	}

	@Test
	public void withoutPathTheRequestIsRedirectedToTheFolder() throws Exception
	{
		get(null);

		verify(response).sendRedirect("/servoy-service/pdf_forms/");
	}

	// --- GET: pdf form ---

	@Test
	public void anEditableFormIsAnFdfWithTheValuesAndASubmitButton() throws Exception
	{
		action(1, 0);
		when(request.getParameter("action_id")).thenReturn("7");

		get("/pdf_forms/pdf_form");

		verify(response).setContentType("application/vnd.fdf");
		verify(response).setHeader("Cache-Control", "max-age=60, must-revalidate, proxy-revalidate");
		FDFDoc fdf = new FDFDoc(body.toByteArray());
		assertEquals("Servoy", fdf.GetValue("name"));
		assertEquals("Amersfoort", fdf.GetValue("city"));
		assertEquals("7", fdf.GetValue("servoy_action_id"));
		assertEquals("https://app.example:8443/servoy-service/pdf_forms/pdf_process_data", fdf.GetValue("servoy_pdf_submit_url"));
		assertTrue(fdf.GetFile().startsWith("https://app.example:8443/servoy-service/pdf_forms/pdf_template/order.pdf?template_id=5&rnd="),
			fdf.GetFile());
		String raw = fdfText(body.toByteArray());
		assertTrue(raw.contains("servoySubmit"), raw);
		assertTrue(raw.contains("pdf_process_data?action_id=7"), raw);
		assertFalse(java.util.Arrays.asList(fdf.GetFieldNames()).contains("empty"));
		verify(connection).close();
	}

	@Test
	public void aViewOnlyFormMakesTheFieldsReadOnly() throws Exception
	{
		action(0, 0);
		when(request.getParameter("action_id")).thenReturn("7");
		when(request.getServerPort()).thenReturn(Integer.valueOf(443));
		settings.setProperty(PDFServlet.TEMPLATE_LOCATION_PROPERTY, "https://cdn.example/templates");

		get("/pdf_forms/pdf_form");

		FDFDoc fdf = new FDFDoc(body.toByteArray());
		// the default port is left out, the generic template location gets a slash
		assertEquals("https://cdn.example/templates/order.pdf", fdf.GetFile());
		String raw = fdfText(body.toByteArray());
		assertTrue(raw.contains("readonly = true"), raw);
		assertFalse(raw.contains("servoySubmit"), raw);
		// a plain (not XFA) form always gets the action id and submit url
		assertEquals("7", fdf.GetValue("servoy_action_id"));
	}

	@Test
	public void theTemplateLocationCanBeOverridden() throws Exception
	{
		action(1, 0);
		queries.put("select filename,skip_placing_submit_button from pdf_templates", new Object[][] { { "order.pdf", Boolean.TRUE } });
		when(request.getParameter("action_id")).thenReturn("7");
		when(request.getParameter("overrideTemplateLocation")).thenReturn("https://other.example/x.pdf");
		// a foreign override is only accepted when its prefix is listed in the setting
		settings.setProperty(PDFServlet.ALLOWED_TEMPLATE_LOCATIONS_PROPERTY, "https://other.example");

		get("/pdf_forms/pdf_form");

		FDFDoc fdf = new FDFDoc(body.toByteArray());
		assertEquals("https://other.example/x.pdf", fdf.GetFile());
		// the submit button is skipped for this template
		assertFalse(fdfText(body.toByteArray()).contains("servoySubmit"));
	}

	@Test
	public void aClosedActionIsRefused() throws Exception
	{
		action(1, 1);
		when(request.getParameter("action_id")).thenReturn("7");

		get("/pdf_forms/pdf_form");

		verify(response).setContentType("text/html");
		assertTrue(writer.toString().contains("Security violation"), writer.toString());
	}

	@Test
	public void anUnknownOrMissingActionGivesNothing() throws Exception
	{
		when(request.getParameter("action_id")).thenReturn("7");
		get("/pdf_forms/pdf_form");
		when(request.getParameter("action_id")).thenReturn(null);
		get("/pdf_forms/pdf_form");

		assertEquals(0, body.size());
		verify(response, never()).setContentType(anyString());
	}

	@Test
	public void withoutDatabaseServerNothingIsServed() throws Exception
	{
		settings.setProperty(PDFServlet.SERVER_NAME_PROPERTY, "missing_server");
		when(request.getParameter("action_id")).thenReturn("7");
		when(request.getParameter("template_id")).thenReturn("5");

		get("/pdf_forms/pdf_form");
		get("/pdf_forms/pdf_template/order.pdf");

		assertEquals(0, body.size());
		verify(access, times(2)).getDBServerConnection("missing_server", null);
	}

	@Test
	public void theActionIdIsANumberInTheQuery() throws Exception
	{
		when(request.getParameter("action_id")).thenReturn("7 or 1=1");
		Statement statement = statement();
		when(connection.createStatement()).thenReturn(statement);

		get("/pdf_forms/pdf_form");

		// the id is parsed strictly as a number, an invalid one never reaches the database
		verify(statement, never()).executeQuery(anyString());
		verify(connection, never()).prepareStatement(anyString());
	}

	// --- GET: template ---

	@Test
	public void theTemplateIsServedAsPdf() throws Exception
	{
		byte[] pdf = pdf();
		queries.put("select actual_pdf_form from pdf_templates", new Object[][] { { pdf } });
		when(request.getParameter("template_id")).thenReturn("5");

		get("/pdf_forms/pdf_template/order.pdf");

		verify(response).setContentType("application/pdf");
		verify(response).setContentLength(pdf.length);
		assertArrayEquals(pdf, body.toByteArray());
	}

	@Test
	public void aTemplateWithoutContentIsNotFound() throws Exception
	{
		queries.put("select actual_pdf_form from pdf_templates", new Object[][] { { null } });
		when(request.getParameter("template_id")).thenReturn("5");

		get("/pdf_forms/pdf_template/order.pdf");

		verify(response).sendError(404);
	}

	@Test
	public void aTemplateWithoutIdIsNotFound() throws Exception
	{
		get("/pdf_forms/pdf_template/order.pdf");

		verify(response).sendError(404);
	}

	// --- POST: storing submitted values ---

	private void post(String path, byte[] content) throws Exception
	{
		when(request.getPathInfo()).thenReturn(path);
		// the path info already starts with the servlet name (/pdf_forms/...)
		when(request.getRequestURI()).thenReturn(path == null ? "/servoy-service/pdf_forms" : "/servoy-service" + path);
		ByteArrayInputStream in = new ByteArrayInputStream(content);
		when(request.getInputStream()).thenReturn(new ServletInputStream()
		{
			@Override
			public int read()
			{
				return in.read();
			}

			@Override
			public boolean isFinished()
			{
				return in.available() == 0;
			}

			@Override
			public boolean isReady()
			{
				return true;
			}

			@Override
			public void setReadListener(ReadListener readListener)
			{
			}
		});
		servlet().doPost(request, response);
	}

	private static byte[] submitted(String... nameValues) throws Exception
	{
		FDFDoc fdf = new FDFDoc();
		for (int i = 0; i < nameValues.length; i += 2)
		{
			fdf.SetValue(nameValues[i], nameValues[i + 1]);
		}
		return fdf.Save();
	}

	/** action 7: form 3, template 5, open, without redirect; form 3 has the value "name" with fval_id 11 and "old" with 12. */
	private void openAction(String redirect) throws Exception
	{
		when(dataServer.performQuery(eq("server-client"), eq("pdf_forms"), eq("pdf_actions"), isNull(), anyString(), any(), eq(0), eq(-1)))
			.thenReturn(new BufferedDataSet(new String[] { "form_id", "template_id", "closed", "redirect_url" },
				List.<Object[]> of(new Object[] { Integer.valueOf(3), Integer.valueOf(5), Integer.valueOf(0), redirect })));
		when(dataServer.performQuery(eq("server-client"), eq("pdf_forms"), eq("pdf_templates"), isNull(), anyString(), any(), eq(0), eq(-1)))
			.thenReturn(new BufferedDataSet(new String[] { "redirect_url" }, List.<Object[]> of(new Object[] { null })));
		when(dataServer.performQuery(eq("server-client"), eq("pdf_forms"), eq("pdf_form_values"), isNull(), anyString(), any(), eq(0), eq(-1)))
			.thenReturn(new BufferedDataSet(new String[] { "value_name", "fval_id" },
				List.<Object[]> of(new Object[] { "name", Integer.valueOf(11) }, new Object[] { "old", Integer.valueOf(12) })));
		when(dataServer.createSQLStatement(anyInt(), anyString(), anyString(), any(), any(), anyString(), any()))
			.thenAnswer(inv -> statementFor(inv.getArgument(0), inv.getArgument(2), inv.getArgument(5), inv.getArgument(6)));
	}

	private final List<String[]> statements = new ArrayList<>();

	private ISQLStatement statementFor(int action, String table, String sql, Object[] args)
	{
		statements.add(new String[] { String.valueOf(action), table, sql, java.util.Arrays.toString(args) });
		return mock(ISQLStatement.class);
	}

	@Test
	public void submittedValuesAreUpdatedInsertedAndLeftoversDeleted() throws Exception
	{
		openAction(null);
		when(access.getNextSequence("pdf_forms", "pdf_form_values", "fval_id")).thenReturn(Integer.valueOf(20));
		IServer dbServer = mock(IServer.class);
		ITable table = mock(ITable.class);
		when(access.getDBServer("pdf_forms", true, true)).thenReturn(dbServer);
		when(dbServer.getTable("pdf_form_values")).thenReturn(table);
		when(table.getColumnNames()).thenReturn(new String[] { "fval_id", "form_id", "value_name", "field_value", "other" });

		post("/pdf_forms/pdf_process_data", submitted("servoy_action_id", "7", "name", "New name", "city", "Utrecht"));

		assertTrue(statements.stream().anyMatch(s -> s[0].equals(String.valueOf(ISQLActionTypes.UPDATE_ACTION)) &&
			s[2].equals("update pdf_form_values set field_value = ? where fval_id = ?") && s[3].equals("[New name, 11]")), statements.toString());
		assertTrue(statements.stream().anyMatch(s -> s[2].equals("insert into pdf_form_values (fval_id,form_id,value_name,field_value) values (?,?,?,?)") &&
			s[3].equals("[20, 3, city, Utrecht]")), statements.toString());
		assertTrue(statements.stream().anyMatch(s -> s[2].equals("delete from pdf_form_values where fval_id = ?") && s[3].equals("[12]")),
			statements.toString());
		assertTrue(statements.stream().anyMatch(s -> s[2].equals("update pdf_actions set closed = 1 where action_id = ?")), statements.toString());
		// the action id is not stored as a value
		assertTrue(statements.stream().noneMatch(s -> s[3].contains("servoy_action_id")));
		assertTrue(writer.toString().contains("Data successfully stored"), writer.toString());
		verify(dataServer, times(4)).performUpdates(eq("server-client"), any());
	}

	@Test
	public void withADatabaseIdentityTheIdIsLeftOut() throws Exception
	{
		openAction(null);

		post("/pdf_forms/pdf_process_data", submitted("servoy_action_id", "7", "city", "Utrecht"));

		// no table information: the default column order
		assertTrue(statements.stream().anyMatch(s -> s[2].equals("insert into pdf_form_values (value_name,field_value,form_id) values (?,?,?)") &&
			s[3].equals("[city, Utrecht, 3]")), statements.toString());
	}

	@Test
	public void theActionIdCanBeAParameterAndARedirectIsFollowed() throws Exception
	{
		openAction("https://app.example/thanks");
		when(request.getParameter("action_id")).thenReturn("7");

		post("/pdf_forms/pdf_process_data", submitted("name", "x"));

		// the redirect url is used as it is, not url-encoded
		verify(response).sendRedirect("https://app.example/thanks");
		assertEquals("", writer.toString());
	}

	@Test
	public void anXfaSubmissionIsReadAsXml() throws Exception
	{
		openAction(null);
		when(request.getParameter("action_id")).thenReturn("7");
		String xml = "<?xml version='1.0'?><xdp><form><name>Xml name</name><city>Zwolle</city></form></xdp>";

		post("/pdf_forms/pdf_process_data", xml.getBytes(StandardCharsets.UTF_8));

		assertTrue(statements.stream().anyMatch(s -> s[3].equals("[Xml name, 11]")), statements.toString());
		assertTrue(statements.stream().anyMatch(s -> s[3].contains("Zwolle")), statements.toString());
	}

	@TempDir
	Path tempDir;

	@Test
	public void anExternalEntityInAnXmlSubmissionIsNotResolvedOrStored() throws Exception
	{
		openAction(null);
		when(request.getParameter("action_id")).thenReturn("7");
		String secret = "TOP-SECRET-XXE-4711";
		Path file = tempDir.resolve("secret.txt");
		Files.writeString(file, secret, StandardCharsets.UTF_8);
		String xml = "<?xml version='1.0'?><!DOCTYPE xdp [<!ENTITY x SYSTEM \"" + file.toUri() + "\">]><xdp><form><name>&x;</name></form></xdp>";

		post("/pdf_forms/pdf_process_data", xml.getBytes(StandardCharsets.UTF_8));

		// the DOCTYPE is inert: whatever happens to the document, nothing from the file is stored or echoed
		assertTrue(statements.stream().noneMatch(s -> String.join(" ", s).contains(secret)), statements.toString());
		assertFalse(writer.toString().contains(secret), writer.toString());
		assertFalse(new String(body.toByteArray(), StandardCharsets.UTF_8).contains(secret));
	}

	@Test
	public void aPlainDoctypeInAnXfaSubmissionIsStillReadAsXml() throws Exception
	{
		openAction(null);
		when(request.getParameter("action_id")).thenReturn("7");
		String xml = "<?xml version='1.0'?><!DOCTYPE xdp><xdp><form><name>Xml name</name><city>Zwolle</city></form></xdp>";

		post("/pdf_forms/pdf_process_data", xml.getBytes(StandardCharsets.UTF_8));

		assertTrue(statements.stream().anyMatch(s -> s[3].equals("[Xml name, 11]")), statements.toString());
		assertTrue(statements.stream().anyMatch(s -> s[3].contains("Zwolle")), statements.toString());
	}

	@Test
	public void aClosedActionIsNotUpdated() throws Exception
	{
		when(dataServer.performQuery(anyString(), anyString(), eq("pdf_actions"), isNull(), anyString(), any(), eq(0), eq(-1)))
			.thenReturn(new BufferedDataSet(new String[] { "form_id", "template_id", "closed", "redirect_url" },
				List.<Object[]> of(new Object[] { Integer.valueOf(3), Integer.valueOf(5), Integer.valueOf(1), "https://app.example/x" })));

		post("/pdf_forms/pdf_process_data", submitted("servoy_action_id", "7", "name", "x"));

		assertTrue(writer.toString().contains("Security violation"), writer.toString());
		// the violation is the only answer: no redirect and no success message after it
		assertFalse(writer.toString().contains("successfully"), writer.toString());
		verify(response, never()).sendRedirect(anyString());
		verify(dataServer, never()).performUpdates(anyString(), any());
	}

	@Test
	public void anUnknownActionIsNotFound() throws Exception
	{
		when(dataServer.performQuery(anyString(), anyString(), eq("pdf_actions"), isNull(), anyString(), any(), eq(0), eq(-1)))
			.thenReturn(new BufferedDataSet(new String[] { "form_id", "template_id", "closed", "redirect_url" }, List.<Object[]> of()));

		post("/pdf_forms/pdf_process_data", submitted("servoy_action_id", "8", "name", "x"));

		assertTrue(writer.toString().contains("action_id not found"), writer.toString());
		assertFalse(writer.toString().contains("successfully"), writer.toString());
		verify(dataServer, never()).performUpdates(anyString(), any());
	}

	@Test
	public void withoutActionIdNothingIsStored() throws Exception
	{
		post("/pdf_forms/pdf_process_data", submitted("name", "x"));

		assertTrue(writer.toString().contains("action_id not found"), writer.toString());
		verify(dataServer, never()).performUpdates(anyString(), any());
	}

	@Test
	public void anXmlSubmissionWithoutActionIdParameterFails() throws Exception
	{
		// an xml (XFA) submission has no FDF to read the action id from
		post("/pdf_forms/pdf_process_data", "<form><name>x</name></form>".getBytes(StandardCharsets.UTF_8));

		assertTrue(writer.toString().contains("action_id not found"), writer.toString());
		verify(dataServer, never()).performUpdates(anyString(), any());
	}

	@Test
	public void postRouting() throws Exception
	{
		post(null, new byte[0]);
		post("/", new byte[0]);
		post("/other", new byte[0]);

		verify(response).sendRedirect("/servoy-service/pdf_forms/");
		verify(response, times(2)).sendError(404);
	}

	@Test
	public void theTemplateFallsBackToTheRedirectOfTheTemplate() throws Exception
	{
		openAction(" ");
		when(dataServer.performQuery(eq("server-client"), eq("pdf_forms"), eq("pdf_templates"), isNull(), anyString(), any(), eq(0), eq(-1)))
			.thenReturn(new BufferedDataSet(new String[] { "redirect_url" }, List.<Object[]> of(new Object[] { "https://app.example/template" })));
		ArgumentCaptor<String> redirect = ArgumentCaptor.forClass(String.class);

		post("/pdf_forms/pdf_process_data", submitted("servoy_action_id", "7"));

		verify(response).sendRedirect(redirect.capture());
		assertEquals("https://app.example/template", redirect.getValue());
	}

	// --- SVY-22031: action id, action token, overrideTemplateLocation ---

	/** No ALTER/CREATE statement may be issued by the plugin (the solution owns the schema). */
	private static void assertNoDdl(java.util.Collection<String> sqls)
	{
		for (String sql : sqls)
		{
			String trimmed = sql.trim().toLowerCase(java.util.Locale.ROOT);
			assertFalse(trimmed.startsWith("alter") || trimmed.startsWith("create"), sql);
		}
	}

	/** The metadata of the connection: pdf_actions has (or has not) the action_token column. */
	private DatabaseMetaData tokenColumn(boolean exists) throws Exception
	{
		DatabaseMetaData metaData = mock(DatabaseMetaData.class);
		ResultSet columns = mock(ResultSet.class);
		when(columns.next()).thenReturn(exists);
		when(metaData.getColumns(any(), any(), any(), any())).thenReturn(columns);
		when(connection.getMetaData()).thenReturn(metaData);
		return metaData;
	}

	private void tokenOfTheRow(String token)
	{
		queries.put("select action_token from pdf_actions", new Object[][] { { token } });
	}

	private void getWith(PDFServlet shared) throws Exception
	{
		when(request.getPathInfo()).thenReturn("/pdf_forms/pdf_form");
		when(request.getRequestURI()).thenReturn("/servoy-service/pdf_forms/pdf_form");
		shared.doGet(request, response);
	}

	private java.util.List<String> fieldNames() throws Exception
	{
		return java.util.Arrays.asList(new FDFDoc(body.toByteArray()).GetFieldNames());
	}

	@Nested
	@DisplayName("GET pdf_form: action id and action token")
	class GetActionIdAndToken
	{
		private final List<String> preparedSql = new ArrayList<>();
		private final Map<String, PreparedStatement> prepared = new HashMap<>();

		@BeforeEach
		void recordPreparedStatements() throws Exception
		{
			doAnswer(inv -> {
				String sql = inv.getArgument(0);
				preparedSql.add(sql);
				PreparedStatement statement = preparedStatement(sql);
				prepared.put(sql, statement);
				return statement;
			}).when(connection).prepareStatement(anyString());
		}

		@ParameterizedTest
		@NullSource
		@ValueSource(strings = { "", "0", "-1", "abc", "+5", "1e3", "2147483648", "7 or 1=1", "7;drop table pdf_actions" })
		@DisplayName("an invalid action id does not reach the database")
		void anInvalidIdDoesNotReachTheDatabase(String id) throws Exception
		{
			action(1, 0);
			when(request.getParameter("action_id")).thenReturn(id);

			get("/pdf_forms/pdf_form");

			verify(access, never()).getDBServerConnection(any(), any());
			verify(connection, never()).prepareStatement(anyString());
			verify(connection, never()).createStatement();
			assertEquals(0, body.size());
		}

		@Test
		@DisplayName("the id is a statement parameter, never part of the sql text")
		void theIdIsAParameter() throws Exception
		{
			action(1, 0);
			when(request.getParameter("action_id")).thenReturn("007");

			get("/pdf_forms/pdf_form");

			assertEquals("7", new FDFDoc(body.toByteArray()).GetValue("servoy_action_id"));
			verify(prepared.get("select form_id,template_id,action_type,closed from pdf_actions where action_id = ?")).setInt(1, 7);
			verify(prepared.get("select actual_pdf_form from pdf_templates where template_id = ?")).setInt(1, 5);
			verify(prepared.get("select value_name,field_value from pdf_form_values where form_id = ?")).setInt(1, 3);
			verify(prepared.get("select filename,skip_placing_submit_button from pdf_templates where template_id = ?")).setInt(1, 5);
			assertTrue(preparedSql.stream().noneMatch(sql -> sql.chars().anyMatch(Character::isDigit)), preparedSql.toString());
			assertNoDdl(preparedSql);
			verify(connection, never()).createStatement();
		}

		@Test
		@DisplayName("without the action_token column nothing is enforced and no token is looked up")
		void withoutTheColumnNothingChanges() throws Exception
		{
			action(1, 0);
			tokenColumn(false);
			when(request.getParameter("action_id")).thenReturn("7");

			get("/pdf_forms/pdf_form");

			assertEquals("7", new FDFDoc(body.toByteArray()).GetValue("servoy_action_id"));
			assertFalse(fieldNames().contains("servoy_action_token"));
			assertTrue(preparedSql.stream().noneMatch(sql -> sql.contains("action_token")), preparedSql.toString());
			assertNoDdl(preparedSql);
		}

		@Test
		@DisplayName("a connection without metadata counts as no column")
		void withoutMetaData() throws Exception
		{
			action(1, 0);
			when(connection.getMetaData()).thenReturn(null);
			when(request.getParameter("action_id")).thenReturn("7");

			get("/pdf_forms/pdf_form");

			assertEquals("7", new FDFDoc(body.toByteArray()).GetValue("servoy_action_id"));
		}

		@Test
		@DisplayName("a null token in the row behaves as before, the form carries no token")
		void aNullTokenInTheRow() throws Exception
		{
			action(1, 0);
			tokenColumn(true);
			tokenOfTheRow(null);
			when(request.getParameter("action_id")).thenReturn("7");

			get("/pdf_forms/pdf_form");

			assertEquals("7", new FDFDoc(body.toByteArray()).GetValue("servoy_action_id"));
			assertFalse(fieldNames().contains("servoy_action_token"));
			assertFalse(writer.toString().contains("Security violation"), writer.toString());
		}

		@Test
		@DisplayName("a missing token gives the security violation page")
		void aMissingToken() throws Exception
		{
			action(1, 0);
			tokenColumn(true);
			tokenOfTheRow("tok-9f3a");
			when(request.getParameter("action_id")).thenReturn("7");

			get("/pdf_forms/pdf_form");

			assertTrue(writer.toString().contains("Security violation"), writer.toString());
			assertEquals(0, body.size());
			verify(prepared.get("select action_token from pdf_actions where action_id = ?")).setInt(1, 7);
			// the template and the stored values are not even read
			assertTrue(preparedSql.stream().noneMatch(sql -> sql.contains("pdf_form_values")), preparedSql.toString());
		}

		@Test
		@DisplayName("a wrong token gives the same page and does not say which check failed")
		void aWrongToken() throws Exception
		{
			action(1, 0);
			tokenColumn(true);
			tokenOfTheRow("tok-9f3a");
			when(request.getParameter("action_id")).thenReturn("7");
			when(request.getParameter("action_token")).thenReturn("tok-9f3b");

			get("/pdf_forms/pdf_form");

			assertTrue(writer.toString().contains("Security violation, use the pdf system to edit pdfs"), writer.toString());
			assertFalse(writer.toString().contains("tok-"), writer.toString());
			assertEquals(0, body.size());
		}

		@Test
		@DisplayName("a correct token serves the form, which carries the token back")
		void aCorrectToken() throws Exception
		{
			action(1, 0);
			tokenColumn(true);
			tokenOfTheRow("tok-9f3a");
			when(request.getParameter("action_id")).thenReturn("7");
			when(request.getParameter("action_token")).thenReturn("tok-9f3a");

			get("/pdf_forms/pdf_form");

			FDFDoc fdf = new FDFDoc(body.toByteArray());
			assertEquals("tok-9f3a", fdf.GetValue("servoy_action_token"));
			assertEquals("7", fdf.GetValue("servoy_action_id"));
			assertEquals("Servoy", fdf.GetValue("name"));
			assertFalse(writer.toString().contains("Security violation"), writer.toString());
			assertNoDdl(preparedSql);
		}

		@Test
		@DisplayName("a closed action is refused without a token lookup")
		void aClosedActionIsNotLookedUp() throws Exception
		{
			action(1, 1);
			DatabaseMetaData metaData = tokenColumn(true);
			tokenOfTheRow("tok-9f3a");
			when(request.getParameter("action_id")).thenReturn("7");
			when(request.getParameter("action_token")).thenReturn("tok-9f3a");

			get("/pdf_forms/pdf_form");

			assertTrue(writer.toString().contains("Security violation"), writer.toString());
			verify(metaData, never()).getColumns(any(), any(), any(), any());
		}

		@Test
		@DisplayName("the column lookup is done once per servlet, over several requests")
		void theColumnLookupIsDoneOnce() throws Exception
		{
			action(1, 0);
			DatabaseMetaData metaData = tokenColumn(true);
			tokenOfTheRow("tok-9f3a");
			when(request.getParameter("action_id")).thenReturn("7");
			when(request.getParameter("action_token")).thenReturn("tok-9f3a");
			PDFServlet shared = new PDFServlet(access);

			getWith(shared);
			getWith(shared);
			getWith(shared);

			verify(metaData, times(1)).getColumns(null, null, "pdf_actions", "action_token");
			verify(metaData, times(1)).getColumns(any(), any(), any(), any());
		}

		@Test
		@DisplayName("a missing column is also looked up once, the other name case only the first time")
		void aMissingColumnIsLookedUpOnce() throws Exception
		{
			action(1, 0);
			DatabaseMetaData metaData = tokenColumn(false);
			when(request.getParameter("action_id")).thenReturn("7");
			PDFServlet shared = new PDFServlet(access);

			getWith(shared);
			getWith(shared);

			verify(metaData, times(1)).getColumns(null, null, "pdf_actions", "action_token");
			verify(metaData, times(1)).getColumns(null, null, "PDF_ACTIONS", "ACTION_TOKEN");
		}

		@Test
		@DisplayName("a failed metadata lookup is not cached: the next request retries and enforces the token")
		void aFailedLookupIsRetried() throws Exception
		{
			action(1, 0);
			DatabaseMetaData metaData = mock(DatabaseMetaData.class);
			ResultSet columns = mock(ResultSet.class);
			when(columns.next()).thenReturn(true);
			when(metaData.getColumns(any(), any(), any(), any())).thenThrow(new SQLException("metadata not available")).thenReturn(columns);
			when(connection.getMetaData()).thenReturn(metaData);
			tokenOfTheRow("tok-9f3a");
			when(request.getParameter("action_id")).thenReturn("7");
			PDFServlet shared = new PDFServlet(access);

			// first request: the lookup fails, the column counts as absent for this request only
			getWith(shared);
			assertEquals("7", new FDFDoc(body.toByteArray()).GetValue("servoy_action_id"));
			assertFalse(writer.toString().contains("Security violation"), writer.toString());
			body.reset();

			// second request: the lookup is retried and works, the missing token is now refused
			getWith(shared);
			assertTrue(writer.toString().contains("Security violation"), writer.toString());
			assertEquals(0, body.size());
			verify(metaData, times(2)).getColumns(any(), any(), any(), any());
		}
	}

	@Nested
	@DisplayName("POST pdf_process_data: action id and action token")
	class PostActionIdAndToken
	{
		private ServletInputStream stream(byte[] content)
		{
			ByteArrayInputStream in = new ByteArrayInputStream(content);
			return new ServletInputStream()
			{
				@Override
				public int read()
				{
					return in.read();
				}

				@Override
				public boolean isFinished()
				{
					return in.available() == 0;
				}

				@Override
				public boolean isReady()
				{
					return true;
				}

				@Override
				public void setReadListener(ReadListener readListener)
				{
				}
			};
		}

		private void postWith(PDFServlet shared, byte[] content) throws Exception
		{
			when(request.getPathInfo()).thenReturn("/pdf_forms/pdf_process_data");
			when(request.getRequestURI()).thenReturn("/servoy-service/pdf_forms/pdf_process_data");
			when(request.getInputStream()).thenReturn(stream(content));
			shared.doPost(request, response);
		}

		/** The token of the row, answered by the performQuery that selects action_token (the other pdf_actions queries answer openAction's row). */
		private void tokenOfTheRowOnTheDataServer(Object token) throws Exception
		{
			when(dataServer.performQuery(eq("server-client"), eq("pdf_forms"), eq("pdf_actions"), isNull(), startsWith("select action_token"), any(), eq(0),
				eq(-1))).thenReturn(new BufferedDataSet(new String[] { "action_token" }, List.<Object[]> of(new Object[] { token })));
		}

		private void assertNothingStored() throws Exception
		{
			verify(dataServer, never()).performUpdates(anyString(), any());
			assertTrue(statements.isEmpty(), statements.toString());
		}

		@ParameterizedTest
		@ValueSource(strings = { "abc", "0", "-1", "+5", "1e3", "2147483648", "7 or 1=1" })
		@DisplayName("an invalid action id in the FDF field does not reach the database")
		void anInvalidIdInTheFdfField(String id) throws Exception
		{
			postWith(new PDFServlet(access), submitted("servoy_action_id", id, "name", "x"));

			assertTrue(writer.toString().contains("action_id not found"), writer.toString());
			verifyNoInteractions(dataServer);
			verify(access, never()).getDBServerConnection(any(), any());
		}

		@ParameterizedTest
		@NullSource
		@ValueSource(strings = { "abc", "0", "-1", "2147483648", "7;drop table pdf_actions" })
		@DisplayName("an invalid action id parameter does not reach the database")
		void anInvalidIdParameter(String id) throws Exception
		{
			when(request.getParameter("action_id")).thenReturn(id == null ? "" : id);

			postWith(new PDFServlet(access), "<form><name>x</name></form>".getBytes(StandardCharsets.UTF_8));

			assertTrue(writer.toString().contains("action_id not found"), writer.toString());
			verifyNoInteractions(dataServer);
			verify(access, never()).getDBServerConnection(any(), any());
		}

		@Test
		@DisplayName("the id is passed as a query parameter")
		void theIdIsAParameter() throws Exception
		{
			openAction(null);
			when(request.getParameter("action_id")).thenReturn("7");

			postWith(new PDFServlet(access), "<form><name>x</name></form>".getBytes(StandardCharsets.UTF_8));

			ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
			ArgumentCaptor<Object[]> args = ArgumentCaptor.forClass(Object[].class);
			verify(dataServer, atLeastOnce()).performQuery(eq("server-client"), eq("pdf_forms"), eq("pdf_actions"), isNull(), sql.capture(), args.capture(),
				eq(0), eq(-1));
			assertTrue(sql.getAllValues().stream().allMatch(s -> s.endsWith("where action_id = ?")), sql.getAllValues().toString());
			assertTrue(args.getAllValues().stream().allMatch(a -> a.length == 1 && Integer.valueOf(7).equals(a[0])));
		}

		@Test
		@DisplayName("without the column nothing is enforced, the token field is never read from the database")
		void withoutTheColumn() throws Exception
		{
			openAction(null);
			tokenColumn(false);
			when(request.getParameter("action_id")).thenReturn("7");

			postWith(new PDFServlet(access), submitted("name", "New name"));

			assertTrue(writer.toString().contains("Data successfully stored"), writer.toString());
			verify(dataServer, never()).performQuery(any(), any(), any(), any(), startsWith("select action_token"), any(), anyInt(), anyInt());
		}

		@Test
		@DisplayName("a null token in the row behaves as before")
		void aNullTokenInTheRow() throws Exception
		{
			openAction(null);
			tokenColumn(true);
			tokenOfTheRowOnTheDataServer(null);
			when(request.getParameter("action_id")).thenReturn("7");

			postWith(new PDFServlet(access), submitted("name", "New name"));

			assertTrue(writer.toString().contains("Data successfully stored"), writer.toString());
		}

		@Test
		@DisplayName("a missing token gives the security violation page and stores nothing")
		void aMissingToken() throws Exception
		{
			openAction(null);
			tokenColumn(true);
			tokenOfTheRowOnTheDataServer("tok-9f3a");
			when(request.getParameter("action_id")).thenReturn("7");

			postWith(new PDFServlet(access), submitted("name", "New name"));

			assertTrue(writer.toString().contains("Security violation"), writer.toString());
			assertFalse(writer.toString().contains("successfully"), writer.toString());
			verify(response, never()).sendRedirect(anyString());
			assertNothingStored();
		}

		@Test
		@DisplayName("a wrong token (parameter or FDF field) gives the security violation page")
		void aWrongToken() throws Exception
		{
			openAction(null);
			tokenColumn(true);
			tokenOfTheRowOnTheDataServer("tok-9f3a");
			when(request.getParameter("action_id")).thenReturn("7");
			when(request.getParameter("action_token")).thenReturn("tok-9f3b");

			postWith(new PDFServlet(access), submitted("name", "New name", "servoy_action_token", "tok-9f3a"));

			// the parameter wins over the FDF field
			assertTrue(writer.toString().contains("Security violation"), writer.toString());
			assertNothingStored();
		}

		@Test
		@DisplayName("a wrong token in the FDF field gives the security violation page")
		void aWrongTokenInTheFdf() throws Exception
		{
			openAction(null);
			tokenColumn(true);
			tokenOfTheRowOnTheDataServer("tok-9f3a");

			postWith(new PDFServlet(access), submitted("servoy_action_id", "7", "servoy_action_token", "nope", "name", "New name"));

			assertTrue(writer.toString().contains("Security violation"), writer.toString());
			assertNothingStored();
		}

		@Test
		@DisplayName("a correct token in the FDF field stores the values but not the token")
		void aCorrectTokenInTheFdf() throws Exception
		{
			openAction(null);
			tokenColumn(true);
			tokenOfTheRowOnTheDataServer("tok-9f3a");
			when(access.getNextSequence("pdf_forms", "pdf_form_values", "fval_id")).thenReturn(Integer.valueOf(20));

			postWith(new PDFServlet(access), submitted("servoy_action_id", "7", "servoy_action_token", "tok-9f3a", "name", "New name", "city", "Utrecht"));

			assertTrue(writer.toString().contains("Data successfully stored"), writer.toString());
			assertTrue(statements.stream().anyMatch(s -> s[3].equals("[New name, 11]")), statements.toString());
			assertTrue(statements.stream().anyMatch(s -> s[3].contains("Utrecht")), statements.toString());
			assertTrue(statements.stream().anyMatch(s -> s[2].equals("update pdf_actions set closed = 1 where action_id = ?")), statements.toString());
			assertTrue(statements.stream().noneMatch(s -> String.join(" ", s).contains("servoy_action_token") || String.join(" ", s).contains("tok-9f3a")),
				statements.toString());
		}

		@Test
		@DisplayName("a correct token as parameter stores the values")
		void aCorrectTokenAsParameter() throws Exception
		{
			openAction(null);
			tokenColumn(true);
			tokenOfTheRowOnTheDataServer("tok-9f3a");
			when(request.getParameter("action_id")).thenReturn("7");
			when(request.getParameter("action_token")).thenReturn("tok-9f3a");

			postWith(new PDFServlet(access), submitted("name", "New name"));

			assertTrue(writer.toString().contains("Data successfully stored"), writer.toString());
			assertTrue(statements.stream().anyMatch(s -> s[3].equals("[New name, 11]")), statements.toString());
		}

		@Test
		@DisplayName("the column lookup is done once per servlet, over several requests")
		void theColumnLookupIsDoneOnce() throws Exception
		{
			openAction(null);
			DatabaseMetaData metaData = tokenColumn(true);
			tokenOfTheRowOnTheDataServer("tok-9f3a");
			when(request.getParameter("action_id")).thenReturn("7");
			when(request.getParameter("action_token")).thenReturn("tok-9f3a");
			PDFServlet shared = new PDFServlet(access);

			postWith(shared, submitted("name", "a"));
			postWith(shared, submitted("name", "b"));
			postWith(shared, submitted("name", "c"));

			verify(metaData, times(1)).getColumns(any(), any(), any(), any());
		}

		@Test
		@DisplayName("a failed metadata lookup is not cached: the next request retries and enforces the token")
		void aFailedLookupIsRetried() throws Exception
		{
			openAction(null);
			DatabaseMetaData metaData = mock(DatabaseMetaData.class);
			ResultSet columns = mock(ResultSet.class);
			when(columns.next()).thenReturn(true);
			when(metaData.getColumns(any(), any(), any(), any())).thenThrow(new SQLException("metadata not available")).thenReturn(columns);
			when(connection.getMetaData()).thenReturn(metaData);
			tokenOfTheRowOnTheDataServer("tok-9f3a");
			when(request.getParameter("action_id")).thenReturn("7");
			PDFServlet shared = new PDFServlet(access);

			// first request: the lookup fails, the column counts as absent for this request only
			postWith(shared, submitted("name", "New name"));
			assertTrue(writer.toString().contains("Data successfully stored"), writer.toString());
			statements.clear();
			// the servlet closed the writer of the first request: the second request gets its own
			StringWriter secondResponse = new StringWriter();
			when(response.getWriter()).thenReturn(new PrintWriter(secondResponse));

			// second request: the lookup is retried and works, the missing token is now refused
			postWith(shared, submitted("name", "New name"));
			assertTrue(secondResponse.toString().contains("Security violation"), secondResponse.toString());
			assertTrue(statements.isEmpty(), statements.toString());
			verify(metaData, times(2)).getColumns(any(), any(), any(), any());
		}

		@Test
		@DisplayName("no connection to the pdf_forms server: the column counts as absent and the lookup is retried on the next request")
		void noConnectionIsRetried() throws Exception
		{
			openAction(null);
			when(access.getDBServerConnection("pdf_forms", null)).thenReturn(null);
			tokenOfTheRowOnTheDataServer("tok-9f3a");
			when(request.getParameter("action_id")).thenReturn("7");
			PDFServlet shared = new PDFServlet(access);

			postWith(shared, submitted("name", "a"));
			assertTrue(writer.toString().contains("Data successfully stored"), writer.toString());
			assertFalse(writer.toString().contains("Security violation"), writer.toString());
			// the servlet closed the writer of the first request: the second request gets its own
			StringWriter secondResponse = new StringWriter();
			when(response.getWriter()).thenReturn(new PrintWriter(secondResponse));

			postWith(shared, submitted("name", "b"));

			assertTrue(secondResponse.toString().contains("Data successfully stored"), secondResponse.toString());
			assertFalse(secondResponse.toString().contains("Security violation"), secondResponse.toString());
			verify(dataServer, never()).performQuery(any(), any(), any(), any(), startsWith("select action_token"), any(), anyInt(), anyInt());
			verify(access, times(2)).getDBServerConnection("pdf_forms", null);
		}

		@Test
		@DisplayName("an exception while getting the connection: the column counts as absent and the lookup is retried on the next request")
		void aFailingConnectionIsRetried() throws Exception
		{
			openAction(null);
			when(access.getDBServerConnection("pdf_forms", null)).thenThrow(new IllegalStateException("no connection"));
			tokenOfTheRowOnTheDataServer("tok-9f3a");
			when(request.getParameter("action_id")).thenReturn("7");
			PDFServlet shared = new PDFServlet(access);

			postWith(shared, submitted("name", "a"));
			assertTrue(writer.toString().contains("Data successfully stored"), writer.toString());
			assertFalse(writer.toString().contains("Security violation"), writer.toString());
			// the servlet closed the writer of the first request: the second request gets its own
			StringWriter secondResponse = new StringWriter();
			when(response.getWriter()).thenReturn(new PrintWriter(secondResponse));

			postWith(shared, submitted("name", "b"));

			assertTrue(secondResponse.toString().contains("Data successfully stored"), secondResponse.toString());
			assertFalse(secondResponse.toString().contains("Security violation"), secondResponse.toString());
			verify(dataServer, never()).performQuery(any(), any(), any(), any(), startsWith("select action_token"), any(), anyInt(), anyInt());
			verify(access, times(2)).getDBServerConnection("pdf_forms", null);
		}

		@Test
		@DisplayName("no DDL is issued in the token paths")
		void noDdl() throws Exception
		{
			openAction(null);
			tokenColumn(true);
			tokenOfTheRowOnTheDataServer("tok-9f3a");
			when(request.getParameter("action_id")).thenReturn("7");
			when(request.getParameter("action_token")).thenReturn("tok-9f3a");

			postWith(new PDFServlet(access), submitted("name", "New name"));

			ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
			verify(dataServer, atLeastOnce()).performQuery(any(), any(), any(), isNull(), sql.capture(), any(), anyInt(), anyInt());
			List<String> all = new ArrayList<>(sql.getAllValues());
			statements.forEach(s -> all.add(s[2]));
			assertFalse(all.isEmpty());
			assertNoDdl(all);
			verify(connection, never()).createStatement();
			verify(connection, never()).prepareStatement(anyString());
		}
	}

	@Nested
	@DisplayName("GET pdf_form: overrideTemplateLocation")
	class OverrideTemplateLocation
	{
		private static final String OWN_GENERATED = "https://app.example:8443/servoy-service/pdf_forms/pdf_template/order.pdf?template_id=5";

		private void assertRefused(String value) throws Exception
		{
			verify(response).setStatus(HttpServletResponse.SC_BAD_REQUEST);
			verify(response).setContentType("text/html");
			assertTrue(writer.toString().contains("template location not allowed, contact the administrator"), writer.toString());
			assertFalse(writer.toString().contains(value), writer.toString());
			assertEquals(0, body.size());
			// the database is only read: no update, and the action is not closed
			verifyNoInteractions(dataServer);
			verify(connection, never()).createStatement();
			ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
			verify(connection, atLeastOnce()).prepareStatement(sql.capture());
			assertTrue(sql.getAllValues().stream().allMatch(s -> s.startsWith("select")), sql.getAllValues().toString());
			assertNoDdl(sql.getAllValues());
		}

		@ParameterizedTest
		@ValueSource(strings = { "https://evil.example/x.pdf", "file:///etc/passwd", "javascript:alert(1)", "relative.pdf", "/abs/x.pdf",
			"https://evil.example/x y", "https://evil.example/x\r\nInjected: 1" })
		@DisplayName("a foreign or malformed value is refused with 400 and the fixed page when the setting is empty")
		void foreignValueIsRefused(String value) throws Exception
		{
			action(1, 0);
			when(request.getParameter("action_id")).thenReturn("7");
			when(request.getParameter("overrideTemplateLocation")).thenReturn(value);

			get("/pdf_forms/pdf_form");

			assertRefused(value);
		}

		@Test
		@DisplayName("a lookalike of a listed host and a .. segment under a listed prefix are refused")
		void lookalikeHostIsRefused() throws Exception
		{
			action(1, 0);
			settings.setProperty(PDFServlet.ALLOWED_TEMPLATE_LOCATIONS_PROPERTY, "https://other.example");
			when(request.getParameter("action_id")).thenReturn("7");
			when(request.getParameter("overrideTemplateLocation")).thenReturn("https://other.example.evil.net/x.pdf");

			get("/pdf_forms/pdf_form");

			assertRefused("https://other.example.evil.net/x.pdf");
		}

		@Test
		@DisplayName("a .. segment under a listed prefix is refused")
		void dotSegmentUnderAListedPrefix() throws Exception
		{
			action(1, 0);
			settings.setProperty(PDFServlet.ALLOWED_TEMPLATE_LOCATIONS_PROPERTY, "https://other.example");
			when(request.getParameter("action_id")).thenReturn("7");
			when(request.getParameter("overrideTemplateLocation")).thenReturn("https://other.example/a/../x.pdf");

			get("/pdf_forms/pdf_form");

			assertRefused("https://other.example/a/../x.pdf");
		}

		@ParameterizedTest
		@ValueSource(strings = { OWN_GENERATED, OWN_GENERATED + "&rnd=42", "https://app.example:8443/servoy-service/pdf_forms/pdf_template/other.pdf?template_id=9" })
		@DisplayName("the own urls are accepted with an empty setting")
		void ownUrlsAreAccepted(String value) throws Exception
		{
			action(1, 0);
			when(request.getParameter("action_id")).thenReturn("7");
			when(request.getParameter("overrideTemplateLocation")).thenReturn(value);

			get("/pdf_forms/pdf_form");

			verify(response, never()).setStatus(HttpServletResponse.SC_BAD_REQUEST);
			assertEquals(value, new FDFDoc(body.toByteArray()).GetFile());
		}

		@Test
		@DisplayName("a value under pdf_forms_plugin_template_location is accepted with an empty setting")
		void theGenericLocationIsAccepted() throws Exception
		{
			action(1, 0);
			settings.setProperty(PDFServlet.TEMPLATE_LOCATION_PROPERTY, "https://cdn.example/templates");
			when(request.getParameter("action_id")).thenReturn("7");
			when(request.getParameter("overrideTemplateLocation")).thenReturn("https://cdn.example/templates/sub/x.pdf");

			get("/pdf_forms/pdf_form");

			verify(response, never()).setStatus(HttpServletResponse.SC_BAD_REQUEST);
			assertEquals("https://cdn.example/templates/sub/x.pdf", new FDFDoc(body.toByteArray()).GetFile());
		}

		@Test
		@DisplayName("without the parameter the generated url is used, unchanged")
		void withoutTheParameter() throws Exception
		{
			action(1, 0);
			when(request.getParameter("action_id")).thenReturn("7");

			get("/pdf_forms/pdf_form");

			verify(response, never()).setStatus(HttpServletResponse.SC_BAD_REQUEST);
			assertTrue(new FDFDoc(body.toByteArray()).GetFile().startsWith(OWN_GENERATED + "&rnd="));
		}
	}
}

