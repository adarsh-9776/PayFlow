package com.payflow.payment.exception;

import com.payflow.payment.controller.PaymentController;
import com.payflow.payment.controller.RefundController;
import com.payflow.payment.controller.WalletController;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

@RestControllerAdvice(assignableTypes = {PaymentController.class, WalletController.class, RefundController.class})
public class ApiExceptionHandler {

    public record ApiError(int status, String message) {
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    ResponseEntity<ApiError> invalidFields(MethodArgumentNotValidException exception) {
        var field = exception.getBindingResult().getFieldError();
        String message = field == null ? "Invalid request." : field.getField() + " " + field.getDefaultMessage();
        return error(HttpStatus.BAD_REQUEST, message);
    }

    @ExceptionHandler(InvalidWalletException.class)
    ResponseEntity<ApiError> invalidWallet(InvalidWalletException exception) {
        return error(HttpStatus.BAD_REQUEST, exception.getMessage());
    }

    @ExceptionHandler(WalletNotFoundException.class)
    ResponseEntity<ApiError> walletNotFound(WalletNotFoundException exception) {
        return error(HttpStatus.NOT_FOUND, exception.getMessage());
    }

    @ExceptionHandler(WalletConflictException.class)
    ResponseEntity<ApiError> walletConflict(WalletConflictException exception) {
        return error(HttpStatus.CONFLICT, exception.getMessage());
    }

    @ExceptionHandler(InvalidPaymentException.class)
    ResponseEntity<ApiError> invalidPayment(InvalidPaymentException exception) {
        return error(HttpStatus.BAD_REQUEST, exception.getMessage());
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    ResponseEntity<ApiError> invalidBody() {
        return error(HttpStatus.BAD_REQUEST, "Provide a valid JSON request body.");
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    ResponseEntity<ApiError> invalidId() {
        return error(HttpStatus.BAD_REQUEST, "Invalid resource ID or query parameter.");
    }

    @ExceptionHandler({PaymentNotFoundException.class, RefundNotFoundException.class})
    ResponseEntity<ApiError> notFound(RuntimeException exception) {
        return error(HttpStatus.NOT_FOUND, exception.getMessage());
    }

    @ExceptionHandler({IdempotencyConflictException.class, RefundConflictException.class})
    ResponseEntity<ApiError> conflict(RuntimeException exception) {
        return error(HttpStatus.CONFLICT, exception.getMessage());
    }

    @ExceptionHandler(InvalidPaymentStateException.class)
    ResponseEntity<ApiError> invalidState(InvalidPaymentStateException exception) {
        return error(HttpStatus.CONFLICT, exception.getMessage());
    }

    @ExceptionHandler(HttpMediaTypeNotSupportedException.class)
    ResponseEntity<ApiError> unsupportedMediaType() {
        return error(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "Use application/json for this request.");
    }

    @ExceptionHandler(Exception.class)
    ResponseEntity<ApiError> unexpectedError() {
        return error(HttpStatus.INTERNAL_SERVER_ERROR, "The request could not be completed.");
    }

    private ResponseEntity<ApiError> error(HttpStatus status, String message) {
        return ResponseEntity.status(status).body(new ApiError(status.value(), message));
    }
}
