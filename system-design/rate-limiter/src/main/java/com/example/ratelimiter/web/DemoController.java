package com.example.ratelimiter.web;

import com.example.ratelimiter.rules.Descriptors;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Stand-ins for Cropwell's endpoints: the limiter in front of them is the point, not what they do. */
@RestController
@RequestMapping("/v1")
public class DemoController {

    @PostMapping("/renders")
    public ResponseEntity<?> render(HttpServletRequest request) {
        return withAccount(request, "rendered");
    }

    @PostMapping("/uploads")
    public ResponseEntity<?> upload(HttpServletRequest request) {
        return withAccount(request, "uploaded");
    }

    /** No API key needed; limited per client IP prefix, and strictly even when Redis is down. */
    @PostMapping("/sign-in")
    public Map<String, String> signIn() {
        return Map.of("result", "checked");
    }

    private static ResponseEntity<?> withAccount(HttpServletRequest request, String result) {
        Descriptors d = (Descriptors) request.getAttribute(RateLimitFilter.DESCRIPTORS);
        if (d.get("account") == null) {
            return ResponseEntity.of(ProblemDetail.forStatusAndDetail(HttpStatus.UNAUTHORIZED, "missing or unknown API key"))
                    .build();
        }
        return ResponseEntity.ok(Map.of("result", result, "account", d.get("account")));
    }
}
