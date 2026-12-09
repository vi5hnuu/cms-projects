package com.example.collab;

/** The append's epoch no longer matches documents.owner_epoch: another session server owns the document. */
public class StaleEpochException extends RuntimeException {
    public StaleEpochException(String docId, long epoch) {
        super("epoch " + epoch + " no longer owns " + docId);
    }
}
