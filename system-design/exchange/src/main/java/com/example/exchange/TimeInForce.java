package com.example.exchange;

/** DAY rests until the close; IOC trades what it can and cancels the rest; FOK trades all of it now or nothing. */
public enum TimeInForce {
    DAY, IOC, FOK
}
