package toasty.core

sealed class ToastyException(message: String, cause: Throwable? = null) : RuntimeException(message, cause)

class InvalidSchema(message: String) : ToastyException(message)
class InvalidStatement(message: String) : ToastyException(message)
class UnsupportedFeature(feature: String) : ToastyException("Unsupported feature: $feature")
class InvalidResult(message: String) : ToastyException(message)
class ConnectionClosed : ToastyException("Connection is closed")
class InvalidTransaction(message: String) : ToastyException(message)
class ConstraintViolation(cause: Throwable) : ToastyException("Database constraint violated", cause)
class ConnectionLost(cause: Throwable) : ToastyException("Database connection lost", cause)
/** Driver/server statement cancellation, including timeouts; distinct from coroutine cancellation. */
class StatementCancelled(cause: Throwable) : ToastyException("Database statement was cancelled", cause)
class BackendFailure(cause: Throwable) : ToastyException("Database operation failed", cause)
