package eu.vnagy.hubstitute.executor.act;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.BindException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Forwards TCP connections from the loopback address to hubstitute's external URL (DESIGN.md §8,
 * "The server's host name in jobs"), so that jobs on the host's network reach {@code
 * server-host-alias} where git and curl look for it: they resolve every {@code *.localhost} name to
 * loopback themselves, and never read the {@code /etc/hosts} entry the executor adds.
 *
 * <p>It listens on {@code 127.0.0.1} at the port asked for, so that {@code GITHUB_SERVER_URL} keeps
 * the external URL's port, or at a free port if that one can't be had (taken, or privileged), and
 * on {@code ::1} at the same port if it can: resolvers that answer {@code *.localhost} themselves
 * may answer {@code ::1} first. The bytes go through as they are, so the forwarder doesn't care
 * what's spoken over them.
 */
final class LoopbackForwarder implements AutoCloseable {

  private static final Logger LOG = LoggerFactory.getLogger(LoopbackForwarder.class);

  private final List<ServerSocket> servers;
  private final String host;
  private final int targetPort;
  private final Set<Socket> open = ConcurrentHashMap.newKeySet();

  /** Listens on {@code 127.0.0.1:port}, or a free port, forwarding to {@code host:targetPort}. */
  static LoopbackForwarder open(int port, String host, int targetPort) throws IOException {
    List<ServerSocket> servers = new ArrayList<>();
    try {
      servers.add(new ServerSocket(port, 50, InetAddress.getByName("127.0.0.1")));
    } catch (BindException e) {
      LOG.info("Can't listen on 127.0.0.1:{} ({}); on a free port instead", port, e.getMessage());
      servers.add(new ServerSocket(0, 50, InetAddress.getByName("127.0.0.1")));
    }
    int bound = servers.getFirst().getLocalPort();
    try {
      servers.add(new ServerSocket(bound, 50, InetAddress.getByName("::1")));
    } catch (IOException e) {
      LOG.info("Can't listen on [::1]:{} ({}); on 127.0.0.1 only", bound, e.getMessage());
    }
    return new LoopbackForwarder(servers, host, targetPort);
  }

  private LoopbackForwarder(List<ServerSocket> servers, String host, int targetPort) {
    this.servers = List.copyOf(servers);
    this.host = host;
    this.targetPort = targetPort;
    for (ServerSocket server : servers) {
      Thread.ofVirtual().name("act-loopback-forwarder").start(() -> accept(server));
    }
  }

  /** The port it listens on. */
  int port() {
    return servers.getFirst().getLocalPort();
  }

  @Override
  public void close() throws IOException {
    for (ServerSocket server : servers) {
      server.close();
    }
    for (Socket socket : open) {
      socket.close();
    }
  }

  private void accept(ServerSocket server) {
    while (!server.isClosed()) {
      try {
        Socket client = server.accept();
        Thread.ofVirtual().name("act-loopback-connection").start(() -> forward(client));
      } catch (IOException e) {
        // Closed.
      }
    }
  }

  private void forward(Socket client) {
    Socket upstream = new Socket();
    open.add(client);
    open.add(upstream);
    try (client;
        upstream) {
      // Resolved on each connection: the external URL's host's address may change.
      upstream.connect(new InetSocketAddress(host, targetPort), 10_000);
      Thread back =
          Thread.ofVirtual().name("act-loopback-connection").start(() -> pump(upstream, client));
      pump(client, upstream);
      back.join();
    } catch (IOException e) {
      LOG.debug("Couldn't forward a connection to {}:{}", host, targetPort, e);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    } finally {
      open.remove(client);
      open.remove(upstream);
    }
  }

  /**
   * Copies until the end of the input, then ends the output, so that the other side sees it end.
   * The streams aren't closed: that would close the sockets, which the other direction still uses.
   */
  private static void pump(Socket from, Socket to) {
    try {
      InputStream in = from.getInputStream();
      OutputStream out = to.getOutputStream();
      in.transferTo(out);
      to.shutdownOutput();
    } catch (IOException e) {
      // Reset or closed: closing both ends the other direction too.
      close(from);
      close(to);
    }
  }

  private static void close(Socket socket) {
    try {
      socket.close();
    } catch (IOException e) {
      // Closed anyway.
    }
  }
}
