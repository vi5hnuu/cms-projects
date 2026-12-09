package com.example.wallet;

import com.fasterxml.jackson.annotation.JsonAutoDetect;
import com.fasterxml.jackson.annotation.JsonAutoDetect.Visibility;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.TreeMap;

/**
 * One partition's state, which is nothing but the result of applying its events in order.
 * {@link #apply} is bookkeeping only: no checks, no clock, no randomness. Sorted maps keep the
 * serialized form, and so the hash, identical on every replay.
 */
@JsonAutoDetect(fieldVisibility = Visibility.ANY, getterVisibility = Visibility.NONE,
        isGetterVisibility = Visibility.NONE)
public final class WalletState {

    public enum Status { DEBITED, FINISHED, REJECTED_FUNDS, CANCELLED, REFUNDED }

    /** A transfer this partition sends: Part 2's transfer record, kept in replayed state. */
    public record Outgoing(String transferId, String from, String to, long cents, Status status, long at) {
        Outgoing with(Status newStatus) {
            return new Outgoing(transferId, from, to, cents, newStatus, at);
        }
    }

    public record TopUp(String wallet, long cents) {}

    private TreeMap<String, Long> balances = new TreeMap<>();      // wallet -> cents
    private long transit;                                          // debited here, not yet credited: money in flight
    private TreeMap<String, Outgoing> outgoing = new TreeMap<>();  // transfer ID -> record (sender side)
    private TreeMap<String, CreditResult> incoming = new TreeMap<>(); // transfer ID -> answer given (receiver side)
    private TreeMap<String, TopUp> topUps = new TreeMap<>();       // top-up ID -> what it was
    private long lastAt;                                           // time stamp of the last event

    public void apply(Event event) {
        switch (event) {
            case Event.Opened e -> balances.put(e.wallet(), 0L);
            case Event.ToppedUp e -> {
                balances.merge(e.wallet(), e.cents(), Long::sum);
                topUps.put(e.topUpId(), new TopUp(e.wallet(), e.cents()));
            }
            case Event.Debited e -> {
                balances.merge(e.from(), -e.cents(), Long::sum);
                transit += e.cents();
                outgoing.put(e.transferId(),
                        new Outgoing(e.transferId(), e.from(), e.to(), e.cents(), Status.DEBITED, e.at()));
            }
            case Event.DebitRejected e -> outgoing.put(e.transferId(),
                    new Outgoing(e.transferId(), e.from(), e.to(), e.cents(), Status.REJECTED_FUNDS, e.at()));
            case Event.Credited e -> {
                balances.merge(e.to(), e.cents(), Long::sum);
                transit -= e.cents();
                incoming.put(e.transferId(), CreditResult.CREDITED);
            }
            case Event.CreditRefused e -> incoming.put(e.transferId(), CreditResult.REFUSED);
            case Event.Cancelled e -> {
                if (e.refund() > 0) {
                    balances.merge(e.from(), e.refund(), Long::sum);
                    transit -= e.refund();
                    outgoing.put(e.transferId(), outgoing.get(e.transferId()).with(Status.REFUNDED));
                } else {
                    outgoing.put(e.transferId(), new Outgoing(e.transferId(), null, null, 0, Status.CANCELLED, e.at()));
                }
            }
            case Event.Finished e -> outgoing.put(e.transferId(), outgoing.get(e.transferId()).with(Status.FINISHED));
        }
        lastAt = event.at();
    }

    public boolean hasWallet(String wallet) {
        return balances.containsKey(wallet);
    }

    /** The balance in cents, or null if the wallet doesn't live here (or isn't open). */
    public Long balance(String wallet) {
        return balances.get(wallet);
    }

    public Outgoing outgoing(String transferId) {
        return outgoing.get(transferId);
    }

    public CreditResult incoming(String transferId) {
        return incoming.get(transferId);
    }

    public TopUp topUp(String topUpId) {
        return topUps.get(topUpId);
    }

    public List<Outgoing> pendingBefore(long at) {
        return outgoing.values().stream().filter(o -> o.status() == Status.DEBITED && o.at() < at).toList();
    }

    public long transit() {
        return transit;
    }

    public long lastAt() {
        return lastAt;
    }

    public long totalBalances() {
        return balances.values().stream().mapToLong(Long::longValue).sum();
    }

    public long totalTopUps() {
        return topUps.values().stream().mapToLong(TopUp::cents).sum();
    }

    /** Money in this partition: wallets, in flight, and what came in through top-ups. */
    public record Totals(String hash, long balances, long transit, long topUps) {}

    public Totals totals() {
        return new Totals(hash(), totalBalances(), transit, totalTopUps());
    }

    /** SHA-256 of the canonical JSON form, shortened: equal hashes mean equal states. */
    public String hash() {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(Json.MAPPER.writeValueAsBytes(this));
            return HexFormat.of().formatHex(digest, 0, 8);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
