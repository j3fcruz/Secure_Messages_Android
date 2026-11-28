package com.patronhubdevs.securemessages.core.common

/**
 * Explicit success/failure type for expected, user-triggerable failures.
 * Exceptions are reserved for programmer errors (violated invariants).
 */
sealed interface CoreResult<out T, out E> {
    data class Ok<out T>(val value: T) : CoreResult<T, Nothing>
    data class Err<out E>(val error: E) : CoreResult<Nothing, E>
}

val CoreResult<*, *>.isOk: Boolean
    get() = this is CoreResult.Ok

fun <T, E> CoreResult<T, E>.getOrNull(): T? = when (this) {
    is CoreResult.Ok -> this.value
    is CoreResult.Err -> null
}

fun <T, E> CoreResult<T, E>.errorOrNull(): E? = when (this) {
    is CoreResult.Ok -> null
    is CoreResult.Err -> this.error
}
