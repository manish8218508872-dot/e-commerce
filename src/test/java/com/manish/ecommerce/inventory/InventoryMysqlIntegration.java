package com.manish.ecommerce.inventory;

import com.mysql.cj.jdbc.MysqlDataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.Collections;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

public final class InventoryMysqlIntegration {
    private static final Instant NOW = Instant.parse("2026-01-01T12:00:00.123456Z");
    private static final Instant DEADLINE = NOW.plusSeconds(60);

    public static void main(String[] args) throws Exception {
        MysqlDataSource dataSource = new MysqlDataSource();
        dataSource.setURL(requiredEnvironment("ECOMMERCE_TEST_URL"));
        dataSource.setUser(requiredEnvironment("ECOMMERCE_TEST_USER"));
        dataSource.setPassword(System.getenv("ECOMMERCE_TEST_PASSWORD"));

        JdbcTransactionRunner transactions = new JdbcTransactionRunner(dataSource);
        InventoryRepository stock = new JdbcInventoryRepository(transactions::currentConnection);
        ReservationRepository reservations = new JdbcReservationRepository(transactions::currentConnection);
        InventoryService inventory = new InventoryService(stock, reservations, transactions, Clock.fixed(NOW, ZoneOffset.UTC));

        Fixture fixture = transactions.inTransaction(() -> seed(transactions.currentConnection()));
        ReservationItem lastUnit = new ReservationItem(fixture.availableSku, 1);
        ReservationItem soldOut = new ReservationItem(fixture.soldOutSku, 1);
        try {
            inventory.reserve(fixture.firstOrder, Arrays.asList(lastUnit, soldOut), DEADLINE);
            throw new AssertionError("Expected checkout to fail for the unavailable SKU");
        } catch (InsufficientStockException failure) {
            check(failure.getSkuId() == fixture.soldOutSku, "Expected the second SKU to fail");
        }
        checkStock(inventory, fixture.availableSku, 1, 0);
        check(!transactions.inTransaction(() -> reservations.findByOrderIdForUpdate(fixture.firstOrder)).isPresent(),
                "Failed checkout created a reservation");
        System.out.println("PASS: A failed second item rolls back the first hold");

        long winner = raceForLastUnit(inventory, fixture, lastUnit);
        checkStock(inventory, fixture.availableSku, 0, 1);
        System.out.println("PASS: Exactly one buyer holds the last unit");

        InventoryService atDeadline =
                new InventoryService(stock, reservations, transactions, Clock.fixed(DEADLINE, ZoneOffset.UTC));
        Reservation expired = atDeadline.expire(winner);
        check(expired.getStatus() == ReservationStatus.EXPIRED, "Expected the hold to expire at its deadline");
        check(expired.getExpiresAt().equals(DEADLINE), "Expiry changed during the database round trip");
        atDeadline.expire(winner);
        checkStock(inventory, fixture.availableSku, 1, 0);
        System.out.println("PASS: Expiry at the deadline releases the unit exactly once");
    }

    private static long raceForLastUnit(InventoryService inventory, Fixture fixture, ReservationItem item) throws Exception {
        ExecutorService buyers = Executors.newFixedThreadPool(2);
        CyclicBarrier start = new CyclicBarrier(2);
        try {
            Future<Boolean> first = buyers.submit(() -> reserveOne(inventory, fixture.firstOrder, item, start));
            Future<Boolean> second = buyers.submit(() -> reserveOne(inventory, fixture.secondOrder, item, start));
            boolean firstWon = first.get(15, TimeUnit.SECONDS);
            boolean secondWon = second.get(15, TimeUnit.SECONDS);
            check(firstWon != secondWon, "Expected exactly one reservation to succeed");
            return firstWon ? fixture.firstOrder : fixture.secondOrder;
        } finally {
            buyers.shutdownNow();
        }
    }

    private static boolean reserveOne(InventoryService inventory, long orderId, ReservationItem item, CyclicBarrier start)
            throws Exception {
        start.await(5, TimeUnit.SECONDS);
        try {
            inventory.reserve(orderId, Collections.singletonList(item), DEADLINE);
            return true;
        } catch (InsufficientStockException expected) {
            check(expected.getSkuId() == item.getSkuId(), "Unexpected SKU in the stock conflict");
            return false;
        }
    }

    private static Fixture seed(Connection connection) {
        String runId = UUID.randomUUID().toString();
        try {
            long product = insertWithId(connection, "INSERT INTO product (name) VALUES (?)", "Inventory integration check");
            long available = insertSku(connection, product, runId + "-available", 1);
            long soldOut = insertSku(connection, product, runId + "-sold-out", 0);
            return new Fixture(available, soldOut, insertOrder(connection), insertOrder(connection));
        } catch (SQLException failure) {
            throw new IllegalStateException("Could not seed the inventory test database", failure);
        }
    }

    private static long insertSku(Connection connection, long product, String code, int quantity) throws SQLException {
        long sku = insertWithId(connection,
                "INSERT INTO sku (product_id, code, variant_name, price_minor, currency) VALUES (?, ?, ?, 100, 'INR')",
                product, code, code);
        insertRow(connection, "INSERT INTO inventory (sku_id, available_quantity) VALUES (?, ?)", sku, quantity);
        return sku;
    }

    private static long insertOrder(Connection connection) throws SQLException {
        long customer = UUID.randomUUID().getMostSignificantBits() & Long.MAX_VALUE;
        insertRow(connection, "INSERT INTO cart (customer_id) VALUES (?)", customer);
        return insertWithId(connection,
                "INSERT INTO orders (customer_id, cart_version, total_minor, currency) VALUES (?, 0, 100, 'INR')", customer);
    }

    private static long insertWithId(Connection connection, String sql, Object... values) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS)) {
            bindAndInsert(statement, values);
            try (ResultSet keys = statement.getGeneratedKeys()) {
                check(keys.next(), "Expected a generated fixture ID");
                return keys.getLong(1);
            }
        }
    }

    private static void insertRow(Connection connection, String sql, Object... values) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            bindAndInsert(statement, values);
        }
    }

    private static void bindAndInsert(PreparedStatement statement, Object[] values) throws SQLException {
        for (int index = 0; index < values.length; ++index) {
            statement.setObject(index + 1, values[index]);
        }
        check(statement.executeUpdate() == 1, "Expected one fixture row");
    }

    private static void checkStock(InventoryService service, long sku, int available, int held) {
        Inventory stock = service.findStock(sku).orElseThrow(() -> new AssertionError("Expected stock row"));
        check(stock.getAvailableQuantity() == available && stock.getHeldQuantity() == held,
                "Unexpected stock counts for SKU " + sku);
    }

    private static String requiredEnvironment(String name) {
        String value = System.getenv(name);
        if (value == null || value.trim().isEmpty()) {
            throw new IllegalArgumentException("Set " + name + " before running the integration check");
        }
        return value;
    }

    private static void check(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }

    private static final class Fixture {
        private final long availableSku;
        private final long soldOutSku;
        private final long firstOrder;
        private final long secondOrder;

        private Fixture(long availableSku, long soldOutSku, long firstOrder, long secondOrder) {
            this.availableSku = availableSku;
            this.soldOutSku = soldOutSku;
            this.firstOrder = firstOrder;
            this.secondOrder = secondOrder;
        }
    }
}
