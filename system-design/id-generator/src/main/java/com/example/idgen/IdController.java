package com.example.idgen;

import java.net.URI;
import java.util.Arrays;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/** POST /v1/ids:generate creates 1 to 1,000 IDs; GET /v1/ids/{id} decodes one. */
@RestController
public class IdController {
    private final IdGenerator generator;

    public IdController(IdGenerator generator) {
        this.generator = generator;
    }

    public record GenerateRequest(Integer count) {}

    /** IDs as strings: JavaScript numbers lose precision above 2^53. */
    public record GenerateResponse(List<String> ids) {}

    @PostMapping("/v1/ids:generate")
    public GenerateResponse generate(@RequestBody GenerateRequest request) {
        if (request.count() == null || request.count() < 1 || request.count() > 1000) {
            throw new IllegalArgumentException("count must be 1 to 1000");
        }
        return new GenerateResponse(Arrays.stream(generator.next(request.count())).mapToObj(Long::toString).toList());
    }

    @GetMapping("/v1/ids/{id}")
    public IdLayout.Decoded decode(@PathVariable long id) {
        return IdLayout.decode(id);
    }

    @ExceptionHandler(IllegalArgumentException.class)
    ProblemDetail badRequest(IllegalArgumentException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, e.getMessage());
    }

    /** 503 + Retry-After: 0 means "this node can't issue right now, ask another one". */
    @ExceptionHandler(ClockBehindException.class)
    ResponseEntity<ProblemDetail> clockBehind(ClockBehindException e) {
        return unavailable("clock-behind", e.getMessage());
    }

    @ExceptionHandler(LeaseLostException.class)
    ResponseEntity<ProblemDetail> noLease(LeaseLostException e) {
        return unavailable("no-lease", e.getMessage());
    }

    private static ResponseEntity<ProblemDetail> unavailable(String type, String detail) {
        ProblemDetail p = ProblemDetail.forStatusAndDetail(HttpStatus.SERVICE_UNAVAILABLE, detail);
        p.setType(URI.create(type));
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).header("Retry-After", "0").body(p);
    }
}
