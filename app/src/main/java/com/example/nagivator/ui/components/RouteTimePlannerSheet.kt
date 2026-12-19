package com.example.nagivator.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.nagivator.domain.model.RouteTimeMode
import com.example.nagivator.domain.model.RouteTimePlan
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RouteTimePlannerSheet(
    currentPlan: RouteTimePlan,
    routeDurationSeconds: Double,
    onApplyPlan: (RouteTimePlan) -> Unit,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val nowMs = remember { System.currentTimeMillis() }

    val initialCal = remember(currentPlan) {
        Calendar.getInstance().apply {
            timeInMillis = currentPlan.targetEpochMillis ?: (nowMs + 30L * 60_000L)
            // Round to nearest 5 minutes for neat defaults
            val mod = get(Calendar.MINUTE) % 5
            if (mod != 0) add(Calendar.MINUTE, 5 - mod)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
    }

    val initialDayOffset = remember(initialCal) {
        val today = Calendar.getInstance().apply {
            timeInMillis = nowMs
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        val targetDay = (initialCal.clone() as Calendar).apply {
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        ((targetDay.timeInMillis - today.timeInMillis) / 86_400_000L).toInt().coerceIn(0, 2)
    }

    var selectedMode by remember { mutableStateOf(currentPlan.mode) }
    var dayOffset by remember { mutableIntStateOf(initialDayOffset) }
    var hour by remember { mutableIntStateOf(initialCal.get(Calendar.HOUR_OF_DAY)) }
    var minute by remember { mutableIntStateOf(initialCal.get(Calendar.MINUTE)) }

    val candidateEpochMillis = remember(dayOffset, hour, minute) {
        Calendar.getInstance().apply {
            timeInMillis = nowMs
            add(Calendar.DAY_OF_YEAR, dayOffset)
            set(Calendar.HOUR_OF_DAY, hour)
            set(Calendar.MINUTE, minute)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
    }

    val timeFormat = remember { SimpleDateFormat("HH:mm", Locale.GERMANY) }
    val dayTimeFormat = remember { SimpleDateFormat("EEE, HH:mm", Locale.GERMANY) }

    val applyOffsetMinutes: (Int) -> Unit = { addMins ->
        val cal = Calendar.getInstance().apply {
            timeInMillis = nowMs + addMins * 60_000L
            val mod = get(Calendar.MINUTE) % 5
            if (mod != 0) add(Calendar.MINUTE, 5 - mod)
        }
        val today = Calendar.getInstance().apply {
            timeInMillis = nowMs
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        val tDay = (cal.clone() as Calendar).apply {
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        dayOffset = ((tDay.timeInMillis - today.timeInMillis) / 86_400_000L).toInt().coerceIn(0, 2)
        hour = cal.get(Calendar.HOUR_OF_DAY)
        minute = cal.get(Calendar.MINUTE)
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Abfahrt & Ankunft planen",
                    style = MaterialTheme.typography.titleLarge
                )
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Default.Close, contentDescription = "Schließen")
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                RouteTimeMode.entries.forEachIndexed { idx, mode ->
                    SegmentedButton(
                        selected = selectedMode == mode,
                        onClick = { selectedMode = mode },
                        shape = SegmentedButtonDefaults.itemShape(idx, RouteTimeMode.entries.size)
                    ) {
                        Text(mode.label, maxLines = 1)
                    }
                }
            }

            if (selectedMode != RouteTimeMode.NOW) {
                Spacer(modifier = Modifier.height(16.dp))

                // Day selector
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    listOf(0 to "Heute", 1 to "Morgen", 2 to "+2 Tage").forEach { (offset, label) ->
                        FilterChip(
                            selected = dayOffset == offset,
                            onClick = { dayOffset = offset },
                            label = { Text(label) }
                        )
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))

                // Quick time presets
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    listOf(30 to "+30 Min.", 60 to "+1 Std.", 180 to "+3 Std.").forEach { (mins, label) ->
                        FilterChip(
                            selected = false,
                            onClick = { applyOffsetMinutes(mins) },
                            label = { Text(label) }
                        )
                    }
                }

                Spacer(modifier = Modifier.height(16.dp))

                // Hour & Minute steppers
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TimeStepperUnit(
                        label = "Std.",
                        value = "%02d".format(hour),
                        onIncrement = { hour = (hour + 1) % 24 },
                        onDecrement = { hour = (hour + 23) % 24 }
                    )
                    Text(
                        text = ":",
                        style = MaterialTheme.typography.headlineLarge,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 12.dp)
                    )
                    TimeStepperUnit(
                        label = "Min.",
                        value = "%02d".format(minute),
                        onIncrement = {
                            val next = minute + 5
                            if (next >= 60) {
                                minute = next % 60
                                hour = (hour + 1) % 24
                            } else {
                                minute = next
                            }
                        },
                        onDecrement = {
                            val next = minute - 5
                            if (next < 0) {
                                minute = next + 60
                                hour = (hour + 23) % 24
                            } else {
                                minute = next
                            }
                        }
                    )
                }

                Spacer(modifier = Modifier.height(16.dp))

                val durMs = (routeDurationSeconds * 1000.0).toLong().coerceAtLeast(0L)
                val (previewText, isWarning) = when (selectedMode) {
                    RouteTimeMode.DEPART_AT -> {
                        val etaText = if (dayOffset > 0) {
                            dayTimeFormat.format(Date(candidateEpochMillis + durMs))
                        } else {
                            timeFormat.format(Date(candidateEpochMillis + durMs))
                        }
                        "Abfahrt ${timeFormat.format(Date(candidateEpochMillis))} Uhr → Ankunft ca. $etaText Uhr" to (candidateEpochMillis < nowMs - 60_000L)
                    }
                    RouteTimeMode.ARRIVE_BY -> {
                        val latestDepartMs = candidateEpochMillis - durMs
                        val inPast = latestDepartMs < nowMs
                        val depText = if (dayOffset > 0) {
                            dayTimeFormat.format(Date(latestDepartMs))
                        } else {
                            timeFormat.format(Date(latestDepartMs))
                        }
                        if (inPast) {
                            "Zu knapp! Späteste Abfahrt war $depText Uhr" to true
                        } else {
                            "Spätestens losfahren: $depText Uhr → Ankunft ${timeFormat.format(Date(candidateEpochMillis))} Uhr" to false
                        }
                    }
                    RouteTimeMode.NOW -> "" to false
                }

                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = if (isWarning) {
                        MaterialTheme.colorScheme.errorContainer
                    } else {
                        MaterialTheme.colorScheme.primaryContainer
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = previewText,
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (isWarning) {
                            MaterialTheme.colorScheme.onErrorContainer
                        } else {
                            MaterialTheme.colorScheme.onPrimaryContainer
                        },
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.height(20.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                OutlinedButton(
                    onClick = onDismiss,
                    modifier = Modifier.weight(1f)
                ) {
                    Text("Abbrechen")
                }
                Button(
                    onClick = {
                        val plan = if (selectedMode == RouteTimeMode.NOW) {
                            RouteTimePlan()
                        } else {
                            RouteTimePlan(
                                mode = selectedMode,
                                targetEpochMillis = candidateEpochMillis
                            )
                        }
                        onApplyPlan(plan)
                    },
                    modifier = Modifier.weight(1f)
                ) {
                    Text("Übernehmen")
                }
            }
        }
    }
}

@Composable
private fun TimeStepperUnit(
    label: String,
    value: String,
    onIncrement: () -> Unit,
    onDecrement: () -> Unit
) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        IconButton(onClick = onIncrement) {
            Icon(Icons.Default.Add, contentDescription = "$label erhöhen")
        }
        Surface(
            shape = RoundedCornerShape(14.dp),
            color = MaterialTheme.colorScheme.surfaceVariant
        ) {
            Text(
                text = value,
                style = MaterialTheme.typography.headlineLarge,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(horizontal = 18.dp, vertical = 8.dp)
            )
        }
        Spacer(modifier = Modifier.width(4.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        IconButton(onClick = onDecrement) {
            Icon(Icons.Default.Remove, contentDescription = "$label verringern")
        }
    }
}
