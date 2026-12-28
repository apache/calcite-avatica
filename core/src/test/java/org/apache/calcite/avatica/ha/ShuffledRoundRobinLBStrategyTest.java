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

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Properties;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;

/**
 * Tests for {@link ShuffledRoundRobinLBStrategy}.
 */
public class ShuffledRoundRobinLBStrategyTest {

  private final ShuffledRoundRobinLBStrategy strategy = ShuffledRoundRobinLBStrategy.INSTANCE;

  @Before @After public void clearStrategyState() {
    strategy.configToIndexServedMap.clear();
    strategy.configToUrlListMap.clear();
  }

  @Test public void testVisitsEveryUrlOncePerCycleInStableOrder() {
    String[] configuredUrls = {"http://host1.com", "http://host2.com", "http://host3.com"};
    Properties props = new Properties();
    props.setProperty(BuiltInConnectionProperty.LB_URLS.camelName(),
        String.join(",", configuredUrls));
    ConnectionConfig config = new ConnectionConfigImpl(props);

    List<String> firstCycle = new ArrayList<>(configuredUrls.length);
    for (int i = 0; i < configuredUrls.length; i++) {
      firstCycle.add(strategy.getLbURL(config));
    }
    Set<String> expectedSet = new HashSet<>(Arrays.asList(configuredUrls));
    assertEquals("first cycle must cover every configured URL once",
        expectedSet, new HashSet<>(firstCycle));

    List<String> secondCycle = new ArrayList<>(configuredUrls.length);
    for (int i = 0; i < configuredUrls.length; i++) {
      secondCycle.add(strategy.getLbURL(config));
    }
    assertEquals("second cycle must repeat the shuffled order", firstCycle, secondCycle);
  }

  @Test public void testEachClientGetsItsOwnOrder() {
    // Two shuffles of 20 URLs give the same order once in 20! runs.
    List<String> configuredUrls = new ArrayList<>();
    for (int i = 0; i < 20; i++) {
      configuredUrls.add("http://host" + i);
    }
    Properties props = new Properties();
    props.setProperty(BuiltInConnectionProperty.LB_URLS.camelName(),
        String.join(",", configuredUrls));
    ConnectionConfig config = new ConnectionConfigImpl(props);

    List<List<String>> orders = new ArrayList<>();
    for (int client = 0; client < 2; client++) {
      clearStrategyState();
      List<String> order = new ArrayList<>();
      for (int i = 0; i < configuredUrls.size(); i++) {
        order.add(strategy.getLbURL(config));
      }
      orders.add(order);
    }

    assertNotEquals("URL order after the state is cleared", orders.get(0), orders.get(1));
  }
}
