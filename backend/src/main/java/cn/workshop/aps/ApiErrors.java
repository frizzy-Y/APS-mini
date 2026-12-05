package cn.workshop.aps;

import java.util.List;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

@RestControllerAdvice
public class ApiErrors {
    public record ErrorBody(String message, List<String> issues) {}

    @ExceptionHandler(ApiFailure.class)
    ResponseEntity<ErrorBody> api(ApiFailure failure) {
        return ResponseEntity.status(failure.status).body(new ErrorBody(failure.getMessage(), failure.issues));
    }

    @ExceptionHandler({HttpMessageNotReadableException.class, MethodArgumentTypeMismatchException.class})
    ResponseEntity<ErrorBody> invalidRequest(Exception ignored) {
        return ResponseEntity.badRequest().body(new ErrorBody("字段名称、类型或日期格式有误，请核对输入。", List.of()));
    }
}
