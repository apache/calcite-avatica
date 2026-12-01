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
package org.apache.calcite.avatica.jdbc;

import org.apache.calcite.avatica.AvaticaPreparedStatement;
import org.apache.calcite.avatica.ColumnMetaData;
import org.apache.calcite.avatica.ConnectionPropertiesImpl;
import org.apache.calcite.avatica.Meta;
import org.apache.calcite.avatica.Meta.ConnectionHandle;
import org.apache.calcite.avatica.Meta.Signature;
import org.apache.calcite.avatica.Meta.StatementHandle;
import org.apache.calcite.avatica.NoSuchConnectionException;
import org.apache.calcite.avatica.NoSuchStatementException;
import org.apache.calcite.avatica.QueryState;
import org.apache.calcite.avatica.remote.RemoteUserContext;
import org.apache.calcite.avatica.remote.TypedValue;

import com.google.common.cache.Cache;

import org.junit.Test;
import org.mockito.Mockito;

import java.sql.Connection;
import java.sql.ParameterMetaData;
import java.sql.PreparedStatement;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.hamcrest.CoreMatchers.containsString;
import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.CoreMatchers.nullValue;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.fail;

/**
 * Unit tests for {@link JdbcMeta}.
 */
public class JdbcMetaTest {

  @Test public void testExceptionPropagation() throws SQLException {
    JdbcMeta meta = new JdbcMeta("url");
    final Throwable e = new Exception();
    final RuntimeException rte;
    try {
      meta.propagate(e);
      fail("Expected an exception to be thrown");
    } catch (RuntimeException caughtException) {
      rte = caughtException;
      assertThat(rte.getCause(), is(e));
    }
  }

  @Test public void testPrepareSetsMaxRows() throws Exception {
    final String id = UUID.randomUUID().toString();
    final String sql = "SELECT * FROM FOO";
    final int maxRows = 500;
    final ConnectionHandle ch = new ConnectionHandle(id);
    final AtomicInteger statementIdGenerator = new AtomicInteger(0);

    JdbcMeta meta = Mockito.mock(JdbcMeta.class);
    Connection connection = Mockito.mock(Connection.class);
    PreparedStatement statement = Mockito.mock(PreparedStatement.class);
    ResultSetMetaData resultSetMetaData = Mockito.mock(ResultSetMetaData.class);
    ParameterMetaData parameterMetaData = Mockito.mock(ParameterMetaData.class);
    @SuppressWarnings("unchecked")
    Cache<Integer, StatementInfo> statementCache =
        (Cache<Integer, StatementInfo>) Mockito.mock(Cache.class);

    Mockito.when(meta.getStatementIdGenerator()).thenReturn(statementIdGenerator);
    Mockito.when(meta.getStatementCache()).thenReturn(statementCache);
    Mockito.when(meta.getConnection(id)).thenReturn(connection);
    Mockito.when(connection.prepareStatement(sql)).thenReturn(statement);
    Mockito.when(statement.isWrapperFor(AvaticaPreparedStatement.class)).thenReturn(false);
    Mockito.when(statement.getMetaData()).thenReturn(resultSetMetaData);
    Mockito.when(statement.getParameterMetaData()).thenReturn(parameterMetaData);
    // Call the real methods
    Mockito.doCallRealMethod().when(meta).setMaxRows(statement, maxRows);
    Mockito.doCallRealMethod().when(meta).prepare(ch, sql, maxRows);

    meta.prepare(ch, sql, maxRows);

    Mockito.verify(statement).setMaxRows(maxRows);
  }

  @Test public void testPrepareAndExecuteSetsMaxRows() throws Exception {
    final String id = UUID.randomUUID().toString();
    final int statementId = 12345;
    final String sql = "SELECT * FROM FOO";
    final int maxRows = 500;

    JdbcMeta meta = Mockito.mock(JdbcMeta.class);
    PreparedStatement statement = Mockito.mock(PreparedStatement.class);
    @SuppressWarnings("unchecked")
    Cache<Integer, StatementInfo> statementCache =
        (Cache<Integer, StatementInfo>) Mockito.mock(Cache.class);
    Signature signature = Mockito.mock(Signature.class);

    final StatementInfo statementInfo = new StatementInfo(id, null, statement);
    final StatementHandle statementHandle = new StatementHandle(id, statementId, signature);

    Mockito.when(meta.getStatementCache()).thenReturn(statementCache);
    Mockito.when(statementCache.getIfPresent(statementId)).thenReturn(statementInfo);
    Mockito.when(statement.getResultSet()).thenReturn(null);
    // The real methods
    Mockito.when(meta.prepareAndExecute(statementHandle, sql, maxRows, 50, null))
        .thenCallRealMethod();
    Mockito.doCallRealMethod().when(meta).setMaxRows(statement, maxRows);

    // Call our method
    meta.prepareAndExecute(statementHandle, sql, maxRows, 50, null);

    // Verify we called setMaxRows with the right value
    Mockito.verify(statement).setMaxRows(maxRows);
  }

