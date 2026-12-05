package com.example.base.exception;

import org.springframework.http.ResponseEntity;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.util.HashMap;
import java.util.Map;
import java.util.stream.Collectors;

@RestControllerAdvice
public class GlobalExceptionHandler {

    @ExceptionHandler({org.springframework.dao.OptimisticLockingFailureException.class,
            org.springframework.dao.PessimisticLockingFailureException.class})
    public ResponseEntity<ErrorResponse> handleConcurrentChange(Exception ex) {
        return ResponseEntity.status(409).body(new ErrorResponse("DATA_CONFLICT",
                "Dữ liệu vừa được xử lý bởi người khác. Vui lòng tải lại và kiểm tra trước khi tiếp tục."));
    }

    @ExceptionHandler(org.springframework.dao.DataIntegrityViolationException.class)
    public ResponseEntity<ErrorResponse> handleDataConflict(Exception ex) {
        return ResponseEntity.status(409).body(new ErrorResponse("DATA_CONFLICT",
                "Không thể lưu do dữ liệu trùng hoặc không còn hợp lệ. Vui lòng tải lại và kiểm tra."));
    }

    @ExceptionHandler(org.springframework.security.access.AccessDeniedException.class)
    public ResponseEntity<ErrorResponse> handleAccessDenied(Exception ex) {
        return ResponseEntity.status(403).body(new ErrorResponse(ErrorCode.FORBIDDEN.getCode(), ErrorCode.FORBIDDEN.getDefaultMessage()));
    }

    @ExceptionHandler(org.springframework.web.multipart.MaxUploadSizeExceededException.class)
    public ResponseEntity<ErrorResponse> handleUploadTooLarge(Exception ex) {
        return ResponseEntity.status(413).body(new ErrorResponse("UPLOAD_413",
                "Tổng dung lượng ảnh tải lên vượt quá giới hạn cho phép (tối đa 5 MB/ảnh, tổng không quá 25 MB). Vui lòng chọn ảnh nhẹ hơn."));
    }

    @ExceptionHandler({org.springframework.web.method.annotation.MethodArgumentTypeMismatchException.class,
            org.springframework.http.converter.HttpMessageNotReadableException.class,
            org.springframework.web.multipart.support.MissingServletRequestPartException.class})
    public ResponseEntity<ErrorResponse> handleInvalidBody(Exception ex) {
        return ResponseEntity.badRequest().body(new ErrorResponse(ErrorCode.BAD_REQUEST.getCode(), "Dữ liệu gửi lên không hợp lệ hoặc thiếu phần data"));
    }

    // Request-level errors raised by Spring MVC itself: answer with the matching 4xx and a fixed message,
    // instead of falling into handleGenericException (HTTP 500 + raw framework message).
    @ExceptionHandler(org.springframework.web.bind.MissingServletRequestParameterException.class)
    public ResponseEntity<ErrorResponse> handleMissingParameter(Exception ex) {
        return ResponseEntity.badRequest().body(new ErrorResponse(ErrorCode.BAD_REQUEST.getCode(), "Thiếu tham số bắt buộc trong yêu cầu"));
    }

    @ExceptionHandler(org.springframework.web.HttpMediaTypeNotSupportedException.class)
    public ResponseEntity<ErrorResponse> handleUnsupportedMediaType(Exception ex) {
        return ResponseEntity.status(415).body(new ErrorResponse("ERR_415", "Định dạng dữ liệu gửi lên không được hỗ trợ"));
    }

    @ExceptionHandler(org.springframework.web.HttpRequestMethodNotSupportedException.class)
    public ResponseEntity<ErrorResponse> handleMethodNotAllowed(Exception ex) {
        return ResponseEntity.status(405).body(new ErrorResponse("ERR_405", "Phương thức không được hỗ trợ cho đường dẫn này"));
    }

    @ExceptionHandler(org.springframework.web.servlet.resource.NoResourceFoundException.class)
    public ResponseEntity<ErrorResponse> handleNoResource(Exception ex) {
        return ResponseEntity.status(404).body(new ErrorResponse("ERR_404", "Không tìm thấy đường dẫn yêu cầu"));
    }

    @ExceptionHandler(AppException.class)
    public ResponseEntity<ErrorResponse> handleAppException(AppException ex) {
        ErrorCode errorCode = ex.getErrorCode();
        ErrorResponse response = new ErrorResponse(errorCode.getCode(), ex.getMessage());
        return ResponseEntity.status(errorCode.getHttpStatus()).body(response);
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ErrorResponse> handleValidationException(MethodArgumentNotValidException ex) {
        Map<String, String> fieldErrors = new HashMap<>();
        for (FieldError fieldError : ex.getBindingResult().getFieldErrors()) {
            fieldErrors.put(fieldError.getField(), fieldError.getDefaultMessage());
        }
        String combinedMessage = ex.getBindingResult().getFieldErrors()
                .stream()
                .map(FieldError::getDefaultMessage)
                .collect(Collectors.joining("; "));
        ErrorResponse response = new ErrorResponse(
                ErrorCode.BAD_REQUEST.getCode(),
                combinedMessage.isBlank() ? ErrorCode.BAD_REQUEST.getDefaultMessage() : combinedMessage,
                fieldErrors
        );
        return ResponseEntity.status(ErrorCode.BAD_REQUEST.getHttpStatus()).body(response);
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ErrorResponse> handleGenericException(Exception ex) {
        ErrorResponse response = new ErrorResponse(
                ErrorCode.INTERNAL_SERVER_ERROR.getCode(),
                ex.getMessage() != null ? ex.getMessage() : ErrorCode.INTERNAL_SERVER_ERROR.getDefaultMessage()
        );
        return ResponseEntity.status(ErrorCode.INTERNAL_SERVER_ERROR.getHttpStatus()).body(response);
    }
}
