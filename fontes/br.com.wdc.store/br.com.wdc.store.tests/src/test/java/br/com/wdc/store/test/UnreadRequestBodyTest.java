package br.com.wdc.store.test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;

import org.junit.ClassRule;
import org.junit.Test;

import br.com.wdc.store.test.util.TestEnvironment;

/**
 * The API answers a request only once its whole body arrived, even on a route that does not read the body (a rollback)
 * or that refuses the request before reading it (a path id that is not a number, an X-Tx-Id it does not know). An
 * answer sent with the body still on its way makes the server close the connection with data unread: that resets it,
 * and the client may lose the very answer it was sent ("HTTP/1.1 header parser received no bytes"), or send its next
 * request on a connection already closing.
 */
public class UnreadRequestBodyTest {

    @ClassRule
    public static TestEnvironment env = new TestEnvironment(TestEnvironment.Mode.REST);

    private static final int BODY = 400_000;

    /**
     * Sends the request's head and the first byte of its body, waits, and checks nothing was answered yet; then sends
     * the rest of the body and reads the answer; then sends another request on the same connection, which is answered.
     *
     * @return the status line of the first answer
     */
    private static String answerOnlyAfterTheWholeBody(String method, String path, String headers) throws Exception {
        var url = URI.create(env.baseUrl());
        try (var socket = new Socket(url.getHost(), url.getPort())) {
            socket.setSoTimeout(10_000);
            var out = socket.getOutputStream();
            var in = socket.getInputStream();
            out.write((method + " " + path + " HTTP/1.1\r\nHost: localhost\r\n" + headers
                    + "Content-Type: application/json\r\nContent-Length: " + BODY + "\r\n\r\n{")
                    .getBytes(StandardCharsets.ISO_8859_1));
            out.flush();
            Thread.sleep(300);
            assertEquals("answered before the body arrived", 0, in.available());

            out.write("x".repeat(BODY - 1)
                    .getBytes(StandardCharsets.ISO_8859_1));
            out.flush();
            var first = readResponse(in);

            out.write(("GET /api/tx/status HTTP/1.1\r\nHost: localhost\r\nX-Client-Id: c\r\nX-Tx-Id: t\r\n\r\n")
                    .getBytes(StandardCharsets.ISO_8859_1));
            out.flush();
            var second = readResponse(in);
            assertTrue("the connection serves the next request: " + second, second.startsWith("HTTP/1.1 200"));
            return first.substring(0, first.indexOf("\r\n"));
        }
    }

    /** One response off the connection: its head, then a body of its Content-Length. */
    private static String readResponse(InputStream in) throws IOException {
        var head = new StringBuilder();
        while (!head.toString()
                .endsWith("\r\n\r\n")) {
            int b = in.read();
            if (b < 0) {
                throw new IOException("closed before the head of the response: " + head);
            }
            head.append((char) b);
        }
        var lower = head.toString()
                .toLowerCase();
        var at = lower.indexOf("content-length:");
        if (at >= 0) {
            int length = Integer.parseInt(lower.substring(at + 15, lower.indexOf("\r\n", at))
                    .trim());
            in.readNBytes(length);
        }
        return head.toString();
    }

    @Test
    public void aRouteThatDoesNotReadTheBody() throws Exception {
        assertEquals("HTTP/1.1 200 OK", answerOnlyAfterTheWholeBody("POST", "/api/tx/rollback",
                "X-Client-Id: c\r\nX-Tx-Id: t\r\n"));
    }

    @Test
    public void aRouteThatRefusesThePath() throws Exception {
        assertEquals("HTTP/1.1 400 Bad Request", answerOnlyAfterTheWholeBody("PUT", "/api/repo/product/abc/image",
                ""));
    }

    @Test
    public void aRouteThatRefusesTheTransaction() throws Exception {
        assertEquals("HTTP/1.1 410 Gone", answerOnlyAfterTheWholeBody("POST", "/api/repo/product/count",
                "X-Client-Id: c\r\nX-Tx-Id: unknown\r\n"));
    }
}
