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
package org.apache.calcite.avatica.ha;

import org.apache.calcite.avatica.AvaticaConnection;
import org.apache.calcite.avatica.BuiltInConnectionProperty;
import org.apache.calcite.avatica.ConnectionConfig;
import org.apache.calcite.avatica.remote.AvaticaCommonsHttpClientImpl;
import org.apache.calcite.avatica.remote.AvaticaHttpClient;
import org.apache.calcite.avatica.remote.AvaticaHttpClientFactory;
import org.apache.calcite.avatica.remote.AvaticaHttpClientFactoryImpl;
import org.apache.calcite.avatica.remote.AvaticaServersForTest;
import org.apache.calcite.avatica.remote.Driver;
import org.apache.calcite.avatica.remote.KerberosConnection;
import org.apache.calcite.avatica.remote.RemoteProtobufService;
import org.apache.calcite.avatica.server.AvaticaProtobufHandler;
import org.apache.calcite.avatica.server.HttpServer;
import org.apache.calcite.avatica.server.Main;

import org.apache.hc.client5.http.ConnectTimeoutException;
import org.apache.hc.client5.http.HttpHostConnectException;

import org.junit.After;
import org.junit.AfterClass;
import org.junit.Before;
import org.junit.BeforeClass;
import org.junit.Test;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Field;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.net.URL;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.hamcrest.CoreMatchers.containsString;
import static org.hamcrest.CoreMatchers.either;
import static org.hamcrest.CoreMatchers.hasItem;
import static org.hamcrest.CoreMatchers.instanceOf;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/**
 * End-to-end tests for client-side load balancing and HA connection properties.
 */
public class ConnectionPropertiesHATest {
  private static final AvaticaServersForTest SERVERS = new AvaticaServersForTest();
  private static final String[] SERVER_ARGS = {
    AvaticaServersForTest.FullyRemoteJdbcMetaFactory.class.getName()
  };
  private static final int NO_OF_SERVERS = 3;
  private static final String HTTP_LOCALHOST = "http://localhost:";
  private static final String COMMA = ",";

  private static final List<HttpServer> STARTED_SERVERS = new ArrayList<>();
  private static int firstPort;
  private static String lbURLs = "";
  private static String[] urls;

  @BeforeClass public static void beforeClass() throws Exception {
    StringBuilder sb = new StringBuilder();
    for (int i = 0; i < NO_OF_SERVERS; i++) {
      HttpServer server = Main.start(SERVER_ARGS, 0, AvaticaProtobufHandler::new);
      STARTED_SERVERS.add(server);
      int port = server.getPort();
      if (i == 0) {
        firstPort = port;
      }
      sb.append(HTTP_LOCALHOST).append(port).append(COMMA);
    }
    lbURLs = sb.substring(0, sb.length() - 1);
    urls = lbURLs.split(COMMA);
  }

  @AfterClass public static void afterClass() throws Exception {
    for (HttpServer server : STARTED_SERVERS) {
      server.stop();
    }
    STARTED_SERVERS.clear();
  }

  @Before @After public void clearStrategyState() {
    RoundRobinLBStrategy.INSTANCE.configToIndexServedMap.clear();
    RoundRobinLBStrategy.INSTANCE.configToUrlListMap.clear();
    ShuffledRoundRobinLBStrategy.INSTANCE.configToIndexServedMap.clear();
    ShuffledRoundRobinLBStrategy.INSTANCE.configToUrlListMap.clear();
    SimulatingTimeoutHttpClientFactory.reset();
  }

  private static Properties lbProperties(Class<? extends LBStrategy> strategy, String lbUrls) {
    Properties properties = new Properties();
    properties.put(BuiltInConnectionProperty.USE_CLIENT_SIDE_LB.name(), "true");
    properties.put(BuiltInConnectionProperty.LB_URLS.name(), lbUrls);
    properties.put(BuiltInConnectionProperty.LB_STRATEGY.name(), strategy.getName());
    return properties;
  }

