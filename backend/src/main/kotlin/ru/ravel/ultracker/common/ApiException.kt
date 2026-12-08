package ru.ravel.ultracker.common

import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.MethodArgumentNotValidException
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.RestControllerAdvice
import java.time.Instant

open class ApiException(
    val status: HttpStatus,
    val code: String,
    override val message: String
) : RuntimeException(message)

class NotFoundException(message: String = "Resource not found") :
    ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND", message)

class ForbiddenException(message: String = "Access denied") :
    ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN", message)

class ConflictException(message: String) :
    ApiException(HttpStatus.CONFLICT, "CONFLICT", message)

class BadRequestException(message: String) :
    ApiException(HttpStatus.BAD_REQUEST, "BAD_REQUEST", message)

data class ApiErrorResponse(
    val code: String,
    val message: String,
    val timestamp: Instant = Instant.now(),
    val fieldErrors: Map<String, String> = emptyMap()
)

@RestControllerAdvice
class ApiExceptionHandler {

    @ExceptionHandler(ApiException::class)
    fun handleApiException(ex: ApiException): ResponseEntity<ApiErrorResponse> =
        ResponseEntity.status(ex.status).body(
            ApiErrorResponse(
                code = ex.code,
                message = ex.message
            )
        )

    @ExceptionHandler(MethodArgumentNotValidException::class)
    fun handleValidation(ex: MethodArgumentNotValidException): ResponseEntity<ApiErrorResponse> {
        val fields = ex.bindingResult.fieldErrors.associate { it.field to (it.defaultMessage ?: "Invalid value") }
        return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(
            ApiErrorResponse(
                code = "VALIDATION_ERROR",
                message = "Request validation failed",
                fieldErrors = fields
            )
        )
    }
}
