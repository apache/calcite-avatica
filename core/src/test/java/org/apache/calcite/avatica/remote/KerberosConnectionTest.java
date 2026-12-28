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

import org.apache.calcite.avatica.remote.KerberosConnection.RenewalTask;

import org.junit.Test;
import org.mockito.Mockito;

import java.io.File;
import java.util.AbstractMap;
import java.util.Date;
import java.util.Locale;
import java.util.Map.Entry;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import javax.security.auth.Subject;
import javax.security.auth.kerberos.KerberosPrincipal;
import javax.security.auth.kerberos.KerberosTicket;
import javax.security.auth.login.Configuration;
import javax.security.auth.login.LoginContext;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.nullable;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Test case for KerberosConnection
 */
public class KerberosConnectionTest {

  @Test(expected = NullPointerException.class) public void testNullArgs() {
    new KerberosConnection(null, null);
  }

  @Test public void testThreadConfiguration() {
    KerberosConnection krbUtil = new KerberosConnection("foo", new File("/bar.keytab"));
    Subject subject = new Subject();
    LoginContext context = Mockito.mock(LoginContext.class);

    Entry<RenewalTask, Thread> entry = krbUtil.createRenewalThread(context, subject, 10);
    assertNotNull("RenewalTask should not be null", entry.getKey());
    Thread t = entry.getValue();
    assertTrue("Thread name should contain 'Avatica', but is '" + t.getName() + "'",
        t.getName().contains("Avatica"));
    assertTrue(t.isDaemon());
    assertNotNull(t.getUncaughtExceptionHandler());
  }

  @Test public void noPreviousContextOnLogin() throws Exception {
    KerberosConnection krbUtil = mock(KerberosConnection.class);
    Subject subject = new Subject();
    Subject loggedInSubject = new Subject();
    Configuration conf = mock(Configuration.class);
    LoginContext context = mock(LoginContext.class);

    // Call the real login(LoginContext, Configuration, Subject) method
    when(krbUtil.login(nullable(LoginContext.class), any(Configuration.class), any(Subject.class)))
        .thenCallRealMethod();
    // Return a fake LoginContext
    when(krbUtil.createLoginContext(conf)).thenReturn(context);
    // Return a fake Subject from that fake LoginContext
    when(context.getSubject()).thenReturn(loggedInSubject);

    Entry<LoginContext, Subject> pair = krbUtil.login(null, conf, subject);

    // Verify we get the fake LoginContext and Subject
    assertEquals(context, pair.getKey());
    assertEquals(loggedInSubject, pair.getValue());

    // login should be called on the LoginContext
    verify(context).login();
  }

  @Test public void previousContextLoggedOut() throws Exception {
    KerberosConnection krbUtil = mock(KerberosConnection.class);
    Subject subject = new Subject();
    Subject loggedInSubject = new Subject();
    Configuration conf = mock(Configuration.class);
    LoginContext originalContext = mock(LoginContext.class);
    LoginContext context = mock(LoginContext.class);

    // Call the real login(LoginContext, Configuration, Subject) method
    when(krbUtil.login(any(LoginContext.class), any(Configuration.class), any(Subject.class)))
        .thenCallRealMethod();
    // Return a fake LoginContext
    when(krbUtil.createLoginContext(conf)).thenReturn(context);
    // Return a fake Subject from that fake LoginContext
    when(context.getSubject()).thenReturn(loggedInSubject);

    Entry<LoginContext, Subject> pair = krbUtil.login(originalContext, conf, subject);

    // Verify we get the fake LoginContext and Subject
    assertEquals(context, pair.getKey());
    assertEquals(loggedInSubject, pair.getValue());

    verify(originalContext).logout();

    // login should be called on the LoginContext
    verify(context).login();
  }

  @Test public void testTicketRenewalTime() {
    RenewalTask renewal = mock(RenewalTask.class);
    when(renewal.shouldRenew(any(long.class), any(long.class), any(long.class)))
        .thenCallRealMethod();

    long start = 0;
    long end = 200;
    long now = 100;
    assertFalse(renewal.shouldRenew(start, end, now));

    // Renewal should happen at 80%
    start = 0;
    end = 100;
    now = 80;
    assertTrue(renewal.shouldRenew(start, end, now));

    start = 5000;
    // One day
    end = start + 1000 * 60 * 60 * 24;
    // Ten minutes prior to expiration
    now = end - 1000 * 60 * 10;
    assertTrue(
        String.format(Locale.ROOT, "start=%d, end=%d, now=%d", start, end, now),
        renewal.shouldRenew(start, end, now));
  }

  @Test public void testStopRenewalThreadStopsRunningThreadGracefully() throws Exception {
    RenewalThreadHarness harness = startRenewalThread(false, () -> { });

    harness.krbUtil.stopRenewalThread();

    assertFalse("renewal thread should stop", harness.thread.isAlive());
    assertFalse("graceful stop should not interrupt renewal thread", harness.interrupted.get());
  }

