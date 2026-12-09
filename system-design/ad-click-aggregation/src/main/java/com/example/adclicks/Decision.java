package com.example.adclicks;

/** What the classifier does with one click of an impression. */
public enum Decision {
    DROP,          // the same click ID again: a resent copy, ignored
    KEEP_INVALID,  // the click server already marked it invalid: counted as invalid
    BILL,          // the impression's first valid click
    SWAP,          // earlier than the billed click: bill this one, the old one becomes a duplicate
    DUPLICATE      // a second real click on the impression: counted as invalid "duplicate"
}
