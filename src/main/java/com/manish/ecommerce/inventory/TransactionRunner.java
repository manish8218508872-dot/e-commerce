package com.manish.ecommerce.inventory;

import java.util.function.Supplier;

/** Runs repository calls in one transaction, joining an existing checkout transaction when present. */
public interface TransactionRunner {
    /** Commits on success if it opened the transaction. Any failure must roll back or mark it rollback-only. */
    <T> T inTransaction(Supplier<T> work);
}
