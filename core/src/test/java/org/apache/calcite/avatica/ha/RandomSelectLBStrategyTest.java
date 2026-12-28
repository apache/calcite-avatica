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

import org.junit.Test;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Properties;
import java.util.Set;

import static org.hamcrest.CoreMatchers.hasItem;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.Assert.assertTrue;

/**
 * Tests for {@link RandomSelectLBStrategy}.
 */
public class RandomSelectLBStrategyTest {

  @Test public void testSelectsFromConfiguredUrls() {
    String[] expectedUrls = {
        "http://host0", "http://host1", "http://host2", "http://host3", "http://host4",
        "http://host5", "http://host6", "http://host7", "http://host8", "http://host9"
    };
    Set<String> allowed = new HashSet<>(Arrays.asList(expectedUrls));
    Properties props = new Properties();
    props.setProperty(BuiltInConnectionProperty.LB_URLS.camelName(),
        String.join(",", expectedUrls));
    ConnectionConfig config = new ConnectionConfigImpl(props);
    RandomSelectLBStrategy strategy = new RandomSelectLBStrategy();

    Set<String> selected = new HashSet<>();
    for (int i = 0; i < 40; i++) {
      String url = strategy.getLbURL(config);
      assertThat("selected URL must be in configured list", allowed, hasItem(url));
      selected.add(url);
    }
    assertTrue("expected more than one distinct URL to be selected, got: " + selected,
        selected.size() > 1);
  }
}
