package at.example.einkauf.widget

import android.content.Context
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import android.content.Intent
import android.net.Uri
import androidx.compose.ui.unit.dp
import androidx.glance.Button
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.GlanceTheme
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.appwidget.provideContent
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Column
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.padding
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import at.example.einkauf.MainActivity
import at.example.einkauf.R
import at.example.einkauf.data.db.EinkaufDatabase
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent

@EntryPoint
@InstallIn(SingletonComponent::class)
interface WidgetEntryPoint {
    fun database(): EinkaufDatabase
}

/** Home-screen widget: open items + scan button (deep link piepliste://scan, SPEC §7 Schnellstart). */
class OpenItemsWidget : GlanceAppWidget() {
    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val dao = EntryPointAccessors.fromApplication(context, WidgetEntryPoint::class.java).database().cachedItems()
        val initial = dao.openCountNow()
        // Collected inside the composition: updateAll() during a running Glance session only recomposes.
        val counts = dao.openCount()
        val scanText = context.getString(R.string.widget_scan)
        val scanIntent = Intent(Intent.ACTION_VIEW, Uri.parse("piepliste://scan"), context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        provideContent {
            val count by counts.collectAsState(initial = initial)
            val openText = context.getString(R.string.widget_open_items, count)
            GlanceTheme {
                Column(
                    modifier = GlanceModifier.fillMaxSize().background(GlanceTheme.colors.widgetBackground).padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(openText, style = TextStyle(fontWeight = FontWeight.Bold, color = GlanceTheme.colors.onSurface))
                    Button(text = scanText, onClick = actionStartActivity(scanIntent))
                }
            }
        }
    }
}

class OpenItemsWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = OpenItemsWidget()
}
