package eu.vnagy.hubstitute.server.actions.act;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;

/**
 * Forwards TCP connections from an address to hubstitute's port on loopback, as a Kubernetes
 * service or an ingress does from its own port to a pod's: hubstitute is reachable at this address,
 * but nothing answers at its port on {@code 127.0.0.1}.
 */
final class ServicePort {

  private final ServerSocket server;
  private volatile int target;

  /** Listens on a free port of {@code address}, a loopback address other than 127.0.0.1. */
  ServicePort(String address) {
    try {
      server = new ServerSocket(0, 50, InetAddress.getByName(address));
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
    Thread.ofVirtual().start(this::accept);
  }

  /** The URL it's reached at. */
  String url() {
    return "http://" + server.getInetAddress().getHostAddress() + ":" + server.getLocalPort();
  }

  int port() {
    return server.getLocalPort();
  }

  /** Where it forwards to: hubstitute's port on 127.0.0.1, known once it has started. */
  void forwardTo(int port) {
    target = port;
  }

  private void accept() {
    while (true) {
      try {
        Socket client = server.accept();
        Thread.ofVirtual().start(() -> forward(client));
      } catch (IOException e) {
        return;
      }
    }
  }

  private void forward(Socket client) {
    try (client;
        Socket upstream = new Socket()) {
      upstream.connect(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), target));
      Thread back = Thread.ofVirtual().start(() -> pump(upstream, client));
      pump(client, upstream);
      back.join();
    } catch (IOException e) {
      // The client sees the connection closed.
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }

  private static void pump(Socket from, Socket to) {
    try {
      from.getInputStream().transferTo(to.getOutputStream());
      to.shutdownOutput();
    } catch (IOException e) {
      // Closed; forward() closes both.
    }
  }
}
