package com.afs.db;

import java.io.PrintWriter;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.sql.CallableStatement;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;
import javax.sql.DataSource;
import org.springframework.jdbc.datasource.DelegatingDataSource;

/**
 * Rewrites SQL on its way to the driver, so dialect differences stay in one place instead of
 * leaking into 33 statements across 11 classes.
 *
 * <ul>
 *   <li>{@code MERGE INTO t (cols) KEY (keys) VALUES (...)} → {@code INSERT ... ON DUPLICATE KEY UPDATE}
 *       (H2 in MySQL mode understands both, so this rewrite is always safe)</li>
 *   <li>{@code CAST(x AS VARCHAR)} → {@code CAST(x AS CHAR)} — MySQL has no VARCHAR cast target;
 *       applied only when the driver reports MySQL.</li>
 * </ul>
 */
public class RewritingDataSource extends DelegatingDataSource {

    private volatile Boolean mySql;

    public RewritingDataSource(DataSource target) {
        super(target);
    }

    private boolean isMySql() {
        Boolean known = mySql;
        if (known != null) return known;
        boolean detected = false;
        try (Connection connection = super.getConnection()) {
            String product = connection.getMetaData().getDatabaseProductName();
            detected = product != null && product.toLowerCase().contains("mysql");
        } catch (SQLException ignored) {
            // Fall back to the conservative path: no MySQL-specific rewriting.
        }
        mySql = detected;
        return detected;
    }

    String prepare(String sql) {
        return rewrite(sql, isMySql());
    }

    /** Pure rewrite, exposed for unit tests; MySQL has no {@code CAST(... AS VARCHAR)} target. */
    static String rewrite(String sql, boolean mySql) {
        if (sql == null) return null;
        String rewritten = DialectJdbcTemplate.translate(sql);
        if (mySql && rewritten.toUpperCase(java.util.Locale.ROOT).contains("AS VARCHAR")) {
            rewritten = rewritten.replaceAll("(?i)\\bAS\\s+VARCHAR\\b", "AS CHAR");
        }
        return rewritten;
    }

    @Override
    public Connection getConnection() throws SQLException {
        return wrapConnection(super.getConnection());
    }

    @Override
    public Connection getConnection(String username, String password) throws SQLException {
        return wrapConnection(super.getConnection(username, password));
    }

    private Connection wrapConnection(Connection connection) {
        return (Connection) Proxy.newProxyInstance(Connection.class.getClassLoader(),
                new Class<?>[]{Connection.class}, (proxy, method, args) -> {
                    String name = method.getName();
                    Object[] effective = args;
                    if (args != null && args.length > 0 && args[0] instanceof String sql
                            && (name.startsWith("prepare") || name.equals("nativeSQL"))) {
                        effective = args.clone();
                        effective[0] = prepare(sql);
                    }
                    Object result = invoke(connection, method, effective);
                    if (result instanceof Statement statement) {
                        return wrapStatement(statement);
                    }
                    return result;
                });
    }

    private Object wrapStatement(Statement statement) {
        Class<?>[] interfaces = statement instanceof CallableStatement
                ? new Class<?>[]{CallableStatement.class, PreparedStatement.class}
                : statement instanceof PreparedStatement
                ? new Class<?>[]{PreparedStatement.class}
                : new Class<?>[]{Statement.class};
        return Proxy.newProxyInstance(Statement.class.getClassLoader(), interfaces,
                (proxy, method, args) -> {
                    String name = method.getName();
                    Object[] effective = args;
                    if (args != null && args.length > 0 && args[0] instanceof String sql
                            && (name.startsWith("execute") || name.equals("addBatch"))) {
                        effective = args.clone();
                        effective[0] = prepare(sql);
                    }
                    return invoke(statement, method, effective);
                });
    }

    private static Object invoke(Object target, java.lang.reflect.Method method, Object[] args) throws Throwable {
        try {
            return method.invoke(target, args);
        } catch (InvocationTargetException failure) {
            throw failure.getCause();
        }
    }

    // DelegatingDataSource does not forward these for our proxy; keep them explicit.
    @Override
    public PrintWriter getLogWriter() throws SQLException {
        return getTargetDataSource().getLogWriter();
    }

    @Override
    public void setLogWriter(PrintWriter out) throws SQLException {
        getTargetDataSource().setLogWriter(out);
    }

    @Override
    public int getLoginTimeout() throws SQLException {
        return getTargetDataSource().getLoginTimeout();
    }

    @Override
    public void setLoginTimeout(int seconds) throws SQLException {
        getTargetDataSource().setLoginTimeout(seconds);
    }
}