  @Test public void connectionPropertiesNoHATest() throws Exception {
    String url = SERVERS.getJdbcUrl(firstPort, Driver.Serialization.PROTOBUF);
    try (AvaticaConnection conn =
             (AvaticaConnection) DriverManager.getConnection(url, new Properties())) {
      assertNotNull(conn);
      assertEquals(urls[0], getConnectionURI(conn));
    }
  }

  @Test public void connectionPropertiesHATestRandomSelectLB() throws Exception {
    Properties properties = lbProperties(RandomSelectLBStrategy.class, lbURLs);
    String url = SERVERS.getJdbcUrl(firstPort, Driver.Serialization.PROTOBUF);
    Set<String> expectedUrls = new HashSet<>(Arrays.asList(urls));

    for (int i = 0; i < NO_OF_SERVERS; i++) {
      try (AvaticaConnection conn =
               (AvaticaConnection) DriverManager.getConnection(url, properties)) {
        assertThat("selected LB URL", expectedUrls, hasItem(getConnectionURI(conn)));
      }
    }
  }

  @Test public void connectionPropertiesHATestRoundRobinLB() throws Exception {
    Properties properties = lbProperties(RoundRobinLBStrategy.class, lbURLs);
    String url = SERVERS.getJdbcUrl(firstPort, Driver.Serialization.PROTOBUF);

    for (String expectedUrl : urls) {
      try (AvaticaConnection conn =
               (AvaticaConnection) DriverManager.getConnection(url, properties)) {
        assertEquals(expectedUrl, getConnectionURI(conn));
      }
    }
  }

  @Test public void connectionPropertiesHATestShuffledRoundRobinLB() throws Exception {
    Properties properties = lbProperties(ShuffledRoundRobinLBStrategy.class, lbURLs);
    String url = SERVERS.getJdbcUrl(firstPort, Driver.Serialization.PROTOBUF);

    List<String> firstCycle = new ArrayList<>(NO_OF_SERVERS);
    for (int i = 0; i < NO_OF_SERVERS; i++) {
      try (AvaticaConnection conn =
               (AvaticaConnection) DriverManager.getConnection(url, properties)) {
        firstCycle.add(getConnectionURI(conn));
      }
    }
    assertEquals("first cycle covers every configured URL once",
        new HashSet<>(Arrays.asList(urls)), new HashSet<>(firstCycle));

    List<String> secondCycle = new ArrayList<>(NO_OF_SERVERS);
    for (int i = 0; i < NO_OF_SERVERS; i++) {
      try (AvaticaConnection conn =
               (AvaticaConnection) DriverManager.getConnection(url, properties)) {
        secondCycle.add(getConnectionURI(conn));
      }
    }
    assertEquals("second cycle repeats shuffled order", firstCycle, secondCycle);
  }

  @Test public void connectionPropertiesHATestInvalidLB() {
    Properties properties = new Properties();
    properties.put(BuiltInConnectionProperty.USE_CLIENT_SIDE_LB.name(), "true");
    properties.put(BuiltInConnectionProperty.LB_URLS.name(), lbURLs);
    properties.put(BuiltInConnectionProperty.LB_STRATEGY.name(), "com.incorrect.badLb");
    String url = SERVERS.getJdbcUrl(firstPort, Driver.Serialization.PROTOBUF);

    RuntimeException re =
        assertThrows(RuntimeException.class, () -> DriverManager.getConnection(url, properties));
    assertThat("cause of " + re, re.getCause(), instanceOf(ClassNotFoundException.class));
  }

  @Test public void testConnectionPropertiesHATestLongURlList() throws Exception {
    StringBuilder sb = new StringBuilder(urls[0]);
    for (int i = 1; i < 1000; i++) {
      sb.append(COMMA).append("http://localhost:").append(20000 + i);
    }
    Properties properties = lbProperties(RoundRobinLBStrategy.class, sb.toString());
    String url = SERVERS.getJdbcUrl(firstPort, Driver.Serialization.PROTOBUF);

    try (AvaticaConnection conn =
             (AvaticaConnection) DriverManager.getConnection(url, properties)) {
      assertEquals(urls[0], getConnectionURI(conn));
    }
  }

