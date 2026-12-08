package cn.limpu.hita.ui.main.timetable

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime

@Composable
internal fun rememberTimetableDay(displayZone: ZoneId? = null, clock: Clock = Clock.systemUTC()): ZonedDateTime {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    fun readDay(): ZonedDateTime {
        val zone = displayZone ?: ZoneId.systemDefault()
        return clock.instant().atZone(zone).toLocalDate().atStartOfDay(zone)
    }
    var day by remember(displayZone, clock) { mutableStateOf(readDay()) }
    DisposableEffect(context, lifecycle, displayZone, clock) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) { day = readDay() }
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_DATE_CHANGED)
            // A shared timetable may use a zone whose midnight differs from the device's.
            if (displayZone != null) addAction(Intent.ACTION_TIME_TICK)
            addAction(Intent.ACTION_TIME_CHANGED)
            addAction(Intent.ACTION_TIMEZONE_CHANGED)
        }
        ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) day = readDay()
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            context.unregisterReceiver(receiver)
        }
    }
    return day
}

internal fun todayColumn(startDate: Long, day: ZonedDateTime): Int? {
    val first = Instant.ofEpochMilli(startDate).atZone(day.zone).toLocalDate()
    val offset = day.toLocalDate().toEpochDay() - first.toEpochDay()
    return if (offset in 0L..6L) offset.toInt() else null
}
