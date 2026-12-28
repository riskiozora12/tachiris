package eu.kanade.presentation.reader

import android.content.Context
import android.os.BatteryManager
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.getSystemService
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * SY-specific file
 *
 * Small clock + battery pill shown while reading, so checking the time or
 * the battery does not mean leaving the reader. Refreshes twice a minute,
 * which is plenty for a minute-resolution clock and a battery percentage.
 */
@Composable
fun BatteryClockOverlay(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    var label by remember { mutableStateOf(batteryClockLabel(context)) }

    LaunchedEffect(Unit) {
        while (true) {
            delay(30_000L)
            label = batteryClockLabel(context)
        }
    }

    Box(
        modifier = modifier
            .background(Color.Black.copy(alpha = 0.45f), RoundedCornerShape(50))
            .padding(horizontal = 10.dp, vertical = 4.dp),
    ) {
        Text(
            text = label,
            color = Color(235, 235, 235),
            fontSize = MaterialTheme.typography.bodySmall.fontSize,
            fontWeight = FontWeight.Bold,
        )
    }
}

private fun batteryClockLabel(context: Context): String {
    val time = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date())
    val battery = context.getSystemService<BatteryManager>()
        ?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
    return if (battery != null && battery in 0..100) "$time  •  $battery%" else time
}
