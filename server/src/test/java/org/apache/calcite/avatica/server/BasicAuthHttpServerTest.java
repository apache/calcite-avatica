/*
 * Licensed to the Apache Software Foundation (ASF) under one or more
 * contributor license agreements.  See the NOTICE file distributed with
 * this work for additional information regarding copyright ownership.
 * The ASF licenses this file to you under the Apache License, Version 2.0
 * (the "License"); you may not use this file except in compliance with
 * the License.  You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package org.apache.calcite.avatica.server;

import org.apache.calcite.avatica.AvaticaClientRuntimeException;
import org.apache.calcite.avatica.AvaticaConnection;
import org.apache.calcite.avatica.AvaticaStatement;
import org.apache.calcite.avatica.ConnectionSpec;
import org.apache.calcite.avatica.jdbc.JdbcMeta;
import org.apache.calcite.avatica.remote.Driver;
import org.apache.calcite.avatica.remote.LocalService;
import org.apache.calcite.avatica.remote.Service;
import org.apache.calcite.avatica.util.Sources;

import org.junit.AfterClass;
import org.junit.BeforeClass;
import org.junit.Test;

import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URL;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.Properties;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.core.StringContains.containsString;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Test class for HTTP Basic authentication.
 */
public class BasicAuthHttpServerTest extends HttpAuthBase {

  private static final ConnectionSpec CONNECTION_SPEC = ConnectionSpec.HSQLDB;
  private static HttpServer server;
  private static String url;

  @BeforeClass public static void startServer() throws Exception {
    final String userPropertiesFile = Sources.of(
        BasicAuthHttpServerTest.class.getResource("/auth-users.properties")).file()
            .getAbsolutePath();
    assertNotNull("Could not find properties file for basic auth users", userPropertiesFile);

    // Create a LocalService around HSQLDB
    final JdbcMeta jdbcMeta = new JdbcMeta(CONNECTION_SPEC.url,
        CONNECTION_SPEC.username, CONNECTION_SPEC.password);
    LocalService service = new LocalService(jdbcMeta);

    server = new HttpServer.Builder()
        .withBasicAuthentication(userPropertiesFile, new String[] { "users" })
        .withHandler(service, Driver.Serialization.PROTOBUF)
        .withPort(0)
        .build();
    server.start();

    url = "jdbc:avatica:remote:url=http://localhost:" + server.getPort()
        + ";authentication=BASIC;serialization=PROTOBUF";

    // Create and grant permissions to our users
    createHsqldbUsers();
  }

  @AfterClass public static void stopServer() throws Exception {
    if (null != server) {
      server.stop();
    }
  }

  /** Connection and statement ids are resolved per authenticated user: ids
   * that belong to one user's connection are unknown in requests made by
   * another user. */
  @Test public void testConnectionIsScopedToItsUser() throws Exception {
    final Properties props1 = new Properties();
    props1.put("avatica_user", "USER2");
    props1.put("avatica_password", "password2");
    props1.put("user", "USER2");
    props1.put("password", "password2");
    final Properties props2 = new Properties();
    props2.put("avatica_user", "USER3");
    props2.put("avatica_password", "password3");
    props2.put("user", "USER3");
    props2.put("password", "password3");

    try (Connection conn1 = DriverManager.getConnection(url, props1);
         Statement stmt1 = conn1.createStatement();
         Connection conn2 = DriverManager.getConnection(url, props2)) {
      stmt1.execute("DROP TABLE IF EXISTS CONN_SCOPE_ITEMS");
      stmt1.execute("CREATE TABLE CONN_SCOPE_ITEMS (id INT)");
      stmt1.execute("INSERT INTO CONN_SCOPE_ITEMS VALUES (1), (2)");
      try (ResultSet rs = stmt1.executeQuery("SELECT id FROM CONN_SCOPE_ITEMS")) {
        assertTrue(rs.next());
      }

      final String connId1 = conn1.unwrap(AvaticaConnection.class).id;
      final int stmtId1 = stmt1.unwrap(AvaticaStatement.class).getId();
      final String connId2 = conn2.unwrap(AvaticaConnection.class).id;
      // Sends requests authenticated as USER3
      final Service service2 = conn2.unwrap(AvaticaConnection.class).getService();

      // As USER3, stmtId1 is unknown under either connection id, and the
      // server reports it as a missing statement.
      for (String connId : new String[] {connId2, connId1}) {
        final Service.FetchResponse fetch =
            service2.apply(new Service.FetchRequest(connId, stmtId1, 0, 100));
        assertTrue(fetch.missingStatement);
        // Over protobuf, an absent frame arrives as an empty one.
        assertTrue(fetch.frame == null || !fetch.frame.rows.iterator().hasNext());
        final Service.ExecuteResponse execute =
            service2.apply(
                new Service.PrepareAndExecuteRequest(connId, stmtId1,
                    "SELECT COUNT(*) FROM CONN_SCOPE_ITEMS", -1));
        assertTrue(execute.missingStatement);
        assertTrue(execute.results == null || execute.results.isEmpty());
      }
      // As USER3, connId1 is an unknown connection.
      final AvaticaClientRuntimeException e =
          assertThrows(AvaticaClientRuntimeException.class, () ->
              service2.apply(new Service.CreateStatementRequest(connId1)));
      assertEquals(Service.ErrorResponse.MISSING_CONNECTION_ERROR_CODE, e.getErrorCode());
      // Closing an unknown statement or connection is a no-op.
      service2.apply(new Service.CloseStatementRequest(connId1, stmtId1));
      service2.apply(new Service.CloseConnectionRequest(connId1));

      // For USER2, conn1 and stmt1 work as before.
      try (ResultSet rs = stmt1.executeQuery("SELECT COUNT(*) FROM CONN_SCOPE_ITEMS")) {
        assertTrue(rs.next());
        assertEquals(2, rs.getInt(1));
      }
      stmt1.execute("DROP TABLE CONN_SCOPE_ITEMS");
    }
  }

