package com.manish.ecommerce.inventory;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.function.UnaryOperator;

/** Coordinates stock changes and reservation transitions in the same transaction. */
public final class InventoryService {
    private final InventoryRepository inventory;
    private final ReservationRepository reservations;
    private final TransactionRunner transactions;
    private final Clock clock;

    public InventoryService(
            InventoryRepository inventory,
            ReservationRepository reservations,
            TransactionRunner transactions,
            Clock clock) {
        this.inventory = Objects.requireNonNull(inventory, "inventory");
        this.reservations = Objects.requireNonNull(reservations, "reservations");
        this.transactions = Objects.requireNonNull(transactions, "transactions");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    public Optional<Inventory> findStock(long skuId) {
        return transactions.inTransaction(() -> inventory.findBySkuId(skuId));
    }

    /** Holds stock for an order the caller has already inserted in the checkout transaction. */
    public Reservation reserve(long orderId, List<ReservationItem> items, Instant expiresAt) {
        Reservation reservation = new Reservation(orderId, ReservationStatus.HELD, expiresAt, items);
        requireFutureExpiry(reservation);
        return transactions.inTransaction(() -> {
            // All reservations update stock rows in SKU order to reduce deadlocks.
            for (ReservationItem item : reservation.getItems()) {
                if (!inventory.tryHold(item)) {
                    throw new InsufficientStockException(item.getSkuId());
                }
            }
            requireFutureExpiry(reservation);
            reservations.insert(reservation);
            return reservation;
        });
    }

    /** Returns the resulting reservation, including the existing state if consumption is no longer allowed. */
    public Reservation consume(long orderId) {
        return change(orderId, reservation -> reservation.consume(clock.instant()), inventory::consumeHeld);
    }

    public Reservation release(long orderId) {
        return change(orderId, Reservation::release, inventory::releaseHeld);
    }

    public Reservation expire(long orderId) {
        return change(orderId, reservation -> reservation.expire(clock.instant()), inventory::releaseHeld);
    }

    /** Call after a definitive payment capture failure. */
    public Reservation restock(long orderId) {
        return change(orderId, Reservation::restock, inventory::restoreConsumed);
    }

    private void requireFutureExpiry(Reservation reservation) {
        if (!clock.instant().isBefore(reservation.getExpiresAt())) {
            throw new IllegalArgumentException("Reservation expiry must be in the future");
        }
    }

    private Reservation change(
            long orderId,
            UnaryOperator<Reservation> transition,
            Consumer<ReservationItem> updateStock) {
        return transactions.inTransaction(() -> {
            Reservation current = reservations.findByOrderIdForUpdate(orderId)
                    .orElseThrow(() -> new NoSuchElementException("No reservation for order " + orderId));
            Reservation updated = transition.apply(current);
            if (current.getStatus() == updated.getStatus()) {
                return current;
            }
            updated.getItems().forEach(updateStock);
            reservations.updateStatus(orderId, updated.getStatus());
            return updated;
        });
    }
}
