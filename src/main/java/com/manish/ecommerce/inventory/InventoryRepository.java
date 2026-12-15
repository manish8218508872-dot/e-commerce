package com.manish.ecommerce.inventory;

import java.util.Optional;

public interface InventoryRepository {
    Optional<Inventory> findBySkuId(long skuId);

    /**
     * Atomically moves available units to held units. Returns false when the SKU
     * has no stock row or has fewer available units than requested.
     */
    boolean tryHold(ReservationItem item);

    /** Moves held units back to available stock. Throws if the expected units are missing. */
    void releaseHeld(ReservationItem item);

    /** Removes allocated units from held stock. Throws if the expected units are missing. */
    void consumeHeld(ReservationItem item);

    /** Returns previously consumed units to available stock. Throws if the stock row is missing. */
    void restoreConsumed(ReservationItem item);
}
