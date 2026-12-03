package br.com.wdc.store.test;

import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;

import org.junit.ClassRule;
import org.junit.Test;

import br.com.wdc.store.test.util.TestEnvironment;

/**
 * A route that answers before reading its request's body to the end says {@code Connection: close}: the server closes
 * that connection after the response (the rest of the body may still be on its way), and a client that sent its next
 * request on it would get no answer ("HTTP/1.1 header parser received no bytes").
 */
public class UnreadRequestBodyTest {

    @ClassRule
    public static TestEnvironment env = new TestEnvironment(TestEnvironment.Mode.REST);

    /** The head of the response to a request whose body is still on its way: its first byte only is sent. */
    private static String answerWithTheBodyInFlight(String method, String path, String headers) throws Exception {
        var url = URI.create(env.baseUrl());
        try (var socket = new Socket(url.getHost(), url.getPort())) {
            socket.setSoTimeout(5_000);
            var out = socket.getOutputStream();
            out.write((method + " " + path + " HTTP/1.1\r\nHost: localhost\r\n" + headers
                    + "Content-Type: application/json\r\nContent-Length: 400000\r\n\r\n{")
                    .getBytes(StandardCharsets.ISO_8859_1));
            out.flush();
            var head = new StringBuilder();
            var in = socket.getInputStream();
            while (!head.toString().contains("\r\n\r\n")) {
                int b = in.read();
                if (b < 0) {
                    throw new IOException("closed before the head of the response: " + head);
                }
                head.append((char) b);
            }
            return head.toString();
        }
    }

    @Test
    public void aRouteThatDoesNotReadTheBody_saysItCloses() throws Exception {
        var head = answerWithTheBodyInFlight("POST", "/api/tx/rollback", "X-Client-Id: c\r\nX-Tx-Id: t\r\n");
        assertTrue(head, head.startsWith("HTTP/1.1 200"));
        assertTrue(head, head.toLowerCase().contains("connection: close"));
    }

    @Test
    public void aRouteThatRefusesBeforeTheBody_saysItCloses() throws Exception {
        var head = answerWithTheBodyInFlight("PUT", "/api/repo/product/abc/image", "");
        assertTrue(head, head.startsWith("HTTP/1.1 400"));
        assertTrue(head, head.toLowerCase().contains("connection: close"));
    }
}
