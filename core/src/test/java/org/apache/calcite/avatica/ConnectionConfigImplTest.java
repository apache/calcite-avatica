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
package org.apache.calcite.avatica;

import org.apache.calcite.avatica.ha.ShuffledRoundRobinLBStrategy;

import org.junit.Test;

import java.io.File;
import java.nio.file.Paths;
import java.util.Properties;

import static org.hamcrest.CoreMatchers.instanceOf;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.core.Is.is;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

/**
 * Test class for {@link ConnectionConfigImpl}.
 */
public class ConnectionConfigImplTest {

  @Test public void testTrustStore() {
    final String trustStore = "/my/truststore.jks";
    final String windowsTrustStore = "my\\truststore.jks";
    final String pw = "supremelysecret";
    Properties props = new Properties();
    props.setProperty(BuiltInConnectionProperty.TRUSTSTORE.name(), trustStore);
    props.setProperty(BuiltInConnectionProperty.TRUSTSTORE_PASSWORD.name(), pw);
    ConnectionConfigImpl config = new ConnectionConfigImpl(props);
    assertThat(config.truststore().getAbsolutePath(),
        File.separatorChar == '/' ? is(trustStore)
                : is(Paths.get(".").toAbsolutePath().getRoot() + windowsTrustStore));
    assertThat(config.truststorePassword(), is(pw));
  }

  @Test public void testNoTrustStore() {
    Properties props = new Properties();
    ConnectionConfigImpl config = new ConnectionConfigImpl(props);
    assertNull(config.truststore());
    assertEquals(config.truststorePassword(), "");
  }

  @Test public void testFetchSizeDefault() {
    ConnectionConfigImpl config = new ConnectionConfigImpl(new Properties());
    assertEquals(100, config.fetchSize());
  }

  @Test public void testFetchSizeExplicit() {
    Properties props = new Properties();
    props.setProperty("fetch_size", "50");
    ConnectionConfigImpl config = new ConnectionConfigImpl(props);
    assertEquals(50, config.fetchSize());
  }

  @Test public void testHttpConnectionTimeoutDefault() {
    ConnectionConfigImpl config = new ConnectionConfigImpl(new Properties());
    assertEquals(180_000L, config.getHttpConnectionTimeout());
  }

  @Test public void testHttpConnectionTimeoutExplicit() {
    Properties props = new Properties();
    props.setProperty(BuiltInConnectionProperty.HTTP_CONNECTION_TIMEOUT.camelName(), "5000");
    ConnectionConfigImpl config = new ConnectionConfigImpl(props);
    assertEquals(5_000L, config.getHttpConnectionTimeout());
  }

  @Test public void testHttpResponseTimeoutDefault() {
    ConnectionConfigImpl config = new ConnectionConfigImpl(new Properties());
    assertEquals(180_000L, config.getHttpResponseTimeout());
  }

  @Test public void testHttpResponseTimeoutExplicit() {
    Properties props = new Properties();
    props.setProperty(BuiltInConnectionProperty.HTTP_RESPONSE_TIMEOUT.camelName(), "5000");
    ConnectionConfigImpl config = new ConnectionConfigImpl(props);
    assertEquals(5_000L, config.getHttpResponseTimeout());
  }

  @Test public void testLoadBalancerDefaults() {
    ConnectionConfigImpl config = new ConnectionConfigImpl(new Properties());
    assertThat(config.getLBStrategy(), instanceOf(ShuffledRoundRobinLBStrategy.class));
    assertEquals(3L, config.getLBConnectionFailoverRetries());
    assertEquals(1_000L, config.getLBConnectionFailoverSleepTime());
  }
}

// End ConnectionConfigImplTest.java