  @Test public void testConnectionPropertiesHATestInvalidLBUrl() {
    Properties properties =
        lbProperties(RoundRobinLBStrategy.class, "http://nonexistent.invalid:1");
    properties.put(BuiltInConnectionProperty.LB_CONNECTION_FAILOVER_RETRIES.name(), "0");
    properties.put(BuiltInConnectionProperty.HTTP_CONNECTION_TIMEOUT.name(), "300");
    String url = SERVERS.getJdbcUrl(firstPort, Driver.Serialization.PROTOBUF);

    RuntimeException re =
        assertThrows(RuntimeException.class, () -> DriverManager.getConnection(url, properties));
    assertThat("cause of " + re, re.getCause(), instanceOf(UnknownHostException.class));
  }

  @Test public void testConnectionPropertiesHALBFailover() throws Exception {
    AtomicBoolean failedServerContacted = new AtomicBoolean(false);
    try (ServerSocket failingServer =
             new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
      Thread rejectOnce = new Thread(() -> {
        try (Socket client = failingServer.accept();
             InputStream in = new BufferedInputStream(client.getInputStream());
             OutputStream out = client.getOutputStream()) {
          failedServerContacted.set(true);
          drainHttpRequest(in);
          out.write("HTTP/1.1 502 Bad Gateway\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
              .getBytes(StandardCharsets.US_ASCII));
          out.flush();
        } catch (IOException ignored) {
          // ServerSocket closed during teardown.
        }
      });
      rejectOnce.setDaemon(true);
      rejectOnce.start();

      String failingUrl = HTTP_LOCALHOST + failingServer.getLocalPort();
      Properties properties =
          lbProperties(RoundRobinLBStrategy.class, failingUrl + COMMA + urls[0]);
      properties.put(BuiltInConnectionProperty.LB_CONNECTION_FAILOVER_RETRIES.name(), "1");
      properties.put(BuiltInConnectionProperty.LB_CONNECTION_FAILOVER_SLEEP_TIME.name(), "1");
      properties.put(BuiltInConnectionProperty.HTTP_CONNECTION_TIMEOUT.name(), "300");

      String url = SERVERS.getJdbcUrl(firstPort, Driver.Serialization.PROTOBUF);
      try (AvaticaConnection connection =
               (AvaticaConnection) DriverManager.getConnection(url, properties)) {
        assertEquals(urls[0], getConnectionURI(connection));
      }
      rejectOnce.join(1000);
      assertTrue("failing first LB URL should have been contacted before failover",
          failedServerContacted.get());
    }
  }

  private static void drainHttpRequest(InputStream in) throws IOException {
    int contentLength = 0;
    String line;
    while ((line = readAsciiLine(in)) != null && !line.isEmpty()) {
      String lower = line.toLowerCase(Locale.ROOT);
      if (lower.startsWith("content-length:")) {
        contentLength = Integer.parseInt(line.substring("content-length:".length()).trim());
      }
    }
    int remaining = contentLength;
    byte[] buffer = new byte[1024];
    while (remaining > 0) {
      int n = in.read(buffer, 0, Math.min(buffer.length, remaining));
      if (n < 0) {
        break;
      }
      remaining -= n;
    }
  }

  private static String readAsciiLine(InputStream in) throws IOException {
    StringBuilder buf = new StringBuilder();
    int b;
    while ((b = in.read()) != -1) {
      if (b == '\n') {
        break;
      }
      if (b != '\r') {
        buf.append((char) (b & 0xff));
      }
    }
    if (b == -1 && buf.length() == 0) {
      return null;
    }
    return buf.toString();
  }

