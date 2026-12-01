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

import java.util.concurrent.Callable;

/**
 * Holds the identity of the remote user on whose behalf the current thread is
 * serving an Avatica request.
 *
 * <p>The Avatica HTTP server sets this around the dispatch of each request to
 * the {@link Service}. The identity is the one that authentication (and, if
 * configured, impersonation) established for the request. A {@link
 * org.apache.calcite.avatica.Meta} implementation can use it to associate
 * connections and statements with the user that created them.
 *
 * <p>The value is null when the request is not authenticated (for example,
 * when the server uses {@code AuthenticationType.NONE}, or when the service is
 * called in-process).
 *
 * <p>The value is held in a plain (non-inheritable) {@link ThreadLocal}, so it
 * is only visible on the thread that dispatches the request, and
 * {@link #callAs} restores it on return, so it does not carry over to the next
 * request served by a pooled thread. A {@code Meta} implementation that hands
 * work to other threads should read the value on the request thread and pass
 * it along, and should treat null as "no user", not as "any user".
 */
public final class RemoteUserContext {
  private static final ThreadLocal<String> CURRENT = new ThreadLocal<>();

  private RemoteUserContext() {
  }

  /**
   * Returns the remote user of the request that the current thread is
   * serving.
   *
   * @return Remote user name, or null if the request is not authenticated
   */
  public static String current() {
    return CURRENT.get();
  }

  /**
   * Runs an action with the given remote user as the current remote user,
   * restoring the previous value afterwards.
   *
   * @param remoteUser Remote user name, or null for an unauthenticated request
   * @param action Action to run
   * @param <T> Type of the action's result
   * @return The result of the action
   * @throws Exception if the action throws
   */
  public static <T> T callAs(String remoteUser, Callable<T> action)
      throws Exception {
    final String previous = CURRENT.get();
    CURRENT.set(remoteUser);
    try {
      return action.call();
    } finally {
      if (previous == null) {
        CURRENT.remove();
      } else {
        CURRENT.set(previous);
      }
    }
  }
}

// End RemoteUserContext.java
