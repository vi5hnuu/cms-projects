package com.example.wallet;

import com.example.wallet.WalletState.Outgoing;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.net.URI;
import java.time.Instant;
import java.util.Optional;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/** Part 1's API, minus authentication and history. Amounts are integer cents, EUR only. */
@RestController
@RequestMapping("/v1")
class WalletController {

    record Amount(long value, String currency) {}

    record TransferRequest(@JsonProperty("from_wallet") String fromWallet,
                           @JsonProperty("to_wallet") String toWallet, Amount amount, String note) {}

    record TopUpRequest(Amount amount) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record TransferView(@JsonProperty("transfer_id") String transferId, String status, String reason) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record BalanceView(String wallet, Amount balance, Instant at) {}

    private final Partitions partitions;
    private final TransferCoordinator coordinator;

    WalletController(Partitions partitions, TransferCoordinator coordinator) {
        this.partitions = partitions;
        this.coordinator = coordinator;
    }

    /** Opens a wallet with a zero balance (idempotent). */
    @PutMapping("/wallets/{id}")
    BalanceView open(@PathVariable String id) {
        partitions.of(id).open(id);
        return balance(id, null);
    }

    /** Money coming in from outside; in the full system the payment system (articles 343-345) sends it. */
    @PostMapping("/wallets/{id}/top-ups")
    ResponseEntity<?> topUp(@PathVariable String id, @RequestHeader("Idempotency-Key") String key,
                            @RequestBody TopUpRequest body) {
        long cents = cents(body.amount());
        String topUpId = TransferIds.topUp(id, key);
        return switch (partitions.of(id).topUp(topUpId, id, cents)) {
            case TOPPED_UP -> ResponseEntity.status(HttpStatus.CREATED)
                    .body(new TransferView(topUpId, "completed", null));
            case KEY_REUSED -> problem(HttpStatus.UNPROCESSABLE_ENTITY, "idempotency_key_reused", topUpId);
            case NO_SUCH_WALLET -> problem(HttpStatus.NOT_FOUND, "no_such_wallet", null);
        };
    }

    @PostMapping("/transfers")
    ResponseEntity<?> transfer(@RequestHeader("Idempotency-Key") String key, @RequestBody TransferRequest body) {
        if (body.fromWallet() == null || body.toWallet() == null || body.fromWallet().equals(body.toWallet())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "from_wallet and to_wallet must differ");
        }
        TransferResult r = coordinator.transfer(
                new TransferCommand(body.fromWallet(), body.toWallet(), cents(body.amount()), key));
        return switch (r.status()) {
            case COMPLETED -> ResponseEntity.status(HttpStatus.CREATED)
                    .body(new TransferView(r.transferId(), "completed", null));
            case PENDING -> ResponseEntity.accepted().location(URI.create("/v1/transfers/" + r.transferId()))
                    .body(new TransferView(r.transferId(), "pending", null));
            case REJECTED -> problem(HttpStatus.UNPROCESSABLE_ENTITY, r.reason(), r.transferId());
        };
    }

    /** The sender's partition holds the record; the ID doesn't say which one, so ask each (there are few). */
    @GetMapping("/transfers/{id}")
    TransferView transfer(@PathVariable String id) {
        for (PartitionClient p : partitions.all()) {
            Optional<Outgoing> found = p.status(id);
            if (found.isPresent()) {
                return switch (found.get().status()) {
                    case DEBITED -> new TransferView(id, "pending", null);
                    case FINISHED -> new TransferView(id, "completed", null);
                    case REJECTED_FUNDS -> new TransferView(id, "rejected", DebitResult.REJECTED_FUNDS.reason());
                    case CANCELLED -> new TransferView(id, "rejected", DebitResult.CANCELLED.reason());
                    case REFUNDED -> new TransferView(id, "rejected", DebitResult.REFUNDED.reason());
                };
            }
        }
        throw new ResponseStatusException(HttpStatus.NOT_FOUND, "no such transfer");
    }

    /** Current balance from the partition; with {@code at}, replayed from the durable log. */
    @GetMapping("/wallets/{id}/balance")
    BalanceView balance(@PathVariable String id,
                        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant at) {
        PartitionClient p = partitions.of(id);
        Optional<Long> cents = at == null
                ? p.balance(id)
                : Replay.balanceAt(p.durableEvents(), id, at.toEpochMilli());
        return cents.map(c -> new BalanceView(id, new Amount(c, "EUR"), at))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "no such wallet"));
    }

    @ExceptionHandler(NoAnswer.class)
    ResponseEntity<ProblemDetail> unavailable(NoAnswer e) {
        ProblemDetail pd = ProblemDetail.forStatusAndDetail(HttpStatus.SERVICE_UNAVAILABLE, e.getMessage());
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).header("Retry-After", "1").body(pd);
    }

    private static long cents(Amount amount) {
        if (amount == null || !"EUR".equals(amount.currency()) || amount.value() <= 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "amount must be a positive number of EUR cents");
        }
        return amount.value();
    }

    private static ResponseEntity<ProblemDetail> problem(HttpStatus status, String reason, String transferId) {
        ProblemDetail pd = ProblemDetail.forStatusAndDetail(status, reason);
        pd.setType(URI.create(reason));
        if (transferId != null) {
            pd.setProperty("transfer_id", transferId);
        }
        return ResponseEntity.status(status).body(pd);
    }
}