  @Test public void testConnectionPropertiesHALBFailoverAfterConnectTimeout() throws Exception {
    SimulatingTimeoutHttpClientFactory.REMAINING_TIMEOUT_FAILURES.set(1);
    Properties properties =
        lbProperties(RoundRobinLBStrategy.class, "http://127.0.0.1:1" + COMMA + urls[0]);
    properties.put(BuiltInConnectionProperty.LB_CONNECTION_FAILOVER_RETRIES.name(), "1");
    properties.put(BuiltInConnectionProperty.LB_CONNECTION_FAILOVER_SLEEP_TIME.name(), "1");
    properties.put(BuiltInConnectionProperty.HTTP_CONNECTION_TIMEOUT.name(), "500");
    properties.put(BuiltInConnectionProperty.HTTP_CLIENT_FACTORY.name(),
        SimulatingTimeoutHttpClientFactory.class.getName());

    String url = SERVERS.getJdbcUrl(firstPort, Driver.Serialization.PROTOBUF);
    try (AvaticaConnection connection =
             (AvaticaConnection) DriverManager.getConnection(url, properties)) {
      assertEquals(urls[0], getConnectionURI(connection));
    }
    assertEquals("URLs that timed out", Collections.singletonList("http://127.0.0.1:1"),
        SimulatingTimeoutHttpClientFactory.ATTEMPTED_URLS);
  }

  @Test public void testConnectionPropertiesHAHttpConnectionTimeout() {
    // Omit LB_STRATEGY so default load-balancing strategy resolution is also exercised end to end.
    Properties properties = new Properties();
    properties.put(BuiltInConnectionProperty.USE_CLIENT_SIDE_LB.name(), "true");
    properties.put(BuiltInConnectionProperty.LB_URLS.name(), "http://127.0.0.1:1");
    properties.put(BuiltInConnectionProperty.HTTP_CONNECTION_TIMEOUT.name(), "5000");
    properties.put(BuiltInConnectionProperty.LB_CONNECTION_FAILOVER_RETRIES.name(), "0");
    properties.put(BuiltInConnectionProperty.HTTP_CLIENT_FACTORY.name(),
        SimulatingTimeoutHttpClientFactory.class.getName());
    String url = SERVERS.getJdbcUrl(firstPort, Driver.Serialization.PROTOBUF);

    RuntimeException re =
        assertThrows(RuntimeException.class, () -> DriverManager.getConnection(url, properties));
    assertThat("cause of " + re, re.getCause(), instanceOf(ConnectTimeoutException.class));
    assertEquals("URLs attempted with retries=0", Collections.singletonList("http://127.0.0.1:1"),
        SimulatingTimeoutHttpClientFactory.ATTEMPTED_URLS);
    assertEquals("HTTP_CONNECTION_TIMEOUT ms passed to the client factory", (Long) 5_000L,
        SimulatingTimeoutHttpClientFactory.OBSERVED_TIMEOUT.get());
  }

  @Test public void testConnectionPropertiesHAFailoverRetriesExhausted() {
    Properties properties = lbProperties(RoundRobinLBStrategy.class,
        "http://127.0.0.1:1,http://127.0.0.1:2,http://127.0.0.1:3");
    properties.put(BuiltInConnectionProperty.HTTP_CONNECTION_TIMEOUT.name(), "500");
    properties.put(BuiltInConnectionProperty.LB_CONNECTION_FAILOVER_RETRIES.name(), "2");
    properties.put(BuiltInConnectionProperty.LB_CONNECTION_FAILOVER_SLEEP_TIME.name(), "0");
    properties.put(BuiltInConnectionProperty.HTTP_CLIENT_FACTORY.name(),
        SimulatingTimeoutHttpClientFactory.class.getName());
    String url = SERVERS.getJdbcUrl(firstPort, Driver.Serialization.PROTOBUF);

    RuntimeException re =
        assertThrows(RuntimeException.class, () -> DriverManager.getConnection(url, properties));
    assertThat("cause of " + re, re.getCause(), instanceOf(ConnectTimeoutException.class));
    assertEquals("1 initial attempt plus 2 retries",
        Arrays.asList("http://127.0.0.1:1", "http://127.0.0.1:2", "http://127.0.0.1:3"),
        SimulatingTimeoutHttpClientFactory.ATTEMPTED_URLS);
  }

