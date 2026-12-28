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

import org.apache.calcite.avatica.AvaticaUtils;
import org.apache.calcite.avatica.BuiltInConnectionProperty;
import org.apache.calcite.avatica.ConnectionConfig;
import org.apache.calcite.avatica.ConnectionConfigImpl;

import org.apache.hc.client5.http.ConnectTimeoutException;
import org.apache.hc.client5.http.DnsResolver;
import org.apache.hc.client5.http.SchemePortResolver;
import org.apache.hc.client5.http.classic.methods.HttpPost;
import org.apache.hc.client5.http.config.RequestConfig;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManager;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManagerBuilder;
import org.apache.hc.client5.http.io.HttpClientConnectionOperator;
import org.apache.hc.client5.http.io.ManagedHttpClientConnection;
import org.apache.hc.client5.http.ssl.TlsSocketStrategy;
import org.apache.hc.core5.http.ClassicHttpResponse;
import org.apache.hc.core5.http.ContentType;
import org.apache.hc.core5.http.HttpHost;
import org.apache.hc.core5.http.NoHttpResponseException;
import org.apache.hc.core5.http.io.SocketConfig;
import org.apache.hc.core5.http.io.entity.ByteArrayEntity;
import org.apache.hc.core5.http.io.entity.StringEntity;
import org.apache.hc.core5.http.message.BasicClassicHttpResponse;
import org.apache.hc.core5.http.protocol.HttpContext;
import org.apache.hc.core5.util.TimeValue;
import org.apache.hc.core5.util.Timeout;

import org.junit.Test;
import org.mockito.invocation.InvocationOnMock;
import org.mockito.stubbing.Answer;

import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.hamcrest.CoreMatchers.instanceOf;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertThrows;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import static java.nio.charset.StandardCharsets.UTF_8;

/**
 * Test class for {@link AvaticaCommonsHttpClientImpl}.
 */
public class AvaticaCommonsHttpClientImplTest {

  private static ClassicHttpResponse okResponse(String body) {
    BasicClassicHttpResponse response = new BasicClassicHttpResponse(HttpURLConnection.HTTP_OK);
    response.setEntity(new StringEntity(body, UTF_8));
    return response;
  }

  private static ClassicHttpResponse emptyOkResponse() {
    BasicClassicHttpResponse response = new BasicClassicHttpResponse(HttpURLConnection.HTTP_OK);
    response.setEntity(new ByteArrayEntity(new byte[0], ContentType.APPLICATION_OCTET_STREAM));
    return response;
  }

  @Test public void testRetryOnHttp503() throws Exception {
    final byte[] requestBytes = "fake_request".getBytes(UTF_8);
    final Answer<ClassicHttpResponse> failThenSucceed = new Answer<ClassicHttpResponse>() {
      private int iteration = 0;
      @Override public ClassicHttpResponse answer(InvocationOnMock invocation) {
        iteration++;
        if (1 == iteration) {
          return new BasicClassicHttpResponse(HttpURLConnection.HTTP_UNAVAILABLE);
        } else {
          return okResponse("success");
        }
      }
    };

    final AvaticaCommonsHttpClientImpl client =
        spy(new AvaticaCommonsHttpClientImpl(new URI("http://127.0.0.1")));
    client.setHttpClientPool(mock(PoolingHttpClientConnectionManager.class),
        new ConnectionConfigImpl(new Properties()));

    doAnswer(failThenSucceed).when(client)
        .executeOpen(any(HttpHost.class), any(HttpPost.class), eq(client.context));

    byte[] responseBytes = client.send(requestBytes);
    assertEquals("success", AvaticaUtils.newStringUtf8(responseBytes));
  }

  @Test public void testRetryOnMissingHttpResponse() throws Exception {
    final byte[] requestBytes = "fake_request".getBytes(UTF_8);
    final Answer<ClassicHttpResponse> failThenSucceed = new Answer<ClassicHttpResponse>() {
      private int iteration = 0;
      @Override public ClassicHttpResponse answer(InvocationOnMock invocation) throws Throwable {
        iteration++;
        if (1 == iteration) {
          throw new NoHttpResponseException("The server didn't respond!");
        } else {
          return okResponse("success");
        }
      }
    };

    final AvaticaCommonsHttpClientImpl client =
        spy(new AvaticaCommonsHttpClientImpl(new URI("http://127.0.0.1")));
    client.setHttpClientPool(mock(PoolingHttpClientConnectionManager.class),
        new ConnectionConfigImpl(new Properties()));

    doAnswer(failThenSucceed).when(client)
        .executeOpen(any(HttpHost.class), any(HttpPost.class), eq(client.context));

    byte[] responseBytes = client.send(requestBytes);
    assertEquals("success", AvaticaUtils.newStringUtf8(responseBytes));
  }

  @Test public void testPersistentContextReusedAcrossRequests() throws Exception {
    final AvaticaCommonsHttpClientImpl client =
        spy(new AvaticaCommonsHttpClientImpl(new URI("http://127.0.0.1")));
    client.setHttpClientPool(mock(PoolingHttpClientConnectionManager.class),
        new ConnectionConfigImpl(new Properties()));

    doAnswer(invocation -> emptyOkResponse()).when(client)
        .executeOpen(any(HttpHost.class), any(HttpPost.class), eq(client.context));

    client.send(new byte[0]);
    client.send(new byte[0]);

    // Verify that the persistent context was reused and not created again
    verify(client, times(2)).executeOpen(any(HttpHost.class), any(HttpPost.class),
        eq(client.context));
  }

