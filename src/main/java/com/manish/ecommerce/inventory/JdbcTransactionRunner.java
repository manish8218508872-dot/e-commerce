package com.manish.ecommerce.inventory;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.Objects;
import java.util.function.Supplier;
import javax.sql.DataSource;

/** Shares a JDBC connection across synchronous repository calls in one transaction. */
public final class JdbcTransactionRunner implements TransactionRunner {
    private final DataSource dataSource;
    private final ThreadLocal<Transaction> activeTransaction = new ThreadLocal<>();

    public JdbcTransactionRunner(DataSource dataSource) {
        this.dataSource = Objects.requireNonNull(dataSource, "dataSource");
    }

    /** Pass this method to repositories that participate in transactions opened by this runner. */
    public Connection currentConnection() {
        Transaction transaction = activeTransaction.get();
        if (transaction == null) {
            throw new IllegalStateException("No active JDBC transaction on this thread");
        }
        return transaction.connection;
    }

    @Override
    public <T> T inTransaction(Supplier<T> work) {
        Objects.requireNonNull(work, "work");
        Transaction existing = activeTransaction.get();
        if (existing != null) {
            try {
                return work.get();
            } catch (RuntimeException | Error failure) {
                existing.rollbackOnly = true;
                throw failure;
            }
        }

        try (Connection connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            Transaction transaction = new Transaction(connection);
            activeTransaction.set(transaction);
            try {
                T result = work.get();
                if (transaction.rollbackOnly) {
                    throw new IllegalStateException("A nested operation marked the JDBC transaction for rollback");
                }
                connection.commit();
                return result;
            } catch (SQLException | RuntimeException | Error failure) {
                rollback(connection, failure);
                throw failure;
            } finally {
                activeTransaction.remove();
            }
        } catch (SQLException failure) {
            throw new IllegalStateException("JDBC transaction failed", failure);
        }
    }

    private void rollback(Connection connection, Throwable failure) {
        try {
            connection.rollback();
        } catch (SQLException rollbackFailure) {
            if (rollbackFailure != failure) {
                failure.addSuppressed(rollbackFailure);
            }
        }
    }

    private static final class Transaction {
        private final Connection connection;
        private boolean rollbackOnly;

        private Transaction(Connection connection) {
            this.connection = connection;
        }
    }
}