  @Test public void testPrepareNoParams() throws Exception {
    final String id = UUID.randomUUID().toString();
    final int statementId = 12345;
    final int maxRows = 500;

    JdbcMeta meta = Mockito.mock(JdbcMeta.class);

    @SuppressWarnings("unchecked")
    Cache<Integer, StatementInfo> statementCache =
        (Cache<Integer, StatementInfo>) Mockito.mock(Cache.class);

    PreparedStatement statement = Mockito.mock(PreparedStatement.class);
    Signature signature = Mockito.mock(Signature.class);

    final StatementInfo statementInfo = new StatementInfo(id, null, statement);
    final StatementHandle statementHandle = new StatementHandle(id, statementId, signature);

    Mockito.when(meta.getStatementCache()).thenReturn(statementCache);
    Mockito.when(statementCache.getIfPresent(statementId)).thenReturn(statementInfo);
    Mockito.when(statement.getResultSet()).thenReturn(null);
    // The real methods
    Mockito.when(meta.execute(statementHandle, null, maxRows)).thenCallRealMethod();

    // Call our method
    meta.execute(statementHandle, null, maxRows);

    // Make sure we call execute and there is no exception
    Mockito.verify(statement).execute();
  }

  @Test public void testConcurrentConnectionOpening() throws Exception {
    final Map<String, String> properties = Collections.emptyMap();
    final Connection conn = Mockito.mock(Connection.class);
    // Override JdbcMeta to shim in a fake Connection object. Irrelevant for the test
    JdbcMeta meta = new JdbcMeta("jdbc:url") {
      @Override protected Connection createConnection(String url, Properties info) {
        return conn;
      }
    };

    ConnectionHandle ch1 = new ConnectionHandle("id1");
    meta.openConnection(ch1, properties);

    assertEquals(conn, meta.getConnectionCache().getIfPresent(ch1.id));
    try {
      meta.openConnection(ch1, properties);
      fail("Should not be allowed to open two connections with the same ID");
    } catch (RuntimeException e) {
      // pass
    }
    // Cached object should not change
    assertEquals(conn, meta.getConnectionCache().getIfPresent(ch1.id));
  }

  @Test public void testRacingConnectionOpens() throws Exception {
    final Map<String, String> properties = Collections.emptyMap();
    final Connection conn1 = Mockito.mock(Connection.class);
    final Connection conn2 = Mockito.mock(Connection.class);
    final ConnectionHandle ch1 = new ConnectionHandle("id1");
    // Override JdbcMeta to shim in a fake Connection object. Irrelevant for the test
    JdbcMeta meta = new JdbcMeta("jdbc:url") {
      @Override protected Connection createConnection(String url, Properties info) {
        // Hack to mimic the race condition of a connection being cached by another thread.
        getConnectionCache().put(ch1.id, conn1);
        // Return our "newly created" connectino
        return conn2;
      }
    };

    try {
      meta.openConnection(ch1, properties);
      fail("Should see an exception when the cache already contained our connection after"
          + " creating it");
    } catch (RuntimeException e) {
      // pass
    }
    // Our opened connection should get closed when this race condition happens
    Mockito.verify(conn2).close();
  }

  private static Set<String> setOf(String... names) {
    return new HashSet<>(java.util.Arrays.asList(names));
  }

  @Test public void testCheckClientPropertiesNoRulesConfigured() {
    // With both lists null, every client name is passed through.
    JdbcMeta.checkClientProperties(null, null,
        Collections.singletonMap("anything", "v"));
  }

  @Test public void testCheckClientPropertiesDenylistRejectsListedName() {
    final ForbiddenConnectionPropertyException e =
        assertThrows(ForbiddenConnectionPropertyException.class, () ->
            JdbcMeta.checkClientProperties(setOf("propA", "propB"), null,
                Collections.singletonMap("propA", "v")));
    assertThat(e.getPropertyName(), is("propA"));
    assertThat(e.getRule(), is(ForbiddenConnectionPropertyException.Rule.DENYLIST));
    assertThat(e.getMessage(), containsString("propA"));
    assertThat(e.getMessage(), containsString("denylist"));
    assertThat(e.getMessage(),
        containsString(JdbcMeta.CLIENT_PROPERTIES_DENYLIST_KEY));
  }

