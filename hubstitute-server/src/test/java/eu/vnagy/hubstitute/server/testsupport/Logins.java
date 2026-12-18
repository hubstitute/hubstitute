package eu.vnagy.hubstitute.server.testsupport;

import java.util.concurrent.atomic.AtomicInteger;

/** Unique logins, so that tests sharing a database never see each other's users. */
public final class Logins {

  private static final AtomicInteger COUNTER = new AtomicInteger();

  private Logins() {}

  public static String unique(String prefix) {
    return prefix + "-" + COUNTER.incrementAndGet();
  }
}
