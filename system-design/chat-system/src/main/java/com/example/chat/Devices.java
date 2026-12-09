package com.example.chat;

import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class Devices {
    private final JdbcClient db;

    Devices(JdbcClient db) {
        this.db = db;
    }

    Optional<String> userOf(String deviceId) {
        return db.sql("SELECT user_id FROM devices WHERE device_id = ?").param(deviceId).query(String.class).optional();
    }
}
