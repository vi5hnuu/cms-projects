-- Demo data from article 331: hotel 7301 sells three room types for ten nights from 2027-03-10.
INSERT INTO inventory (hotel_id, room_type, night, rooms, overbook, reserved)
SELECT 7301, t.room_type, d::date, t.rooms, t.overbook, t.reserved
FROM (VALUES ('STD-QUEEN', 120, 5, 96), ('KING-VIEW', 40, 2, 39), ('SUITE', 6, 0, 2))
       AS t(room_type, rooms, overbook, reserved),
     generate_series(date '2027-03-10', date '2027-03-19', interval '1 day') AS d;
UPDATE inventory SET reserved = 125 WHERE room_type = 'STD-QUEEN' AND night = '2027-03-13';  -- concert night: full
UPDATE inventory SET stop_sell = true WHERE room_type = 'SUITE' AND night = '2027-03-14';    -- suite closed

-- Prices: base per room type, Friday and Saturday nights +40.00.
INSERT INTO nightly_rate (hotel_id, room_type, night, amount_minor, currency)
SELECT hotel_id, room_type, night,
       CASE room_type WHEN 'STD-QUEEN' THEN 15900 WHEN 'KING-VIEW' THEN 21900 ELSE 48000 END
       + CASE WHEN extract(isodow FROM night) IN (5, 6) THEN 4000 ELSE 0 END,
       'EUR'
FROM inventory WHERE hotel_id = 7301;
