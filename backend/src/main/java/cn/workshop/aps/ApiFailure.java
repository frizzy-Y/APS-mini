package cn.workshop.aps;

import java.util.List;
import org.springframework.http.HttpStatus;

final class ApiFailure extends RuntimeException {
    final HttpStatus status;
    final List<String> issues;

    ApiFailure(HttpStatus status, String message) { this(status, message, List.of()); }

    ApiFailure(HttpStatus status, String message, List<String> issues) {
        super(message);
        this.status = status;
        this.issues = List.copyOf(issues);
    }
}
