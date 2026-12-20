package com.manish.ecommerce.inventory;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;

/** Persists reservations using the same transaction as the inventory changes. */
public final class JdbcReservationRepository implements ReservationRepository {
    private final Supplier<Connection> currentConnection;

    public JdbcReservationRepository(Supplier<Connection> currentConnection) {
        this.currentConnection = Objects.requireNonNull(currentConnection, "currentConnection");
    }

    @Override
    public void insert(Reservation reservation) {
        try {
            Connection connection = transactionConnection();
            long reservationId = insertReservation(connection, reservation);
            insertItems(connection, reservationId, reservation.getItems());
        } catch (SQLException failure) {
            throw new IllegalStateException("Could not insert reservation for order " + reservation.getOrderId(), failure);
        }
    }

    @Override
    public Optional<Reservation> findByOrderIdForUpdate(long orderId) {
        String sql = "SELECT id, status, expires_at FROM reservation WHERE order_id = ? FOR UPDATE";
        try {
            Connection connection = transactionConnection();
            long reservationId;
            ReservationStatus status;
            Instant expiresAt;
            try (PreparedStatement statement = connection.prepareStatement(sql)) {
                statement.setLong(1, orderId);
                try (ResultSet row = statement.executeQuery()) {
                    if (!row.next()) {
                        return Optional.empty();
                    }
                    reservationId = row.getLong(1);
                    status = ReservationStatus.valueOf(row.getString(2));
                    expiresAt = row.getObject(3, LocalDateTime.class).toInstant(ZoneOffset.UTC);
                }
            }
            List<ReservationItem> items = findItems(connection, reservationId);
            return Optional.of(new Reservation(orderId, status, expiresAt, items));
        } catch (SQLException failure) {
            throw new IllegalStateException("Could not lock reservation for order " + orderId, failure);
        }
    }

    @Override
    public void updateStatus(long orderId, ReservationStatus status) {
        String sql = "UPDATE reservation SET status = ? WHERE order_id = ?";
        try (PreparedStatement statement = transactionConnection().prepareStatement(sql)) {
            statement.setString(1, status.name());
            statement.setLong(2, orderId);
            if (statement.executeUpdate() != 1) {
                throw new IllegalStateException("Expected a reservation for order " + orderId);
            }
        } catch (SQLException failure) {
            throw new IllegalStateException("Could not update reservation for order " + orderId, failure);
        }
    }

    private long insertReservation(Connection connection, Reservation reservation) throws SQLException {
        String sql = "INSERT INTO reservation (order_id, status, expires_at) VALUES (?, ?, ?)";
        try (PreparedStatement statement = connection.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS)) {
            statement.setLong(1, reservation.getOrderId());
            statement.setString(2, reservation.getStatus().name());
            statement.setObject(3, LocalDateTime.ofInstant(reservation.getExpiresAt(), ZoneOffset.UTC));
            statement.executeUpdate();
            try (ResultSet keys = statement.getGeneratedKeys()) {
                if (!keys.next()) {
                    throw new SQLException("Reservation insert returned no ID");
                }
                return keys.getLong(1);
            }
        }
    }

    private void insertItems(Connection connection, long reservationId, List<ReservationItem> items) throws SQLException {
        String sql = "INSERT INTO reservation_item (reservation_id, sku_id, quantity) VALUES (?, ?, ?)";
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            for (ReservationItem item : items) {
                statement.setLong(1, reservationId);
                statement.setLong(2, item.getSkuId());
                statement.setInt(3, item.getQuantity());
                statement.addBatch();
            }
            statement.executeBatch();
        }
    }

    private List<ReservationItem> findItems(Connection connection, long reservationId) throws SQLException {
        // Use a locking read here too so an earlier snapshot cannot hide the reservation's items.
        String sql = "SELECT sku_id, quantity FROM reservation_item WHERE reservation_id = ? FOR UPDATE";
        List<ReservationItem> items = new ArrayList<>();
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setLong(1, reservationId);
            try (ResultSet rows = statement.executeQuery()) {
                while (rows.next()) {
                    items.add(new ReservationItem(rows.getLong(1), rows.getInt(2)));
                }
            }
        }
        return items;
    }

    private Connection transactionConnection() throws SQLException {
        Connection connection = currentConnection.get();
        if (connection.getAutoCommit()) {
            throw new IllegalStateException("Reservation operations require an active transaction");
        }
        return connection;
    }
}
