-- V9 and V10 seeded visual occupancy without matching Reservation rows.
-- Rebuild the denormalized counter from PostgreSQL's authoritative reservation state.
WITH active_reservation_counts AS (
    SELECT
        slot.id AS slot_id,
        COUNT(reservation.id)::INTEGER AS active_count
    FROM slots AS slot
    LEFT JOIN reservations AS reservation
        ON reservation.slot_id = slot.id
       AND reservation.status = 'RESERVED'
    GROUP BY slot.id
)
UPDATE slots AS slot
SET reserved_count = active_reservation_counts.active_count,
    version = slot.version + 1
FROM active_reservation_counts
WHERE slot.id = active_reservation_counts.slot_id
  AND slot.reserved_count <> active_reservation_counts.active_count;
