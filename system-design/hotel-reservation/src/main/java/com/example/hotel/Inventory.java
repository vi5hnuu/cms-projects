package com.example.hotel;

import java.time.LocalDate;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * The room-type counters. Every writer locks rows in one global order, (hotel, room type, night),
 * so two transactions that share nights can't deadlock.
 */
@Repository
public class Inventory {
    private final JdbcClient db;

    public Inventory(JdbcClient db) {
        this.db = db;
    }

    /**
     * Adds {@code rooms} to every night of the stay that still has room, and returns how many nights it
     * updated. The caller compares that with the stay's nights: fewer means sold out (or stopped, or not
     * loaded), and the caller must roll back, because a conditional update happily updates the rows that fit.
     */
    public int reserve(long hotelId, String roomType, LocalDate checkIn, LocalDate checkOut, int rooms) {
        return db.sql("""
                WITH locked AS (                      -- lock the stay's nights in date order first
                    SELECT night FROM inventory
                     WHERE hotel_id = :hotel AND room_type = :type AND night >= :in AND night < :out
                     ORDER BY night
                       FOR UPDATE),
                upd AS (                              -- then check and write in one statement per row
                    UPDATE inventory i SET reserved = i.reserved + :rooms
                      FROM locked l
                     WHERE i.hotel_id = :hotel AND i.room_type = :type AND i.night = l.night
                       AND NOT i.stop_sell
                       AND i.reserved + :rooms <= i.rooms + i.overbook
                    RETURNING 1)
                SELECT count(*) FROM upd""")
                .param("hotel", hotelId).param("type", roomType)
                .param("in", checkIn).param("out", checkOut).param("rooms", rooms)
                .query(Integer.class).single();
    }

    /** A stay whose rooms go back on sale. */
    public record Stay(long hotelId, String roomType, LocalDate checkIn, LocalDate checkOut, int rooms) {
    }

    private record Night(long hotelId, String roomType, LocalDate night) {
        static final Comparator<Night> LOCK_ORDER = Comparator.comparingLong(Night::hotelId)
                .thenComparing(Night::roomType).thenComparing(Night::night);
    }

    /**
     * Subtracts the stays' rooms from their nights. Several stays may share a night (an expiry batch), so
     * the rooms are summed per night first, then each row is updated once, in lock order.
     */
    public void release(List<Stay> stays) {
        Map<Night, Integer> perNight = new TreeMap<>(Night.LOCK_ORDER);
        for (Stay s : stays)
            for (LocalDate n = s.checkIn(); n.isBefore(s.checkOut()); n = n.plusDays(1))
                perNight.merge(new Night(s.hotelId(), s.roomType(), n), s.rooms(), Integer::sum);
        perNight.forEach((n, rooms) -> db.sql("""
                        UPDATE inventory SET reserved = reserved - ?
                         WHERE hotel_id = ? AND room_type = ? AND night = ?""")
                .params(rooms, n.hotelId(), n.roomType(), n.night())
                .update());
    }
}
