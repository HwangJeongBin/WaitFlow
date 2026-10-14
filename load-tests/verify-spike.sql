SELECT
    slot.id AS slot_id,
    slot.capacity,
    slot.reserved_count,
    COUNT(reservation.id) AS active_reservations,
    slot.reserved_count <= slot.capacity AS capacity_valid,
    slot.reserved_count = COUNT(reservation.id) AS count_consistent
FROM slots AS slot
LEFT JOIN reservations AS reservation
    ON reservation.slot_id = slot.id
   AND reservation.status = 'RESERVED'
WHERE slot.id = 1
GROUP BY slot.id, slot.capacity, slot.reserved_count;
