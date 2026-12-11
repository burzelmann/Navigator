package com.example.nagivator.ui.components

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.nagivator.domain.model.RouteWeatherForecast
import com.example.nagivator.domain.model.RouteWeatherPoint
import com.example.nagivator.domain.model.WeatherHazardLevel
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Compact horizontal weather timeline displayed for long-distance CAR routes (>= 100 km)
 * in the smartphone route preview (RouteCard & RoutePlannerCard).
 */
@Composable
fun RouteWeatherStrip(
    forecast: RouteWeatherForecast?,
    isLoading: Boolean,
    modifier: Modifier = Modifier
) {
    if (!isLoading && forecast == null) return

    val timeFormat = remember { SimpleDateFormat("HH:mm", Locale.GERMANY) }

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
    ) {
        Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Wetter auf der Route",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurface
                )

                if (isLoading) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(14.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "Lade…",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                } else if (forecast?.hazardSummary != null) {
                    val isWarning = forecast.highestHazard == WeatherHazardLevel.WARNING
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = if (isWarning) {
                            MaterialTheme.colorScheme.errorContainer
                        } else {
                            MaterialTheme.colorScheme.tertiaryContainer
                        }
                    ) {
                        Text(
                            text = "${if (isWarning) "⚠️" else "ℹ️"} ${forecast.hazardSummary}",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (isWarning) {
                                MaterialTheme.colorScheme.onErrorContainer
                            } else {
                                MaterialTheme.colorScheme.onTertiaryContainer
                            },
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                        )
                    }
                }
            }

            if (forecast != null && forecast.points.isNotEmpty()) {
                Spacer(modifier = Modifier.height(8.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    forecast.points.forEach { pt ->
                        WeatherPointChip(point = pt, timeFormat = timeFormat)
                    }
                }
            }
        }
    }
}

@Composable
private fun WeatherPointChip(
    point: RouteWeatherPoint,
    timeFormat: SimpleDateFormat
) {
    val containerColor = when (point.hazardLevel) {
        WeatherHazardLevel.WARNING -> MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.7f)
        WeatherHazardLevel.ADVISORY -> MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.65f)
        WeatherHazardLevel.NONE -> MaterialTheme.colorScheme.surface
    }

    Surface(
        shape = RoundedCornerShape(12.dp),
        color = containerColor,
        tonalElevation = 1.dp
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                text = point.label,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = timeFormat.format(Date(point.etaMillis)),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(2.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                Text(
                    text = point.iconEmoji,
                    style = MaterialTheme.typography.bodyMedium
                )
                Text(
                    text = "${point.temperatureC.roundToInt()}°",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
            if (point.precipitationProbabilityPct >= 20 || point.windGustsKmh >= 45.0) {
                val sub = buildString {
                    if (point.precipitationProbabilityPct >= 20) {
                        append("💧${point.precipitationProbabilityPct}%")
                    }
                    if (point.windGustsKmh >= 45.0) {
                        if (isNotEmpty()) append(" ")
                        append("💨${point.windGustsKmh.roundToInt()}")
                    }
                }
                Text(
                    text = sub,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}
