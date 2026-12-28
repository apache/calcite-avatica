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
package org.apache.calcite.avatica.remote;

import org.apache.calcite.avatica.AvaticaClientRuntimeException;
import org.apache.calcite.avatica.AvaticaConnection;
import org.apache.calcite.avatica.BuiltInConnectionProperty;
import org.apache.calcite.avatica.ConnectionSpec;
import org.apache.calcite.avatica.jdbc.JdbcMeta;
import org.apache.calcite.avatica.jdbc.JdbcMetaTestHelper;
import org.apache.calcite.avatica.server.HttpServer;

import com.google.common.base.Ticker;

import org.junit.AfterClass;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.Parameterized;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.List;
import java.util.Properties;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/**
 * Tests connection property synchronization when a server-side connection expires from the cache.
 */
@RunWith(Parameterized.class)
public class ConnectionPropertiesTest {
  private static final AvaticaServersForTest SERVERS = new AvaticaServersForTest();
  private static final AdjustableTicker TICKER = new AdjustableTicker();
  private static JdbcMeta jdbcMeta;

  private final String url;
  private final Properties clientReconnectProps = new Properties();

  @Parameterized.Parameters(name = "{0}")
  public static List<Object[]> parameters() throws Exception {
    Properties serverProperties = new Properties();
    serverProperties.setProperty("user", ConnectionSpec.HSQLDB.username);
    serverProperties.setProperty("password", ConnectionSpec.HSQLDB.password);
    serverProperties.setProperty(JdbcMeta.ConnectionCacheSettings.EXPIRY_DURATION.key(), "1");
    serverProperties.setProperty(JdbcMeta.ConnectionCacheSettings.EXPIRY_UNIT.key(),
        TimeUnit.SECONDS.name());
    jdbcMeta = JdbcMetaTestHelper.create(ConnectionSpec.HSQLDB.url, serverProperties, TICKER);
    SERVERS.startServers(jdbcMeta);
    return SERVERS.getJUnitParameters();
  }

  @AfterClass public static void afterClass() throws Exception {
    SERVERS.stopServers();
  }

  public ConnectionPropertiesTest(Driver.Serialization serialization, HttpServer server) {
    this.url = SERVERS.getJdbcUrl(server.getPort(), serialization);
    this.clientReconnectProps.setProperty(
        BuiltInConnectionProperty.TRANSPARENT_RECONNECTION.camelName(), "true");
  }

  @Test public void testConnectionPropertiesSync() throws Exception {
    ConnectionSpec.getDatabaseLock().lock();
    try (AvaticaConnection conn =
             (AvaticaConnection) DriverManager.getConnection(url, clientReconnectProps)) {
      conn.setAutoCommit(false);
      conn.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);

      // Sync connection properties to the remote server.
      try (Statement stmt = conn.createStatement()) {
        assertNotNull(stmt);
      }
      Connection remoteConn = JdbcMetaTestHelper.getConnectionIfPresent(jdbcMeta, conn.id);
      assertNotNull("initial remote connection", remoteConn);
      assertFalse("remoteConn.getAutoCommit()", remoteConn.getAutoCommit());
      assertEquals("remoteConn.getTransactionIsolation()",
          Connection.TRANSACTION_REPEATABLE_READ, remoteConn.getTransactionIsolation());

      // Advance the cache clock past the 1s expiry: the server evicts the connection, and the
      // client reopens it because transparent_reconnection is enabled.
      TICKER.advance(2, TimeUnit.SECONDS);

      try (Statement stmt = conn.createStatement()) {
        assertNotNull(stmt);
      }
      Connection remoteConn1 = JdbcMetaTestHelper.getConnectionIfPresent(jdbcMeta, conn.id);
      assertNotNull("reopened remote connection", remoteConn1);
      assertNotSame("expected a new remote connection after expiry", remoteConn, remoteConn1);
      assertTrue("expired remote connection should be closed", remoteConn.isClosed());
      assertFalse("remoteConn1.getAutoCommit()", remoteConn1.getAutoCommit());
      assertEquals("remoteConn1.getTransactionIsolation()",
          Connection.TRANSACTION_REPEATABLE_READ, remoteConn1.getTransactionIsolation());
    } finally {
      ConnectionSpec.getDatabaseLock().unlock();
    }
  }

  @Test public void testConnectionPropertiesSyncNoReconnect() throws Exception {
    ConnectionSpec.getDatabaseLock().lock();
    try (AvaticaConnection conn = (AvaticaConnection) DriverManager.getConnection(url)) {
      conn.setAutoCommit(false);
      conn.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);

      // Sync connection properties to the remote server.
      try (Statement stmt = conn.createStatement()) {
        assertNotNull(stmt);
      }
      Connection remoteConn = JdbcMetaTestHelper.getConnectionIfPresent(jdbcMeta, conn.id);
      assertNotNull("initial remote connection", remoteConn);
      assertFalse("remoteConn.getAutoCommit()", remoteConn.getAutoCommit());
      assertEquals("remoteConn.getTransactionIsolation()",
          Connection.TRANSACTION_REPEATABLE_READ, remoteConn.getTransactionIsolation());

      // Advance the cache clock past the 1s expiry; without transparent reconnection, use fails.
      TICKER.advance(2, TimeUnit.SECONDS);

      AvaticaClientRuntimeException e =
          assertThrows(AvaticaClientRuntimeException.class, conn::createStatement);
      assertEquals("errorCode for " + e,
          Service.ErrorResponse.MISSING_CONNECTION_ERROR_CODE, e.getErrorCode());
    } finally {
      ConnectionSpec.getDatabaseLock().unlock();
    }
  }

  /**
   * Thread-safe fake {@link Ticker} whose time advances only when tests call {@link #advance}.
   */
  private static final class AdjustableTicker extends Ticker {
    private final AtomicLong nanos = new AtomicLong();

    @Override public long read() {
      return nanos.get();
    }

    void advance(long amount, TimeUnit unit) {
      nanos.addAndGet(unit.toNanos(amount));
    }
  }
}

// End ConnectionPropertiesTest.java
