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

import org.apache.calcite.avatica.BuiltInConnectionProperty;
import org.apache.calcite.avatica.ConnectionConfig;
import org.apache.calcite.avatica.ConnectionConfigImpl;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.util.Properties;

import static org.junit.Assert.assertEquals;

/**
 * Tests for {@link RoundRobinLBStrategy}.
 */
public class RoundRobinLBStrategyTest {

  private final RoundRobinLBStrategy strategy = RoundRobinLBStrategy.INSTANCE;

  @Before @After public void clearStrategyState() {
    strategy.configToIndexServedMap.clear();
    strategy.configToUrlListMap.clear();
  }

  @Test public void testCyclesThroughConfiguredUrlsInOrder() {
    String inputString = "http://host1.com,http://host2.com,http://host3.com";
    Properties props = new Properties();
    props.setProperty(BuiltInConnectionProperty.LB_URLS.camelName(), inputString);
    ConnectionConfig config = new ConnectionConfigImpl(props);

    assertEquals("http://host1.com", strategy.getLbURL(config));
    assertEquals("http://host2.com", strategy.getLbURL(config));
    assertEquals("http://host3.com", strategy.getLbURL(config));
    assertEquals("http://host1.com", strategy.getLbURL(config));
  }
}