  @Test public void testConnectionPropertiesCreateStatementAfterDisconnect() throws Exception {
    HttpServer avaticaServer = Main.start(SERVER_ARGS, 0, AvaticaProtobufHandler::new);
    int testServerPort = avaticaServer.getPort();
    try {
      String lbUrls = HTTP_LOCALHOST + testServerPort + COMMA + lbURLs;
      Properties properties = lbProperties(RoundRobinLBStrategy.class, lbUrls);
      properties.put(BuiltInConnectionProperty.LB_CONNECTION_FAILOVER_RETRIES.name(), "2");
      properties.put(BuiltInConnectionProperty.LB_CONNECTION_FAILOVER_SLEEP_TIME.name(), "0");
      properties.put(BuiltInConnectionProperty.HTTP_CONNECTION_TIMEOUT.name(), "300");

      String url = SERVERS.getJdbcUrl(testServerPort, Driver.Serialization.PROTOBUF);
      AvaticaConnection conn = null;
      Statement stmt = null;
      try {
        conn = (AvaticaConnection) DriverManager.getConnection(url, properties);
        stmt = conn.createStatement();
        final Statement openStmt = stmt;
        final AvaticaConnection openConn = conn;
        String tableName = "TEST_TABLE";
        assertFalse(openStmt.execute("DROP TABLE IF EXISTS " + tableName));
        assertFalse(openStmt.execute(
            "CREATE TABLE " + tableName + " (pk integer, msg varchar(10))"));
        assertEquals(1, openStmt.executeUpdate(
            "INSERT INTO " + tableName + " VALUES(1, 'abcd')"));

        try (ResultSet results = openStmt.executeQuery("SELECT count(1) FROM " + tableName)) {
          assertNotNull(results);
          assertTrue(results.next());
          assertEquals(1, results.getInt(1));
        }

        // Stop the server backing this connection.
        avaticaServer.stop();
        avaticaServer = null;

        // Executing on an existing statement fails with SQLException.
        SQLException sqlException = assertThrows(SQLException.class,
            () -> openStmt.execute("SELECT count(1) FROM " + tableName));
        assertThat("message of " + sqlException,
            sqlException.getMessage().toLowerCase(Locale.ROOT),
            either(containsString("connection refused"))
                .or(containsString("connection abort"))
                .or(containsString("connection reset")));

        // Creating a new statement on the disconnected connection fails with
        // HttpHostConnectException.
        RuntimeException runtimeException = assertThrows(RuntimeException.class, () -> {
          Statement stmt2 = openConn.createStatement();
          stmt2.execute("SELECT count(1) FROM " + tableName);
        });
        assertThat("cause of " + runtimeException, runtimeException.getCause(),
            instanceOf(HttpHostConnectException.class));
        assertThat("message of " + runtimeException,
            runtimeException.getMessage().toLowerCase(Locale.ROOT),
            containsString("connection refused"));
      } finally {
        closeQuietly(stmt);
        closeQuietly(conn);
      }
    } finally {
      if (avaticaServer != null) {
        avaticaServer.stop();
      }
    }
  }

  private static void closeQuietly(AutoCloseable closeable) {
    if (closeable != null) {
      try {
        closeable.close();
      } catch (Exception ignored) {
        // Expected when the backing server has already been stopped.
      }
    }
  }

  @Test public void testShuffledRoundRobinLBStrategyThreadSafe() throws Exception {
    Properties properties = lbProperties(ShuffledRoundRobinLBStrategy.class, lbURLs);
    String url = SERVERS.getJdbcUrl(firstPort, Driver.Serialization.PROTOBUF);

    List<String> uris = openTwoConcurrentConnections(url, properties);
    assertNotEquals("concurrent connections should hit distinct hosts", uris.get(0), uris.get(1));
  }

