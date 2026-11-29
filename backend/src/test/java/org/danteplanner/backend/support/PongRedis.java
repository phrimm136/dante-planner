package org.danteplanner.backend.support;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

public final class PongRedis implements AutoCloseable {

    private static final String PING = "PING";
    private static final String AUTH = "AUTH";
    private static final String PONG = "PONG";

    private final ServerSocket listener;
    private final List<Client> clients = new CopyOnWriteArrayList<>();
    private final AtomicInteger accepted = new AtomicInteger();
    private final AtomicInteger answeredPings = new AtomicInteger();
    private final AtomicInteger closedByClients = new AtomicInteger();
    private final AtomicInteger blackholedClosedByClients = new AtomicInteger();
    private volatile CompletableFuture<Void> newConnectionsServed = CompletableFuture.completedFuture(null);
    private volatile CompletableFuture<Void> delayedPingReplySent = CompletableFuture.completedFuture(null);
    private volatile CompletableFuture<Void> delayedPingArrived = new CompletableFuture<>();
    private volatile String requiredPassword;
    private volatile String pingStatus = PONG;

    public PongRedis() throws IOException {
        this.listener = new ServerSocket(0, 0, InetAddress.getLoopbackAddress());
        Thread acceptor = new Thread(this::accept, "pong-redis-accept");
        acceptor.setDaemon(true);
        acceptor.start();
    }

    public String host() {
        return listener.getInetAddress().getHostAddress();
    }

    public int port() {
        return listener.getLocalPort();
    }

    public int acceptedConnections() {
        return accepted.get();
    }

    public int answeredPings() {
        return answeredPings.get();
    }

    public int connectionsClosedByClients() {
        return closedByClients.get();
    }

    public int blackholedConnectionsClosedByClients() {
        return blackholedClosedByClients.get();
    }

    public void holdNewConnections() {
        newConnectionsServed = new CompletableFuture<>();
    }

    public void releaseNewConnections() {
        newConnectionsServed.complete(null);
    }

    /**
     * Arms the connections that exist now: a connection opened afterwards sends a PING of its own
     * in its handshake, and which handler thread runs first must not decide where the switch lands.
     */
    public void delayNextPingReply() {
        delayedPingReplySent = new CompletableFuture<>();
        delayedPingArrived = new CompletableFuture<>();
        for (Client client : clients) {
            client.nextPingReplyDelayed.set(true);
        }
    }

    public CompletableFuture<Void> delayedPingArrived() {
        return delayedPingArrived;
    }

    public void refuseNextPing() {
        for (Client client : clients) {
            client.nextPingRefused.set(true);
        }
    }

    public void requirePassword(String password) {
        requiredPassword = password;
    }

    public void answerPingsWith(String status) {
        pingStatus = status;
    }

    public void releaseDelayedPingReply() {
        delayedPingReplySent.complete(null);
    }

    public void blackholeEstablished() {
        for (Client client : clients) {
            client.blackholed = true;
        }
    }

    public void dropClients() throws IOException {
        for (Client client : clients) {
            client.droppedByServer = true;
            client.socket.close();
        }
        clients.clear();
    }

    @Override
    public void close() throws IOException {
        listener.close();
        releaseNewConnections();
        releaseDelayedPingReply();
        dropClients();
    }

    private void accept() {
        try {
            while (!listener.isClosed()) {
                recordThenServe(new Client(listener.accept()));
            }
        } catch (IOException closed) {
            return;
        }
    }

    private void recordThenServe(Client client) {
        accepted.incrementAndGet();
        clients.add(client);
        CompletableFuture<Void> served = newConnectionsServed;
        Thread handler = new Thread(() -> serve(client, served), "pong-redis-client");
        handler.setDaemon(true);
        handler.start();
    }

    private void serve(Client client, CompletableFuture<Void> served) {
        served.join();
        exchange(client);
        if (!client.droppedByServer) {
            closedByClients.incrementAndGet();
            if (client.blackholed) {
                blackholedClosedByClients.incrementAndGet();
            }
        }
    }

    private void exchange(Client client) {
        try (InputStream in = new BufferedInputStream(client.socket.getInputStream());
                OutputStream out = client.socket.getOutputStream()) {
            List<String> command = readCommand(in);
            while (command != null) {
                awaitDelayedReply(client, command.getFirst());
                if (!client.blackholed) {
                    recordThenReply(out, client, command);
                }
                command = readCommand(in);
            }
        } catch (IOException closed) {
            return;
        }
    }

    private void awaitDelayedReply(Client client, String command) {
        if (PING.equalsIgnoreCase(command) && client.nextPingReplyDelayed.compareAndSet(true, false)) {
            delayedPingArrived.complete(null);
            delayedPingReplySent.join();
        }
    }

    private void recordThenReply(OutputStream out, Client client, List<String> command) throws IOException {
        String name = command.getFirst();
        if (PING.equalsIgnoreCase(name)) {
            answeredPings.incrementAndGet();
        }
        boolean refused = PING.equalsIgnoreCase(name) && client.nextPingRefused.compareAndSet(true, false);
        out.write((refused ? "-ERR ping refused\r\n" : replyTo(client, command)).getBytes(StandardCharsets.UTF_8));
        out.flush();
    }

    private String replyTo(Client client, List<String> command) {
        String password = requiredPassword;
        return switch (command.getFirst().toUpperCase(Locale.ROOT)) {
            case "HELLO" -> "-ERR unknown command 'HELLO'\r\n";
            case AUTH -> authenticate(client, password, command.getLast());
            case PING -> password != null && !client.authenticated
                    ? "-NOAUTH Authentication required.\r\n"
                    : "+" + pingStatus + "\r\n";
            default -> "+OK\r\n";
        };
    }

    private static String authenticate(Client client, String requiredPassword, String password) {
        if (requiredPassword == null) {
            return "+OK\r\n";
        }
        client.authenticated = requiredPassword.equals(password);
        return client.authenticated ? "+OK\r\n" : "-WRONGPASS invalid username-password pair\r\n";
    }

    private static List<String> readCommand(InputStream in) throws IOException {
        String header = readLine(in);
        if (header == null) {
            return null;
        }
        int count = Integer.parseInt(header.substring(1));
        List<String> arguments = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            int length = Integer.parseInt(readLine(in).substring(1));
            byte[] bytes = in.readNBytes(length + 2);
            arguments.add(new String(bytes, 0, length, StandardCharsets.UTF_8));
        }
        return arguments;
    }

    private static String readLine(InputStream in) throws IOException {
        ByteArrayOutputStream line = new ByteArrayOutputStream();
        int previous = -1;
        int next = in.read();
        while (next != -1) {
            if (previous == '\r' && next == '\n') {
                byte[] bytes = line.toByteArray();
                return new String(bytes, 0, bytes.length - 1, StandardCharsets.UTF_8);
            }
            line.write(next);
            previous = next;
            next = in.read();
        }
        return null;
    }

    private static final class Client {

        private final Socket socket;
        private final AtomicBoolean nextPingReplyDelayed = new AtomicBoolean();
        private final AtomicBoolean nextPingRefused = new AtomicBoolean();
        private volatile boolean blackholed;
        private volatile boolean droppedByServer;
        private volatile boolean authenticated;

        private Client(Socket socket) {
            this.socket = socket;
        }
    }
}