  @Test public void testCheckClientPropertiesDenylistPermitsUnlistedName() {
    // No exception when the name is not on the denylist.
    JdbcMeta.checkClientProperties(setOf("propA"), null,
        Collections.singletonMap("propOther", "v"));
  }

  @Test public void testCheckClientPropertiesAllowlistRejectsUnlistedName() {
    final ForbiddenConnectionPropertyException e =
        assertThrows(ForbiddenConnectionPropertyException.class, () ->
            JdbcMeta.checkClientProperties(null, setOf("propA", "propB"),
                Collections.singletonMap("propC", "v")));
    assertThat(e.getPropertyName(), is("propC"));
    assertThat(e.getRule(), is(ForbiddenConnectionPropertyException.Rule.ALLOWLIST));
    assertThat(e.getMessage(), containsString("propC"));
    assertThat(e.getMessage(), containsString("allowlist"));
    assertThat(e.getMessage(),
        containsString(JdbcMeta.CLIENT_PROPERTIES_ALLOWLIST_KEY));
  }

  @Test public void testCheckClientPropertiesAllowlistPermitsListedName() {
    JdbcMeta.checkClientProperties(null, setOf("propA", "propB"),
        Collections.singletonMap("propA", "v"));
  }

  @Test public void testCheckClientPropertiesDenylistAppliedBeforeAllowlistForCertainProperty() {
    // A name on both lists is rejected by the denylist, not the allowlist,
    // the denylist rule always wins because it is checked first.
    final ForbiddenConnectionPropertyException e =
        assertThrows(ForbiddenConnectionPropertyException.class, () ->
            JdbcMeta.checkClientProperties(setOf("propA"), setOf("propA", "propB"),
                Collections.singletonMap("propA", "v")));
    assertThat(e.getRule(), is(ForbiddenConnectionPropertyException.Rule.DENYLIST));
  }

  @Test public void testCheckClientPropertiesEmptyMapBypassesChecks() {
    // An empty client map trivially satisfies both lists; the check must
    // not fabricate a rejection when there is nothing to check.
    JdbcMeta.checkClientProperties(null, setOf("propA"), Collections.emptyMap());
    JdbcMeta.checkClientProperties(setOf("propA"), setOf("propA"),
        Collections.emptyMap());
  }

  @Test public void testCheckClientPropertiesNullMapBypassesChecks() {
    JdbcMeta.checkClientProperties(setOf("propA"), setOf("propA"), null);
  }

  @Test public void testParsePropertyNameListNullOrBlankIsUnconfigured() {
    // A null or all-blank value means the rule was not configured; the
    // parser must return null so the check treats it as absent, not as an
    // empty allowlist that would reject everything.
    assertThat(JdbcMeta.parsePropertyNameList(null), nullValue());
    assertThat(JdbcMeta.parsePropertyNameList(""), nullValue());
    assertThat(JdbcMeta.parsePropertyNameList("   "), nullValue());
    assertThat(JdbcMeta.parsePropertyNameList(" , , "), nullValue());
  }

  @Test public void testParsePropertyNameListTrimsAndDropsBlanks() {
    // Whitespace around entries is trimmed; blank entries are dropped so
    // that operators can format their config with padding.
    final Set<String> parsed =
        JdbcMeta.parsePropertyNameList(" , propA ,  ,propB ,");
    assertThat(parsed, is(setOf("propA", "propB")));
  }

  /** End-to-end wiring check: constructing a JdbcMeta reads the JVM system
   * property, so a rejected property short-circuits openConnection before
   * any backend Connection is created. */
  @Test public void testSystemPropertyRestrictsOpenConnection() throws SQLException {
    final String previous =
        System.setProperty(JdbcMeta.CLIENT_PROPERTIES_DENYLIST_KEY, "propX");
    try {
      final JdbcMeta meta = new JdbcMeta("jdbc:url") {
        @Override protected Connection createConnection(String url, Properties info) {
          throw new AssertionError("createConnection must not be reached "
              + "when a client property is rejected");
        }
      };
      final ForbiddenConnectionPropertyException e =
          assertThrows(ForbiddenConnectionPropertyException.class, () ->
              meta.openConnection(new ConnectionHandle("id-sysprop"),
                  Collections.singletonMap("propX", "v")));
      assertThat(e.getPropertyName(), is("propX"));
      assertThat(e.getRule(),
          is(ForbiddenConnectionPropertyException.Rule.DENYLIST));
    } finally {
      if (previous == null) {
        System.clearProperty(JdbcMeta.CLIENT_PROPERTIES_DENYLIST_KEY);
      } else {
        System.setProperty(JdbcMeta.CLIENT_PROPERTIES_DENYLIST_KEY, previous);
      }
    }
  }