  @Test public void testStopRenewalThreadInterruptsStuckThread() throws Exception {
    AtomicLong interruptNanos = new AtomicLong();
    RenewalThreadHarness harness =
        startRenewalThread(true, () -> interruptNanos.set(System.nanoTime()));

    harness.krbUtil.stopRenewalThread(500L);

    boolean alive = harness.thread.isAlive();
    long waitedMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - interruptNanos.get());
    // On a stalled machine the grace period can end before the thread does, so a live thread is an
    // error only when stopRenewalThread returned early.
    assertTrue("renewal thread alive, and stopRenewalThread returned " + waitedMillis
        + " ms after the interrupt", !alive || waitedMillis >= 250L);
    assertTrue("stuck renewal thread should be interrupted after grace period",
        harness.interrupted.get());
  }

  @Test public void testStopRenewalThreadKeepsCallerInterruptedInGracefulWait() throws Exception {
    RenewalThreadHarness harness = startRenewalThread(true, () -> { });
    try {
      Thread.currentThread().interrupt();
      harness.krbUtil.stopRenewalThread(500L);
      assertTrue("interrupt status of the caller", Thread.interrupted());
      assertFalse("renewal thread should not be interrupted", harness.interrupted.get());
    } finally {
      harness.thread.interrupt();
    }
  }

  @Test public void testStopRenewalThreadKeepsCallerInterruptedAfterThreadInterrupt()
      throws Exception {
    // The caller becomes interrupted as it interrupts the renewal thread, before it waits again.
    RenewalThreadHarness harness =
        startRenewalThread(true, () -> Thread.currentThread().interrupt());

    harness.krbUtil.stopRenewalThread(50L);

    assertTrue("interrupt status of the caller", Thread.interrupted());
    assertTrue("renewal thread should be interrupted", harness.interrupted.get());
  }

  /**
   * Logs in with a renewal thread that checks a ticket that needs no renewal.
   *
   * @param blockUntilInterrupted whether the thread ignores the request to stop until it is
   *     interrupted, and then takes 100 ms to finish
   * @param onInterrupt runs in any other thread that interrupts the renewal thread
   */
  private static RenewalThreadHarness startRenewalThread(boolean blockUntilInterrupted,
      Runnable onInterrupt) throws Exception {
    Subject subject = subjectWithValidTicket();
    LoginContext loginContext = mock(LoginContext.class);
    CountDownLatch enteredWait = new CountDownLatch(1);
    AtomicBoolean interrupted = new AtomicBoolean(false);
    Thread[] capturedThread = new Thread[1];

    KerberosConnection krbUtil = new KerberosConnection("alice@EXAMPLE.COM",
        new File("/bar.keytab")) {
      @Override Entry<LoginContext, Subject> performKerberosLogin() {
        return new AbstractMap.SimpleEntry<>(loginContext, subject);
      }

      @Override Entry<RenewalTask, Thread> createRenewalThread(LoginContext originalContext,
          Subject originalSubject, long renewalPeriod) {
        RenewalTask task = new RenewalTask(this, originalContext, originalSubject,
            mock(Configuration.class), 10L) {
          @Override void waitForNextCheck(long period) {
            enteredWait.countDown();
            if (blockUntilInterrupted) {
              try {
                Thread.sleep(60_000L);
              } catch (InterruptedException e) {
                super.waitForNextCheck(100L);
                Thread.currentThread().interrupt();
              }
            } else {
              super.waitForNextCheck(period);
            }
          }
        };
        Thread t = new Thread(task) {
          @Override public void interrupt() {
            interrupted.set(true);
            super.interrupt();
            // The renewal thread also restores its own interrupt status through this method.
            if (Thread.currentThread() != this) {
              onInterrupt.run();
            }
          }
        };
        t.setDaemon(true);
        capturedThread[0] = t;
        return new AbstractMap.SimpleEntry<>(task, t);
      }
    };

    krbUtil.login();
    assertTrue("renewal thread should enter wait", enteredWait.await(5, TimeUnit.SECONDS));
    assertTrue("renewal thread should be alive before stopping", capturedThread[0].isAlive());
    return new RenewalThreadHarness(krbUtil, capturedThread[0], interrupted);
  }

  /**
   * Captures the running renewal thread and whether {@link Thread#interrupt()} was called on it.
   */
  private static final class RenewalThreadHarness {
    final KerberosConnection krbUtil;
    final Thread thread;
    final AtomicBoolean interrupted;

    RenewalThreadHarness(KerberosConnection krbUtil, Thread thread, AtomicBoolean interrupted) {
      this.krbUtil = krbUtil;
      this.thread = thread;
      this.interrupted = interrupted;
    }
  }

  private static Subject subjectWithValidTicket() {
    long now = System.currentTimeMillis();
    KerberosPrincipal client = new KerberosPrincipal("alice@EXAMPLE.COM");
    KerberosPrincipal server = new KerberosPrincipal("krbtgt/EXAMPLE.COM@EXAMPLE.COM");
    KerberosTicket ticket = new KerberosTicket(
        new byte[] {1}, client, server, new byte[] {1}, 1, new boolean[7],
        new Date(now), new Date(now), new Date(now + 3_600_000L), null, null);
    Subject subject = new Subject();
    subject.getPrivateCredentials().add(ticket);
    return subject;
  }
}

// End KerberosConnectionTest.java
