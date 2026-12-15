package com.manish.ecommerce.inventory;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;

/** The lifecycle of the stock held for a single order. */
public final class Reservation {
    private final long orderId;
    private final ReservationStatus status;
    private final Instant expiresAt;
    private final List<ReservationItem> items;

    public Reservation(long orderId, ReservationStatus status, Instant expiresAt, List<ReservationItem> items) {
        if (orderId <= 0) {
            throw new IllegalArgumentException("Order ID must be positive");
        }
        if (items.isEmpty()) {
            throw new IllegalArgumentException("A reservation must contain at least one SKU");
        }
        List<ReservationItem> sortedItems = new ArrayList<>(items);
        sortedItems.sort(Comparator.comparingLong(ReservationItem::getSkuId));
        for (int index = 1; index < sortedItems.size(); index++) {
            if (sortedItems.get(index - 1).getSkuId() == sortedItems.get(index).getSkuId()) {
                throw new IllegalArgumentException("A reservation may contain each SKU only once");
            }
        }
        this.orderId = orderId;
        this.status = Objects.requireNonNull(status, "status");
        this.expiresAt = Objects.requireNonNull(expiresAt, "expiresAt").truncatedTo(ChronoUnit.MICROS);
        this.items = Collections.unmodifiableList(sortedItems);
    }

    public long getOrderId() {
        return orderId;
    }

    public ReservationStatus getStatus() {
        return status;
    }

    public Instant getExpiresAt() {
        return expiresAt;
    }

    public List<ReservationItem> getItems() {
        return items;
    }

    public Reservation consume(Instant now) {
        return status == ReservationStatus.HELD && now.isBefore(expiresAt)
                ? withStatus(ReservationStatus.CONSUMED)
                : this;
    }

    public Reservation release() {
        return status == ReservationStatus.HELD ? withStatus(ReservationStatus.RELEASED) : this;
    }

    public Reservation expire(Instant now) {
        return status == ReservationStatus.HELD && !now.isBefore(expiresAt)
                ? withStatus(ReservationStatus.EXPIRED)
                : this;
    }

    public Reservation restock() {
        return status == ReservationStatus.CONSUMED ? withStatus(ReservationStatus.RESTOCKED) : this;
    }

    private Reservation withStatus(ReservationStatus nextStatus) {
        return new Reservation(orderId, nextStatus, expiresAt, items);
    }
}