  /** A statement handle is resolved within the connection that created the
   * statement. Statement ids are allocated by a counter shared by all
   * connections, so the same id under a different connection id refers to no
   * statement. */
  @Test public void testStatementIsScopedToItsConnection() throws Exception {
    final JdbcMeta meta =
        new JdbcMeta("jdbc:hsqldb:mem:JdbcMetaTestStatementScope", "SA", "");
    final ConnectionHandle conn1 =
        new ConnectionHandle("conn1-" + UUID.randomUUID());
    final ConnectionHandle conn2 =
        new ConnectionHandle("conn2-" + UUID.randomUUID());
    meta.openConnection(conn1, Collections.emptyMap());
    meta.openConnection(conn2, Collections.emptyMap());
    try {
      final StatementHandle setup = meta.createStatement(conn1);
      meta.prepareAndExecute(setup, "CREATE TABLE items (id INT)", -1, -1, null);
      meta.prepareAndExecute(setup, "INSERT INTO items VALUES (1), (2)", -1, -1, null);

      // Execute a query on conn1, leaving one row for a later fetch.
      final StatementHandle stmt1 = meta.createStatement(conn1);
      final Meta.ExecuteResult result =
          meta.prepareAndExecute(stmt1, "SELECT id FROM items ORDER BY id",
              -1, 1, null);
      assertThat(rowCount(result.resultSets.get(0).firstFrame), is(1));

      // The same statement id under conn2 is unknown.
      final StatementHandle stmt1OnConn2 =
          new StatementHandle(conn2.id, stmt1.id, null);
      assertThrows(NoSuchStatementException.class,
          () -> meta.fetch(stmt1OnConn2, 1, 100));
      assertThrows(NoSuchStatementException.class,
          () -> meta.prepareAndExecute(stmt1OnConn2, "SELECT COUNT(*) FROM items",
              -1, 10, null));
      assertThrows(NoSuchStatementException.class,
          () -> meta.prepareAndExecuteBatch(stmt1OnConn2,
              Collections.singletonList("DELETE FROM items")));
      assertThrows(NoSuchStatementException.class,
          () -> meta.syncResults(stmt1OnConn2, new QueryState("SELECT id FROM items"), 0));
      assertThrows(NoSuchStatementException.class,
          () -> meta.fetch(new StatementHandle(null, stmt1.id, null), 1, 100));

      // Closing an unknown statement is a no-op.
      meta.closeStatement(stmt1OnConn2);

      // Same for prepared statements.
      final StatementHandle prepared1 =
          meta.prepare(conn1, "SELECT id FROM items WHERE id > ?", -1);
      final StatementHandle prepared1OnConn2 =
          new StatementHandle(conn2.id, prepared1.id, prepared1.signature);
      final List<TypedValue> params =
          Collections.singletonList(TypedValue.ofLocal(ColumnMetaData.Rep.INTEGER, 0));
      assertThrows(NoSuchStatementException.class,
          () -> meta.execute(prepared1OnConn2, params, 10));
      assertThrows(NoSuchStatementException.class,
          () -> meta.executeBatch(prepared1OnConn2, Collections.singletonList(params)));

      // And for the implicit statements behind metadata result sets.
      final Meta.MetaResultSet tableTypes = meta.getTableTypes(conn1);
      assertThrows(NoSuchStatementException.class,
          () -> meta.fetch(
              new StatementHandle(conn2.id, tableTypes.statementId, null), 0, 100));

      // Through conn1, the statements work as before and the table is intact.
      assertThat(rowCount(meta.fetch(stmt1, 1, 100)), is(1));
      final Meta.ExecuteResult count =
          meta.execute(prepared1, params, 10);
      assertThat(rowCount(count.resultSets.get(0).firstFrame), is(2));
    } finally {
      meta.closeConnection(conn2);
      meta.closeConnection(conn1);
    }
  }

