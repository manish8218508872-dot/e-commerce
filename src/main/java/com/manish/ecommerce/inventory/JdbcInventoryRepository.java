package com.manish.ecommerce.inventory;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;

/** Uses the active transaction's connection. Its owner handles commit, rollback, and close. */
public final class JdbcInventoryRepository implements InventoryRepository {
    private final Supplier<Connection> currentConnection;

    public JdbcInventoryRepository(Supplier<Connection> currentConnection) {
        this.currentConnection = Objects.requireNonNull(currentConnection, "currentConnection");
    }

    @Override
    public Optional<Inventory> findBySkuId(long skuId) {
        String sql = "SELECT available_quantity, held_quantity FROM inventory WHERE sku_id = ?";
        try (PreparedStatement statement = currentConnection.get().prepareStatement(sql)) {
            statement.setLong(1, skuId);
            try (ResultSet result = statement.executeQuery()) {
                if (result.next()) {
                    return Optional.of(new Inventory(skuId, result.getInt(1), result.getInt(2)));
                }
                return Optional.empty();
            }
        } catch (SQLException failure) {
            throw new IllegalStateException("Could not read inventory for SKU " + skuId, failure);
        }
    }

    @Override
    public boolean tryHold(ReservationItem item) {
        String sql = "UPDATE inventory "
                + "SET available_quantity = available_quantity - ?, held_quantity = held_quantity + ? "
                + "WHERE sku_id = ? AND available_quantity >= ?";
        int quantity = item.getQuantity();
        return update(sql, quantity, quantity, item.getSkuId(), quantity) == 1;
    }

    @Override
    public void releaseHeld(ReservationItem item) {
        String sql = "UPDATE inventory "
                + "SET available_quantity = available_quantity + ?, held_quantity = held_quantity - ? "
                + "WHERE sku_id = ? AND held_quantity >= ?";
        int quantity = item.getQuantity();
        requireUpdated(update(sql, quantity, quantity, item.getSkuId(), quantity), item);
    }

    @Override
    public void consumeHeld(ReservationItem item) {
        String sql = "UPDATE inventory SET held_quantity = held_quantity - ? "
                + "WHERE sku_id = ? AND held_quantity >= ?";
        int quantity = item.getQuantity();
        requireUpdated(update(sql, quantity, item.getSkuId(), quantity), item);
    }

    @Override
    public void restoreConsumed(ReservationItem item) {
        String sql = "UPDATE inventory SET available_quantity = available_quantity + ? WHERE sku_id = ?";
        requireUpdated(update(sql, item.getQuantity(), item.getSkuId()), item);
    }

    private int update(String sql, long... parameters) {
        Connection connection = currentConnection.get();
        try {
            if (connection.getAutoCommit()) {
                throw new IllegalStateException("Inventory changes require an active transaction");
            }
            try (PreparedStatement statement = connection.prepareStatement(sql)) {
                for (int index = 0; index < parameters.length; index++) {
                    statement.setLong(index + 1, parameters[index]);
                }
                return statement.executeUpdate();
            }
        } catch (SQLException failure) {
            throw new IllegalStateException("Could not update inventory", failure);
        }
    }

    private void requireUpdated(int updatedRows, ReservationItem item) {
        if (updatedRows != 1) {
            throw new IllegalStateException("Expected stock update failed for SKU " + item.getSkuId());
        }
    }
}
