package com.manish.ecommerce.inventory;

public final class InsufficientStockException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    private final long skuId;

    public InsufficientStockException(long skuId) {
        super("Insufficient available stock for SKU " + skuId);
        this.skuId = skuId;
    }

    public long getSkuId() {
        return skuId;
    }
}
