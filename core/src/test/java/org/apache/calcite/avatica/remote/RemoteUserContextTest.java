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

import org.junit.Test;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;

/**
 * Tests for {@link RemoteUserContext}.
 */
public class RemoteUserContextTest {

  @Test public void testDefaultIsNull() {
    assertNull(RemoteUserContext.current());
  }

  @Test public void testCallAsSetsAndRestores() throws Exception {
    final String result = RemoteUserContext.callAs("user1", () -> {
      assertEquals("user1", RemoteUserContext.current());
      // Nested calls restore the outer user, including an explicit null.
      RemoteUserContext.callAs("user2", () -> {
        assertEquals("user2", RemoteUserContext.current());
        return null;
      });
      assertEquals("user1", RemoteUserContext.current());
      RemoteUserContext.callAs(null, () -> {
        assertNull(RemoteUserContext.current());
        return null;
      });
      assertEquals("user1", RemoteUserContext.current());
      return "done";
    });
    assertEquals("done", result);
    assertNull(RemoteUserContext.current());
  }

  @Test public void testCallAsRestoresOnException() {
    final IllegalStateException e = new IllegalStateException("boom");
    final IllegalStateException thrown = assertThrows(IllegalStateException.class,
        () -> RemoteUserContext.callAs("user1", () -> {
          throw e;
        }));
    assertSame(e, thrown);
    assertNull(RemoteUserContext.current());
  }

  @Test public void testIsPerThread() throws Exception {
    final ExecutorService executor = Executors.newSingleThreadExecutor();
    try {
      RemoteUserContext.callAs("user1", () -> {
        final Future<String> other = executor.submit(RemoteUserContext::current);
        assertNull(other.get());
        return null;
      });
    } finally {
      executor.shutdownNow();
    }
  }
}

// End RemoteUserContextTest.java
