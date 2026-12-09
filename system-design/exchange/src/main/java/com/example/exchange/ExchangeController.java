package com.example.exchange;

import com.example.exchange.InboundMessage.Cancel;
import com.example.exchange.InboundMessage.NewOrder;
import com.example.exchange.InboundMessage.Replace;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * A stand-in for the order entry gateway: checks each message on its own, then hands it to the partition.
 * Prices are integer ticks of 0.01 (4129 = 41.29). Responses list the engine's outputs as text lines.
 */
@RestController
public class ExchangeController {
    private final Exchange exchange;

    public ExchangeController(Exchange exchange) {
        this.exchange = exchange;
    }

    public record NewOrderRequest(String member, Side side, Long qty, Long price, TimeInForce tif) {}

    public record ReplaceRequest(Long qty, Long price) {}

    public record Response(long inputSeq, List<String> events) {}

    public record BookView(List<OrderBook.Level> asks, List<OrderBook.Level> bids) {}

    @PostMapping("/orders")
    public Response newOrder(@RequestBody NewOrderRequest r) {
        if (r.member() == null || r.member().isBlank() || r.side() == null) throw new IllegalArgumentException("member and side are required");
        TimeInForce tif = r.tif() == null ? TimeInForce.DAY : r.tif();
        return respond(exchange.submit(new NewOrder(r.member(), r.side(), positive(r.qty(), "qty"), positive(r.price(), "price"), tif)));
    }

    @PutMapping("/orders/{id}")
    public Response replace(@PathVariable long id, @RequestBody ReplaceRequest r) {
        return respond(exchange.submit(new Replace(id, positive(r.qty(), "qty"), positive(r.price(), "price"))));
    }

    @DeleteMapping("/orders/{id}")
    public Response cancel(@PathVariable long id) {
        return respond(exchange.submit(new Cancel(id)));
    }

    @GetMapping("/book")
    public BookView book() {
        return new BookView(exchange.levels(Side.SELL), exchange.levels(Side.BUY));
    }

    @GetMapping("/replay")
    public Exchange.Replay replay() {
        return exchange.replay();
    }

    private static Response respond(Exchange.Result result) {
        return new Response(result.inputSeq(), result.events().stream().map(Event::line).toList());
    }

    private static long positive(Long value, String name) {
        if (value == null || value <= 0) throw new IllegalArgumentException(name + " must be a positive integer");
        return value;
    }

    @ExceptionHandler(IllegalArgumentException.class)
    ProblemDetail badRequest(IllegalArgumentException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, e.getMessage());
    }
}
