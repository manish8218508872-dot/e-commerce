package com.manish.ecommerce.inventory;

/** Snapshot of the stock counts for one SKU. */
public final class Inventory {
    private final long skuId;
    private final int availableQuantity;
    private final int heldQuantity;

    public Inventory(long skuId, int availableQuantity, int heldQuantity) {
        if (skuId <= 0 || availableQuantity < 0 || heldQuantity < 0) {
            throw new IllegalArgumentException("Stock requires a positive SKU ID and non-negative quantities");
        }
        this.skuId = skuId;
        this.availableQuantity = availableQuantity;
        this.heldQuantity = heldQuantity;
    }

    public long getSkuId() {
        return skuId;
    }

    public int getAvailableQuantity() {
        return availableQuantity;
    }

    public int getHeldQuantity() {
        return heldQuantity;
    }
}
