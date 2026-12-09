package com.example.chat;

/** Where a connected device can be reached: its gateway and the epoch of its current connection. */
public record DeviceRoute(String deviceId, String gatewayId, long epoch) {
}
