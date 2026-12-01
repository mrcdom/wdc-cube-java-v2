package br.com.wdc.store.test.fault;

import java.io.PrintWriter;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.sql.SQLTransientConnectionException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Logger;

import javax.sql.DataSource;

/**
 * A {@link DataSource} that fails where a database fails: once {@linkplain #failAt armed}, the n-th JDBC operation —
 * getting a connection, preparing or running a statement, committing, rolling back, switching autocommit — throws an
 * {@link SQLException} instead of reaching the database. It counts the connections handed out and not yet closed, so a
 * test can tell one was leaked.
 */
final class FaultyDataSource implements DataSource {

    enum Point {
        CONNECT, PREPARE, EXECUTE, COMMIT, ROLLBACK, AUTOCOMMIT
    }

    private final DataSource delegate;
    private final AtomicInteger open = new AtomicInteger();
    /** Operations left before the failure; negative when disarmed. */
    private final AtomicInteger countdown = new AtomicInteger(-1);
    private final List<String> trace = Collections.synchronizedList(new ArrayList<>());

    FaultyDataSource(DataSource delegate) {
        this.delegate = delegate;
    }

    /** The {@code n}-th operation from now (0 = the next one) fails, once. */
    void failAt(int n) {
        trace.clear();
        countdown.set(n);
    }

    void disarm() {
        countdown.set(-1);
    }

    /** Connections handed out and not closed yet. */
    int open() {
        return open.get();
    }

    /** The operations since {@link #failAt}, the failed one marked. */
    List<String> trace() {
        synchronized (trace) {
            return List.copyOf(trace);
        }
    }

    private void step(Point point, String detail) throws SQLException {
        var left = countdown.getAndUpdate(n -> n >= 0 ? n - 1 : n);
        if (left == 0) {
            trace.add(point + " " + detail + " <- FAILS");
            throw new SQLTransientConnectionException("injected failure at " + point, "08006");
        }
        if (left > 0) {
            trace.add(point + " " + detail);
        }
    }

    @Override
    public Connection getConnection() throws SQLException {
        step(Point.CONNECT, "");
        return wrap(delegate.getConnection());
    }

    @Override
    public Connection getConnection(String username, String password) throws SQLException {
        step(Point.CONNECT, "");
        return wrap(delegate.getConnection(username, password));
    }

    private Connection wrap(Connection connection) {
        open.incrementAndGet();
        var closed = new boolean[1];
        InvocationHandler handler = (proxy, method, args) -> {
            switch (method.getName()) {
                case "prepareStatement", "prepareCall", "createStatement" -> {
                    step(Point.PREPARE, args != null && args.length > 0 ? firstWords(args[0]) : "");
                    var statement = (Statement) invoke(connection, method, args);
                    return wrapStatement(statement, args != null && args.length > 0 ? firstWords(args[0]) : "");
                }
                case "commit" -> step(Point.COMMIT, "");
                case "rollback" -> step(Point.ROLLBACK, "");
                case "setAutoCommit" -> step(Point.AUTOCOMMIT, String.valueOf(args[0]));
                case "close" -> {
                    synchronized (closed) {
                        if (!closed[0]) {
                            closed[0] = true;
                            open.decrementAndGet();
                        }
                    }
                }
                default -> {
                    // not a point of failure
                }
            }
            return invoke(connection, method, args);
        };
        return (Connection) Proxy.newProxyInstance(Connection.class.getClassLoader(), new Class<?>[] { Connection.class },
                handler);
    }

    private Statement wrapStatement(Statement statement, String sql) {
        var interfaces = statement instanceof java.sql.CallableStatement
                ? new Class<?>[] { java.sql.CallableStatement.class }
                : statement instanceof java.sql.PreparedStatement
                        ? new Class<?>[] { java.sql.PreparedStatement.class }
                        : new Class<?>[] { Statement.class };
        InvocationHandler handler = (proxy, method, args) -> {
            if (method.getName().startsWith("execute")) {
                step(Point.EXECUTE, sql);
            }
            return invoke(statement, method, args);
        };
        return (Statement) Proxy.newProxyInstance(Statement.class.getClassLoader(), interfaces, handler);
    }

    private static Object invoke(Object target, java.lang.reflect.Method method, Object[] args) throws Throwable {
        try {
            return method.invoke(target, args);
        } catch (InvocationTargetException e) {
            throw e.getCause();
        }
    }

    private static String firstWords(Object sql) {
        var text = String.valueOf(sql).strip();
        return text.length() > 40 ? text.substring(0, 40) + "…" : text;
    }

    // :: The rest of DataSource goes to the delegate

    @Override
    public PrintWriter getLogWriter() throws SQLException {
        return delegate.getLogWriter();
    }

    @Override
    public void setLogWriter(PrintWriter out) throws SQLException {
        delegate.setLogWriter(out);
    }

    @Override
    public void setLoginTimeout(int seconds) throws SQLException {
        delegate.setLoginTimeout(seconds);
    }

    @Override
    public int getLoginTimeout() throws SQLException {
        return delegate.getLoginTimeout();
    }

    @Override
    public Logger getParentLogger() throws SQLFeatureNotSupportedException {
        return delegate.getParentLogger();
    }

    @Override
    public <T> T unwrap(Class<T> iface) throws SQLException {
        return delegate.unwrap(iface);
    }

    @Override
    public boolean isWrapperFor(Class<?> iface) throws SQLException {
        return delegate.isWrapperFor(iface);
    }
}