  /** A connection is associated with the remote user that opened it, and is
   * resolved only for requests made by that user. */
  @Test public void testConnectionIsScopedToItsRemoteUser() throws Exception {
    final JdbcMeta meta =
        new JdbcMeta("jdbc:hsqldb:mem:JdbcMetaTestConnectionScope", "SA", "");
    final ConnectionHandle conn1 =
        new ConnectionHandle("conn1-" + UUID.randomUUID());
    final ConnectionHandle noUserConn =
        new ConnectionHandle("conn-" + UUID.randomUUID());
    RemoteUserContext.callAs("user1", () -> {
      meta.openConnection(conn1, Collections.emptyMap());
      return null;
    });
    meta.openConnection(noUserConn, Collections.emptyMap());
    try {
      final StatementHandle stmt1 = RemoteUserContext.callAs("user1", () -> {
        final StatementHandle setup = meta.createStatement(conn1);
        meta.prepareAndExecute(setup, "CREATE TABLE items (id INT)", -1, -1, null);
        meta.prepareAndExecute(setup, "INSERT INTO items VALUES (1), (2)", -1, -1, null);
        final StatementHandle s = meta.createStatement(conn1);
        meta.prepareAndExecute(s, "SELECT id FROM items ORDER BY id", -1, 1, null);
        return s;
      });
      final StatementHandle prepared1 = RemoteUserContext.callAs("user1",
          () -> meta.prepare(conn1, "SELECT id FROM items WHERE id > ?", -1));
      final List<TypedValue> params =
          Collections.singletonList(TypedValue.ofLocal(ColumnMetaData.Rep.INTEGER, 0));

      // For a different user, and for a request without a user, conn1 and its
      // statements are unknown.
      for (String user : new String[] {"user2", null}) {
        RemoteUserContext.callAs(user, () -> {
          assertThrows(NoSuchStatementException.class,
              () -> meta.fetch(stmt1, 1, 100));
          assertThrows(NoSuchStatementException.class,
              () -> meta.prepareAndExecute(stmt1, "SELECT COUNT(*) FROM items",
                  -1, 10, null));
          assertThrows(NoSuchStatementException.class,
              () -> meta.prepareAndExecuteBatch(stmt1,
                  Collections.singletonList("DELETE FROM items")));
          assertThrows(NoSuchStatementException.class,
              () -> meta.execute(prepared1, params, 10));
          assertThrows(NoSuchStatementException.class,
              () -> meta.executeBatch(prepared1, Collections.singletonList(params)));
          assertThrows(NoSuchConnectionException.class,
              () -> meta.createStatement(conn1));
          assertThrows(NoSuchConnectionException.class,
              () -> meta.prepare(conn1, "SELECT COUNT(*) FROM items", -1));
          assertThrows(NoSuchConnectionException.class,
              () -> meta.getTableTypes(conn1));
          assertThrows(NoSuchConnectionException.class,
              () -> meta.connectionSync(conn1, new ConnectionPropertiesImpl()));
          assertThrows(NoSuchConnectionException.class,
              () -> meta.commit(conn1));
          assertThrows(NoSuchConnectionException.class,
              () -> meta.syncResults(stmt1, new QueryState("SELECT id FROM items"), 0));
          // The id is in use, so opening it again fails and leaves conn1 as is.
          assertThrows(RuntimeException.class,
              () -> meta.openConnection(conn1, Collections.emptyMap()));
          // Closing an unknown statement or connection is a no-op.
          meta.closeStatement(stmt1);
          meta.closeConnection(conn1);
          return null;
        });
      }

      // A connection opened without a user is only resolved for requests
      // without a user.
      RemoteUserContext.callAs("user2", () -> {
        assertThrows(NoSuchConnectionException.class,
            () -> meta.createStatement(noUserConn));
        return null;
      });
      meta.createStatement(noUserConn);

      // For user1, conn1 and its statements work as before.
      RemoteUserContext.callAs("user1", () -> {
        assertThat(rowCount(meta.fetch(stmt1, 1, 100)), is(1));
        final Meta.ExecuteResult result = meta.execute(prepared1, params, 10);
        assertThat(rowCount(result.resultSets.get(0).firstFrame), is(2));
        return null;
      });
    } finally {
      RemoteUserContext.callAs("user1", () -> {
        meta.closeConnection(conn1);
        return null;
      });
      meta.closeConnection(noUserConn);
    }
    assertThat(meta.getConnectionCache().size(), is(0L));
  }

  private static int rowCount(Meta.Frame frame) {
    int n = 0;
    for (Object ignored : frame.rows) {
      n++;
    }
    return n;
  }
}

// End JdbcMetaTest.java