  @Test public void testDisallowedAvaticaAllowedDbUser() throws Exception {
    // Allowed by avatica and hsqldb
    final Properties props = new Properties();
    props.put("avatica_user", "USER2");
    props.put("avatica_password", "foo");
    props.put("user", "USER2");
    props.put("password", "password2");

    try {
      readWriteData(url, "INVALID_AVATICA_USER_VALID_DB_USER", props);
      fail("Expected an exception");
    } catch (RuntimeException e) {
      assertThat(e.getMessage(), containsString("HTTP/401"));
    }
  }

  @Test public void testDisallowedAvaticaNoDbUser() throws Exception {
    // Allowed by avatica and hsqldb
    final Properties props = new Properties();
    props.put("avatica_user", "USER2");
    props.put("avatica_password", "password2");

    readWriteData(url, "INVALID_AVATICA_USER_NO_DB_USER", props);
  }

  @Test public void testValidUser() throws Exception {
    // Allowed by avatica and hsqldb
    final Properties props = new Properties();
    props.put("avatica_user", "USER2");
    props.put("avatica_password", "password2");
    props.put("user", "USER2");
    props.put("password", "password2");

    readWriteData(url, "VALID_USER", props);
  }

  @Test public void testInvalidUser() throws Exception {
    // Denied by avatica
    final Properties props = new Properties();
    props.put("user", "foo");
    props.put("password", "bar");

    try {
      readWriteData(url, "INVALID_USER", props);
      fail("Expected an exception");
    } catch (RuntimeException e) {
      assertThat(e.getMessage(), containsString("HTTP/401"));
    }
  }

  @Test public void testUserWithDisallowedRole() throws Exception {
    // Disallowed by avatica
    final Properties props = new Properties();
    props.put("avatica_user", "USER4");
    props.put("avatica_password", "password4");

    try {
      readWriteData(url, "DISALLOWED_AVATICA_USER", props);
      fail("Expected an exception");
    } catch (RuntimeException e) {
      assertThat(e.getMessage(), containsString("HTTP/403"));
    }
  }

  @Test public void testDisallowedDbUser() throws Exception {
    // Disallowed by hsqldb, allowed by avatica
    final Properties props = new Properties();
    props.put("avatica_user", "USER1");
    props.put("avatica_password", "password1");
    props.put("user", "USER1");
    props.put("password", "password1");

    try {
      readWriteData(url, "DISALLOWED_DB_USER", props);
      fail("Expected an exception");
    } catch (RuntimeException e) {
      assertEquals("Remote driver error: RuntimeException: "
          + "java.sql.SQLInvalidAuthorizationSpecException: invalid authorization specification"
          + " - not found: USER1"
          + " -> SQLInvalidAuthorizationSpecException: invalid authorization specification - "
          + "not found: USER1"
          + " -> HsqlException: invalid authorization specification - not found: USER1",
          e.getMessage());
    }
  }

  @Test
  public void testServerVersionNotReturnedForUnauthorisedAccess() throws Exception {
    URL httpServerUrl = new URI("http://localhost:" + server.getPort()).toURL();
    HttpURLConnection conn = (HttpURLConnection) httpServerUrl.openConnection();
    conn.setRequestMethod("GET");
    assertEquals("Unauthorized response status code", 401, conn.getResponseCode());
    assertNull("Server information was not expected", conn.getHeaderField("server"));
  }
}

// End BasicAuthHttpServerTest.java
