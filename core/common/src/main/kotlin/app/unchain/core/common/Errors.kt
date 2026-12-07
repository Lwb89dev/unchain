package app.unchain.core.common

/**
 * Every failure the user can be told about. The UI maps each code to a translated sentence,
 * so no layer below it has to produce user-facing text.
 */
enum class ErrorCode(val retryable: Boolean) {
    NETWORK(true),
    TIMEOUT(true),
    INVALID_URL(false),
    UNSUPPORTED_URL(false),
    DRM_PROTECTED(false),
    ACCESS_RESTRICTED(false),
    EXTRACTOR_FAILED(false),
    NOT_FOUND(false),
    STORAGE_FULL(false),
    FILE_MISSING(false),
    PROCESSING_FAILED(false),
    NOT_LOGGED_IN(false),
    SIGNATURE_REJECTED(false),
    SIGNATURE_TIMEOUT(true),
    SIGNER_UNAVAILABLE(false),
    NO_SERVER(false),
    UNAUTHORIZED(false),
    FORBIDDEN(false),
    PAYMENT_REQUIRED(false),
    TOO_LARGE(false),
    MIME_UNSUPPORTED(false),
    QUOTA_EXCEEDED(false),
    RATE_LIMITED(true),
    HASH_MISMATCH(false),
    SERVER_UNAVAILABLE(true),
    SERVER_INCOMPATIBLE(false),
    PUBLISH_REJECTED(false),
    CANCELLED(false),
    /** The operation has to wait for something else to finish. */
    BUSY(false),
    UNKNOWN(false),
}

class UnchainException(
    val code: ErrorCode,
    /** Diagnostic detail. Shown under the translated message; must never contain secrets. */
    detail: String? = null,
    cause: Throwable? = null,
    val retryAfterSeconds: Long? = null,
) : Exception(detail?.let { Redactor.redact(it).take(MAX_DETAIL) } ?: code.name, cause) {
    private companion object {
        const val MAX_DETAIL = 600
    }
}

/** Wraps any throwable into the app's error vocabulary. */
fun Throwable.asUnchain(): UnchainException = when (this) {
    is UnchainException -> this
    is java.net.SocketTimeoutException -> UnchainException(ErrorCode.TIMEOUT, message, this)
    is java.net.UnknownHostException,
    is java.net.ConnectException,
    is javax.net.ssl.SSLException,
    -> UnchainException(ErrorCode.NETWORK, message, this)
    is java.io.IOException ->
        if (message?.contains("ENOSPC") == true || message?.contains("No space left") == true) {
            UnchainException(ErrorCode.STORAGE_FULL, message, this)
        } else {
            UnchainException(ErrorCode.NETWORK, message, this)
        }
    else -> UnchainException(ErrorCode.UNKNOWN, message ?: javaClass.simpleName, this)
}
