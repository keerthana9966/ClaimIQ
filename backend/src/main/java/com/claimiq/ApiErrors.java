package com.claimiq;

import java.time.format.DateTimeParseException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MaxUploadSizeExceededException;

@RestControllerAdvice
class ApiErrors {
    @ExceptionHandler(DateTimeParseException.class)
    ProblemDetail date() { return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST,"Enter a valid ISO date."); }

    @ExceptionHandler(MaxUploadSizeExceededException.class)
    ProblemDetail size() { return ProblemDetail.forStatusAndDetail(HttpStatus.PAYLOAD_TOO_LARGE,"Evidence exceeds 8 MiB."); }
}
