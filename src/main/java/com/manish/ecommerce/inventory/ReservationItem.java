package com.manish.ecommerce.inventory;

public final class ReservationItem {
    private final long skuId;
    private final int quantity;

    public ReservationItem(long skuId, int quantity) {
        if (skuId <= 0 || quantity <= 0) {
            throw new IllegalArgumentException("Reservation items require a positive SKU ID and quantity");
        }
        this.skuId = skuId;
        this.quantity = quantity;
    }

    public long getSkuId() {
        return skuId;
    }

    public int getQuantity() {
        return quantity;
    }
}
