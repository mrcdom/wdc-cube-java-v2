package br.com.wdc.store.test.util;

import java.io.ByteArrayOutputStream;
import java.io.OutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import org.slf4j.LoggerFactory;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;

/**
 * What the host logs at ERROR while a test runs. The framework's {@code Log} writes through SLF4J, or, without a
 * factory, straight to {@code System.err}: both are watched.
 */
public final class HostErrorLog {

    private final ListAppender<ILoggingEvent> logs = new ListAppender<>();
    private final ByteArrayOutputStream err = new ByteArrayOutputStream();
    private PrintStream originalErr;

    public void start() {
        logs.start();
        ((Logger) LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME)).addAppender(logs);
        ((Logger) LoggerFactory.getLogger("br.com.wdc")).addAppender(logs);
        var original = System.err;
        originalErr = original;
        System.setErr(new PrintStream(new OutputStream() {
            @Override
            public void write(int b) {
                original.write(b);
                synchronized (err) {
                    err.write(b);
                }
            }

            @Override
            public void write(byte[] b, int off, int len) {
                original.write(b, off, len);
                synchronized (err) {
                    err.write(b, off, len);
                }
            }
        }, true, StandardCharsets.UTF_8));
    }

    public void stop() {
        if (originalErr != null) {
            System.setErr(originalErr);
        }
        ((Logger) LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME)).detachAppender(logs);
        ((Logger) LoggerFactory.getLogger("br.com.wdc")).detachAppender(logs);
    }

    /** What the host logged at ERROR since the last call, through either way. */
    public List<String> take() {
        var errors = new ArrayList<String>();
        synchronized (logs.list) {
            logs.list.stream()
                    .filter(e -> e.getLevel().isGreaterOrEqual(Level.ERROR))
                    .forEach(e -> errors.add(e.getLoggerName() + ": " + e.getFormattedMessage()
                            + (e.getThrowableProxy() == null ? "" : " — " + e.getThrowableProxy().getClassName()
                                    + ": " + e.getThrowableProxy().getMessage())));
            logs.list.clear();
        }
        String text;
        synchronized (err) {
            text = err.toString(StandardCharsets.UTF_8);
            err.reset();
        }
        text.lines()
                .filter(line -> line.startsWith("ERROR ["))
                .forEach(errors::add);
        return errors;
    }
}
