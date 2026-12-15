package com.manish.ecommerce.inventory;

import java.util.Optional;

public interface ReservationRepository {
    /** Inserts the reservation and all its items. Fails if the order already has a reservation. */
    void insert(Reservation reservation);

    /** Locks the reservation for this order until the current transaction ends. */
    Optional<Reservation> findByOrderIdForUpdate(long orderId);

    /** Updates the status of a reservation already locked by the current transaction. */
    void updateStatus(long orderId, ReservationStatus status);
}