  @Test public void testRoundRobinLBStrategyThreadSafe() throws Exception {
    Properties properties = lbProperties(RoundRobinLBStrategy.class, lbURLs);
    String url = SERVERS.getJdbcUrl(firstPort, Driver.Serialization.PROTOBUF);

    List<String> uris = openTwoConcurrentConnections(url, properties);
    assertNotEquals("concurrent connections should hit distinct hosts", uris.get(0), uris.get(1));
    assertEquals("concurrent round-robin should serve first two URLs",
        new HashSet<>(Arrays.asList(urls[0], urls[1])), new HashSet<>(uris));
  }

  private List<String> openTwoConcurrentConnections(String url, Properties properties)
      throws Exception {
    CyclicBarrier barrier = new CyclicBarrier(2);
    Callable<String> callable = () -> {
      barrier.await();
      try (AvaticaConnection conn =
               (AvaticaConnection) DriverManager.getConnection(url, properties)) {
        assertNotNull(conn);
        return getConnectionURI(conn);
      }
    };
    ExecutorService executorService = Executors.newFixedThreadPool(2);
    try {
      Future<String> result1 = executorService.submit(callable);
      Future<String> result2 = executorService.submit(callable);
      return Arrays.asList(result1.get(), result2.get());
    } finally {
      executorService.shutdownNow();
    }
  }

  private String getConnectionURI(AvaticaConnection conn)
      throws NoSuchFieldException, IllegalAccessException {
    Field fService = AvaticaConnection.class.getDeclaredField("service");
    fService.setAccessible(true);
    RemoteProtobufService service = (RemoteProtobufService) fService.get(conn);

    Field fClient = RemoteProtobufService.class.getDeclaredField("client");
    fClient.setAccessible(true);
    AvaticaHttpClient client = (AvaticaHttpClient) fClient.get(service);

    Field fUri = AvaticaCommonsHttpClientImpl.class.getDeclaredField("uri");
    fUri.setAccessible(true);
    URI uri = (URI) fUri.get(client);

    return uri.toString();
  }

  /**
   * Creates clients that fail every request with the exception that
   * {@link AvaticaCommonsHttpClientImpl} throws after a connect timeout. Once
   * {@link #REMAINING_TIMEOUT_FAILURES} is zero, the factory returns clients that connect normally.
   */
  public static class SimulatingTimeoutHttpClientFactory implements AvaticaHttpClientFactory {
    /** Connect timeout, in milliseconds, configured for the last request that failed. */
    static final AtomicReference<Long> OBSERVED_TIMEOUT = new AtomicReference<>();
    /** URLs of the requests that failed with the simulated timeout, in the order of attempts. */
    static final List<String> ATTEMPTED_URLS = new CopyOnWriteArrayList<>();
    /** Number of client creations that simulate a connect timeout; negative means all. */
    static final AtomicInteger REMAINING_TIMEOUT_FAILURES = new AtomicInteger(-1);

    static void reset() {
      OBSERVED_TIMEOUT.set(null);
      ATTEMPTED_URLS.clear();
      REMAINING_TIMEOUT_FAILURES.set(-1);
    }

    @Override public AvaticaHttpClient getClient(URL url, ConnectionConfig config,
        KerberosConnection kerberosUtil) {
      int remaining = REMAINING_TIMEOUT_FAILURES.get();
      if (remaining == 0) {
        return new AvaticaHttpClientFactoryImpl().getClient(url, config, kerberosUtil);
      }
      if (remaining > 0) {
        REMAINING_TIMEOUT_FAILURES.decrementAndGet();
      }
      return request -> {
        ATTEMPTED_URLS.add(url.toString());
        OBSERVED_TIMEOUT.set(config.getHttpConnectionTimeout());
        throw new RuntimeException(new ConnectTimeoutException("simulated connect timeout"));
      };
    }
  }
}

// End ConnectionPropertiesHATest.java
