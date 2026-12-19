package com.example.nagivator.ui.map

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Place
import androidx.compose.material.icons.filled.RoundaboutRight
import androidx.compose.material.icons.filled.TurnLeft
import androidx.compose.material.icons.filled.TurnRight
import androidx.compose.material.icons.filled.TurnSharpLeft
import androidx.compose.material.icons.filled.TurnSharpRight
import androidx.compose.material.icons.filled.TurnSlightLeft
import androidx.compose.material.icons.filled.TurnSlightRight
import androidx.compose.material.icons.filled.UTurnLeft
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.nagivator.domain.model.RouteStep

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TurnByTurnSheet(
    steps: List<RouteStep>,
    currentStepIndex: Int,
    isNavigating: Boolean,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val listState = rememberLazyListState()

    val remainingDistances = remember(steps) {
        val arr = DoubleArray(steps.size)
        var acc = 0.0
        for (i in steps.lastIndex downTo 0) {
            acc += steps[i].distanceMeters.coerceAtLeast(0.0)
            arr[i] = acc
        }
        arr
    }

    LaunchedEffect(isNavigating, currentStepIndex, steps.size) {
        if (isNavigating && currentStepIndex in steps.indices) {
            listState.scrollToItem(currentStepIndex)
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .padding(bottom = 24.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Abbiegeliste (${steps.size} Schritte)",
                    style = MaterialTheme.typography.titleLarge
                )
                IconButton(onClick = onDismiss) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = "Schließen"
                    )
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                itemsIndexed(steps) { idx, step ->
                    val isCurrent = isNavigating && idx == currentStepIndex
                    val isPast = isNavigating && idx < currentStepIndex
                    val isArrive = step.maneuverType.equals("arrive", ignoreCase = true) ||
                        (idx == steps.lastIndex && idx > 0)
                    val rowBg = if (isCurrent) {
                        MaterialTheme.colorScheme.primaryContainer
                    } else {
                        MaterialTheme.colorScheme.surface
                    }
                    val iconTint = when {
                        isCurrent -> MaterialTheme.colorScheme.onPrimaryContainer
                        isArrive -> MaterialTheme.colorScheme.tertiary
                        else -> MaterialTheme.colorScheme.primary
                    }
                    val badgeLabel = step.roadRef.ifBlank { step.roadName }.trim()
                    val stepDistText = formatStepDistance(step.distanceMeters)
                    val remDistText = formatStepDistance(remainingDistances.getOrElse(idx) { 0.0 })

                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = rowBg,
                        modifier = Modifier
                            .fillMaxWidth()
                            .alpha(if (isPast) 0.45f else 1f)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = when {
                                    isArrive -> Icons.Default.Place
                                    step.maneuverType.contains("roundabout", ignoreCase = true) -> Icons.Default.RoundaboutRight
                                    else -> getManeuverIcon(step.maneuverModifier)
                                },
                                contentDescription = null,
                                tint = iconTint,
                                modifier = Modifier.size(26.dp)
                            )

                            Spacer(modifier = Modifier.width(12.dp))

                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = step.instruction.ifBlank { "Dem Weg folgen" },
                                    style = MaterialTheme.typography.bodyLarge,
                                    fontWeight = if (isCurrent) FontWeight.SemiBold else FontWeight.Normal,
                                    color = if (isCurrent) {
                                        MaterialTheme.colorScheme.onPrimaryContainer
                                    } else {
                                        MaterialTheme.colorScheme.onSurface
                                    }
                                )
                                if (badgeLabel.isNotBlank() || step.lanes.isNotEmpty()) {
                                    Spacer(modifier = Modifier.height(4.dp))
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        if (badgeLabel.isNotBlank()) {
                                            Surface(
                                                shape = RoundedCornerShape(6.dp),
                                                color = MaterialTheme.colorScheme.secondaryContainer
                                            ) {
                                                Text(
                                                    text = badgeLabel,
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                                )
                                            }
                                        }
                                        if (step.lanes.isNotEmpty()) {
                                            Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                                                step.lanes.take(5).forEach { lane ->
                                                    val ind = lane.indications.firstOrNull().orEmpty().lowercase()
                                                    val laneIcon = when {
                                                        ind.contains("slight left") || ind.contains("slight_left") -> Icons.Default.TurnSlightLeft
                                                        ind.contains("sharp left") || ind.contains("sharp_left") -> Icons.Default.TurnSharpLeft
                                                        ind.contains("left") -> Icons.Default.TurnLeft
                                                        ind.contains("slight right") || ind.contains("slight_right") -> Icons.Default.TurnSlightRight
                                                        ind.contains("sharp right") || ind.contains("sharp_right") -> Icons.Default.TurnSharpRight
                                                        ind.contains("right") -> Icons.Default.TurnRight
                                                        ind.contains("uturn") -> Icons.Default.UTurnLeft
                                                        else -> Icons.Default.ArrowUpward
                                                    }
                                                    Icon(
                                                        imageVector = laneIcon,
                                                        contentDescription = null,
                                                        tint = if (lane.isValid) {
                                                            MaterialTheme.colorScheme.primary
                                                        } else {
                                                            MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.35f)
                                                        },
                                                        modifier = Modifier.size(14.dp)
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }

                            Spacer(modifier = Modifier.width(8.dp))

                            Column(horizontalAlignment = Alignment.End) {
                                Text(
                                    text = stepDistText,
                                    style = MaterialTheme.typography.labelLarge,
                                    color = if (isCurrent) {
                                        MaterialTheme.colorScheme.onPrimaryContainer
                                    } else {
                                        MaterialTheme.colorScheme.onSurface
                                    }
                                )
                                Text(
                                    text = "Rest $remDistText",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }

                    if (!isCurrent && idx < steps.lastIndex) {
                        HorizontalDivider(
                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f),
                            modifier = Modifier.padding(start = 50.dp)
                        )
                    }
                }
            }
        }
    }
}

private fun formatStepDistance(meters: Double): String {
    return if (meters >= 1000.0) {
        "%.1f km".format(meters / 1000.0)
    } else {
        "${meters.toInt().coerceAtLeast(0)} m"
    }
}
