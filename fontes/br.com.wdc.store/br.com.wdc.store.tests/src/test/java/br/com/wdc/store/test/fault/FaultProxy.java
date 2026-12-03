package br.com.wdc.store.test.fault;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * An HTTP/1.1 proxy between a client and the server under test that does what a network, a gateway and an HTTP client
 * do: loses a request before it arrives, or a response after the server carried the request out, answers 502 in place
 * of the server's answer, or sends a request twice. What happens to each request
 * comes from a {@linkplain #plan plan}, one fault per request in the order they arrive, then {@link Fault#PASS}.
 *
 * <p>
 * Each request goes to the server on a connection of its own, marked {@code Connection: close}, so the response ends
 * where the server closes it.
 * </p>
 */
final class FaultProxy implements AutoCloseable {

    enum Fault {
        /** The request goes and its response comes back. */
        PASS,
        /** The request never reaches the server: the connection drops. */
        DROP_REQUEST,
        /** The server carries the request out, and the connection drops before its response gets back. */
        DROP_RESPONSE,
        /** The request reaches the server twice, as when a client sends it again by itself; the second answer comes back. */
        DUPLICATE,
        /**
         * The server carries the request out, and a gateway answers 502 in its place: an answer came, but not the
         * server's.
         */
        BAD_GATEWAY
    }

    private static final byte[] BAD_GATEWAY_RESPONSE = ("HTTP/1.1 502 Bad Gateway\r\n"
            + "Content-Type: text/plain\r\nContent-Length: 11\r\nConnection: close\r\n\r\nBad Gateway")
            .getBytes(StandardCharsets.ISO_8859_1);

    private final int upstreamPort;
    private final ServerSocket server;
    /** Whether the client's connection stays open between requests, as a pooled connection does. */
    private volatile boolean keepAlive;
    private final ArrayDeque<Fault> plan = new ArrayDeque<>();
    private final List<String> log = Collections.synchronizedList(new ArrayList<>());

    FaultProxy(int upstreamPort) throws IOException {
        this.upstreamPort = upstreamPort;
        this.server = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
        Thread.ofVirtual().start(this::acceptLoop);
    }

    String baseUrl() {
        return "http://127.0.0.1:" + server.getLocalPort();
    }

    /** The faults of the next requests, in order; the requests after them pass. */
    synchronized void plan(List<Fault> faults) {
        plan.clear();
        plan.addAll(faults);
        log.clear();
    }

    /**
     * Keeps the client's connection open after each response: a fault then drops a connection the client already
     * used, which is where an HTTP client retries a request on its own.
     */
    void keepAlive(boolean on) {
        this.keepAlive = on;
    }

    /** Each request seen since the plan, with its fault ("POST /api/tx/begin DROP_RESPONSE"). */
    List<String> log() {
        synchronized (log) {
            return List.copyOf(log);
        }
    }

    private synchronized Fault next() {
        var fault = plan.poll();
        return fault != null ? fault : Fault.PASS;
    }

    @Override
    public void close() throws IOException {
        server.close();
    }

    private void acceptLoop() {
        while (!server.isClosed()) {
            try {
                var client = server.accept();
                Thread.ofVirtual().start(() -> serve(client));
            } catch (IOException closed) {
                return;
            }
        }
    }

    private void serve(Socket client) {
        try (client) {
            var in = client.getInputStream();
            while (true) {
                var request = readRequest(in);
                if (request == null) {
                    return;
                }
                var fault = next();
                log.add(request.line + " " + fault);
                if (fault == Fault.DROP_REQUEST) {
                    return;
                }
                var response = forward(request);
                if (fault == Fault.DUPLICATE) {
                    response = forward(request);
                }
                if (fault == Fault.DROP_RESPONSE) {
                    return;
                }
                if (fault == Fault.BAD_GATEWAY) {
                    response = BAD_GATEWAY_RESPONSE;
                }
                if (!keepAlive) {
                    client.getOutputStream().write(response);
                    client.getOutputStream().flush();
                    return; // the response said Connection: close
                }
                client.getOutputStream().write(keptAlive(response));
                client.getOutputStream().flush();
            }
        } catch (IOException dropped) {
            // the client went away
        }
    }

    private byte[] forward(Request request) throws IOException {
        try (var upstream = new Socket(InetAddress.getLoopbackAddress(), upstreamPort)) {
            upstream.getOutputStream().write(request.bytes);
            upstream.getOutputStream().flush();
            return upstream.getInputStream().readAllBytes();
        }
    }

    /** The server's response (closed at its end) told as one that keeps the connection: its body by length. */
    private static byte[] keptAlive(byte[] response) throws IOException {
        int end = indexOf(response, "\r\n\r\n".getBytes(StandardCharsets.ISO_8859_1));
        if (end < 0) {
            throw new IOException("response without a head");
        }
        var lines = new String(response, 0, end, StandardCharsets.ISO_8859_1).split("\r\n");
        var body = java.util.Arrays.copyOfRange(response, end + 4, response.length);
        var out = new StringBuilder(lines[0]).append("\r\n");
        for (int i = 1; i < lines.length; i++) {
            var name = lines[i].substring(0, Math.max(0, lines[i].indexOf(':'))).trim().toLowerCase(Locale.ROOT);
            if (name.equals("transfer-encoding")) {
                body = dechunked(body);
            } else if (!name.equals("connection") && !name.equals("content-length")) {
                out.append(lines[i]).append("\r\n");
            }
        }
        out.append("Content-Length: ").append(body.length).append("\r\n\r\n");
        var bytes = new ByteArrayOutputStream();
        bytes.write(out.toString().getBytes(StandardCharsets.ISO_8859_1));
        bytes.write(body);
        return bytes.toByteArray();
    }

    private static byte[] dechunked(byte[] body) {
        var out = new ByteArrayOutputStream();
        int at = 0;
        while (true) {
            int lineEnd = indexOf(body, at, "\r\n".getBytes(StandardCharsets.ISO_8859_1));
            var sizeText = new String(body, at, lineEnd - at, StandardCharsets.ISO_8859_1).split(";")[0].trim();
            int size = Integer.parseInt(sizeText, 16);
            if (size == 0) {
                return out.toByteArray();
            }
            out.write(body, lineEnd + 2, size);
            at = lineEnd + 2 + size + 2;
        }
    }

    private static int indexOf(byte[] data, byte[] what) {
        return indexOf(data, 0, what);
    }

    private static int indexOf(byte[] data, int from, byte[] what) {
        outer: for (int i = from; i <= data.length - what.length; i++) {
            for (int j = 0; j < what.length; j++) {
                if (data[i + j] != what[j]) {
                    continue outer;
                }
            }
            return i;
        }
        return -1;
    }

    private record Request(String line, byte[] bytes) {
    }

    /** One request off the client connection, rewritten with {@code Connection: close}; {@code null} at its end. */
    private static Request readRequest(InputStream in) throws IOException {
        var head = new ByteArrayOutputStream();
        int matched = 0;
        while (matched < 4) {
            int b = in.read();
            if (b < 0) {
                return null;
            }
            head.write(b);
            matched = (b == (matched % 2 == 0 ? '\r' : '\n')) ? matched + 1 : (b == '\r' ? 1 : 0);
        }
        var lines = head.toString(StandardCharsets.ISO_8859_1).split("\r\n");
        var out = new StringBuilder(lines[0]).append("\r\n");
        int length = 0;
        for (int i = 1; i < lines.length; i++) {
            var line = lines[i];
            if (line.isEmpty()) {
                continue;
            }
            var name = line.substring(0, Math.max(0, line.indexOf(':'))).trim().toLowerCase(Locale.ROOT);
            if (name.equals("connection")) {
                continue;
            }
            if (name.equals("content-length")) {
                length = Integer.parseInt(line.substring(line.indexOf(':') + 1).trim());
            }
            if (name.equals("transfer-encoding")) {
                throw new IOException("chunked request bodies are not supported: " + lines[0]);
            }
            out.append(line).append("\r\n");
        }
        out.append("Connection: close\r\n\r\n");
        var body = in.readNBytes(length);
        var bytes = new ByteArrayOutputStream();
        bytes.write(out.toString().getBytes(StandardCharsets.ISO_8859_1));
        bytes.write(body);
        var requestLine = lines[0].substring(0, lines[0].lastIndexOf(' '));
        return new Request(requestLine, bytes.toByteArray());
    }
}
