package com.offlinequiz.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.produceState
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import java.time.Duration
import java.time.ZonedDateTime
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

/** Rebuild daily lists at local midnight, on resume after travel, or when the clock changes. */
@Composable
internal fun practiceDay(): Pair<Long, String> {
    val owner = LocalLifecycleOwner.current
    fun key(now: ZonedDateTime) = now.toLocalDate().toEpochDay() to now.zone.id
    return produceState(key(ZonedDateTime.now()), owner) {
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (isActive) {
                val now = ZonedDateTime.now()
                value = key(now)
                val midnight = now.toLocalDate().plusDays(1).atStartOfDay(now.zone)
                delay(Duration.between(now, midnight).toMillis().coerceIn(1000L, 300_000L))
            }
        }
    }.value
}