  @Test public void testPersistentContextThreadSafety() throws Exception {
    final AvaticaCommonsHttpClientImpl client =
        spy(new AvaticaCommonsHttpClientImpl(new URI("http://127.0.0.1")));
    client.setHttpClientPool(mock(PoolingHttpClientConnectionManager.class),
        new ConnectionConfigImpl(new Properties()));

    int threadCount = 5;
    CyclicBarrier barrier = new CyclicBarrier(threadCount);
    doAnswer(invocation -> {
      barrier.await(5, TimeUnit.SECONDS);
      return emptyOkResponse();
    }).when(client).executeOpen(any(HttpHost.class), any(HttpPost.class), eq(client.context));

    ExecutorService executor = Executors.newFixedThreadPool(threadCount);
    try {
      List<Callable<byte[]>> tasks = new ArrayList<>(threadCount);
      for (int i = 0; i < threadCount; i++) {
        tasks.add(() -> client.send(new byte[0]));
      }
      List<Future<byte[]>> futures = executor.invokeAll(tasks);
      for (Future<byte[]> future : futures) {
        assertEquals(0, future.get().length);
      }
    } finally {
      executor.shutdownNow();
    }

    verify(client, times(threadCount)).executeOpen(any(HttpHost.class), any(HttpPost.class),
        eq(client.context));
  }

  @Test public void testConnectTimeoutForwardedToConnectionOperator() throws Exception {
    Properties props = new Properties();
    props.setProperty(BuiltInConnectionProperty.HTTP_CONNECTION_TIMEOUT.camelName(), "5000");
    assertConnectTimeoutForwarded(new ConnectionConfigImpl(props), 5_000L, false);
  }

  @Test public void testDefaultConnectTimeoutForwardedToConnectionOperator() throws Exception {
    assertConnectTimeoutForwarded(new ConnectionConfigImpl(new Properties()), 180_000L, false);
  }

  @Test public void testConnectTimeoutPreservedAfterAuthConfiguration() throws Exception {
    Properties props = new Properties();
    props.setProperty(BuiltInConnectionProperty.HTTP_CONNECTION_TIMEOUT.camelName(), "4321");
    assertConnectTimeoutForwarded(new ConnectionConfigImpl(props), 4_321L, true);
  }

  private static void assertConnectTimeoutForwarded(ConnectionConfig config,
      long expectedTimeoutMs, boolean configureAuth) throws Exception {
    AtomicReference<TimeValue> observedTimeout = new AtomicReference<>();
    AtomicInteger connectCalls = new AtomicInteger();

    PoolingHttpClientConnectionManagerBuilder builder =
        new PoolingHttpClientConnectionManagerBuilder() {
          @Override protected HttpClientConnectionOperator createConnectionOperator(
              SchemePortResolver schemePortResolver,
              DnsResolver dnsResolver,
              TlsSocketStrategy tlsSocketStrategy) {
            return new HttpClientConnectionOperator() {
              @Override public void connect(ManagedHttpClientConnection conn, HttpHost host,
                  InetSocketAddress localAddress, TimeValue connectTimeout,
                  SocketConfig socketConfig, HttpContext context) throws IOException {
                connectCalls.incrementAndGet();
                observedTimeout.set(connectTimeout);
                throw new ConnectTimeoutException("simulated connect timeout");
              }

              @Override public void upgrade(ManagedHttpClientConnection conn, HttpHost host,
                  HttpContext context) {
                throw new UnsupportedOperationException("upgrade not expected in test");
              }
            };
          }
        };

    try (PoolingHttpClientConnectionManager pool = builder.build()) {
      AvaticaCommonsHttpClientImpl client =
          new AvaticaCommonsHttpClientImpl(new URI("http://127.0.0.1:1"));
      client.setHttpClientPool(pool, config);
      if (configureAuth) {
        client.setUsernamePassword(AuthenticationType.BASIC, "user", "pass");
      }

      RuntimeException thrown =
          assertThrows(RuntimeException.class, () -> client.send("ping".getBytes(UTF_8)));
      assertThat("cause of " + thrown, thrown.getCause(),
          instanceOf(ConnectTimeoutException.class));
      assertEquals("connect attempts", 1, connectCalls.get());
      assertNotNull("connectTimeout passed to operator", observedTimeout.get());
      assertEquals("connectTimeout ms", expectedTimeoutMs,
          observedTimeout.get().toMilliseconds());
    }
  }

  @Test public void testResponseTimeoutPreservedAfterAuthConfiguration() throws Exception {
    Properties props = new Properties();
    props.setProperty(BuiltInConnectionProperty.HTTP_RESPONSE_TIMEOUT.camelName(), "2500");
    ConnectionConfig config = new ConnectionConfigImpl(props);

    AvaticaCommonsHttpClientImpl client =
        new AvaticaCommonsHttpClientImpl(new URI("http://127.0.0.1:1"));
    client.setHttpClientPool(mock(PoolingHttpClientConnectionManager.class), config);
    client.setUsernamePassword(AuthenticationType.BASIC, "user", "pass");

    RequestConfig requestConfig = client.context.getRequestConfig();
    assertNotNull("requestConfig after auth setup", requestConfig);
    assertEquals("responseTimeout", Timeout.ofMilliseconds(2_500L),
        requestConfig.getResponseTimeout());
  }
}

// End AvaticaCommonsHttpClientImplTest.java
