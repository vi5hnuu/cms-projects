package com.example.wallet;

/** What the API answers: 201 completed, 202 pending (poll), or 422 rejected with a reason. */
public record TransferResult(String transferId, Status status, String reason) {

    public enum Status { COMPLETED, PENDING, REJECTED }

    public static TransferResult completed(String transferId) {
        return new TransferResult(transferId, Status.COMPLETED, null);
    }

    public static TransferResult pending(String transferId) {
        return new TransferResult(transferId, Status.PENDING, null);
    }

    public static TransferResult rejected(String transferId, String reason) {
        return new TransferResult(transferId, Status.REJECTED, reason);
    }
}
