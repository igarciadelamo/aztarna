package es.igarciadelamo.aztarna.core.network

/** What the API client returns: a value, or a reason the call did not produce one. */
sealed interface ApiResult<out T> {
    data class Success<T>(val value: T) : ApiResult<T>
    data class Failure(val error: ApiError) : ApiResult<Nothing>
}

/**
 * Every way a call can fail, named after what the caller has to do about it. Exceptions do not
 * escape the client: the repository decides between "show the cached forecast" and "show an error".
 */
sealed interface ApiError {
    /** `400 INVALID_COORDINATES`: a bug on our side, the rounded location was out of range. */
    data object InvalidCoordinates : ApiError

    /** `400 INVALID_VERSION_CODE`: the app sent something the gate cannot read. */
    data object InvalidVersionCode : ApiError

    /** Any other non-2xx answer, including `5xx` and rate limiting. */
    data class UnexpectedStatus(val status: Int) : ApiError

    /** The device could not reach the server: no network, DNS, timeout. Keep the cached forecast. */
    data class Offline(val cause: Throwable) : ApiError

    /** The server answered with something this app cannot read. */
    data class Unreadable(val cause: Throwable) : ApiError
}
