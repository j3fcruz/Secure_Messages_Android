package com.patronhubdevs.securemessages.core

import com.patronhubdevs.securemessages.core.common.CoreResult

internal fun <T, E> CoreResult<T, E>.unwrap(): T = when (this) {
    is CoreResult.Ok -> this.value
    is CoreResult.Err -> throw AssertionError("expected Ok but was Err(${this.error})")
}

internal fun <T, E> CoreResult<T, E>.unwrapErr(): E = when (this) {
    is CoreResult.Ok -> throw AssertionError("expected Err but was Ok(${this.value})")
    is CoreResult.Err -> this.error
}
