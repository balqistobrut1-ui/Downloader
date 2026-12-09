package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.data.model.MediaFormat
import com.example.data.model.ThemeMode
import com.example.data.preferences.UserSettings
import kotlin.math.roundToInt

@Composable
fun SettingsScreen(
    settings: UserSettings,
    onUpdateDefaultFormat: (MediaFormat) -> Unit,
    onUpdatePreferHd: (Boolean) -> Unit,
    onUpdateMultiThread: (Boolean) -> Unit,
    onUpdateThreadCount: (Int) -> Unit,
    onUpdateAutoPaste: (Boolean) -> Unit,
    onUpdateCobaltUrl: (String) -> Unit,
    onUpdateThemeMode: (ThemeMode) -> Unit,
    modifier: Modifier = Modifier
) {
    var cobaltDraft by remember(settings.customCobaltUrl) {
        mutableStateOf(settings.customCobaltUrl)
    }

    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.TopCenter
    ) {
        LazyColumn(
            modifier = Modifier
                .widthIn(max = 680.dp)
                .fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            item {
                Text(
                    text = stringResource(R.string.settings_title),
                    style = MaterialTheme.typography.headlineSmall,
                    color = MaterialTheme.colorScheme.onBackground
                )
            }

            item {
                SettingsGroupCard(title = "Preferensi Format & Kualitas") {
                    Text(
                        text = "Format Default Unduh Cepat",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        MediaFormat.entries.forEach { format ->
                            FilterChip(
                                selected = settings.defaultFormat == format,
                                onClick = { onUpdateDefaultFormat(format) },
                                label = { Text(format.label) },
                                modifier = Modifier.testTag("setting_format_${format.name.lowercase()}")
                            )
                        }
                    }

                    SettingsSwitchRow(
                        title = "Prioritaskan HD Tanpa Watermark",
                        subtitle = "Otomatis memilih 1080p Full HD tanpa watermark saat tersedia.",
                        checked = settings.preferHdNoWatermark,
                        onCheckedChange = onUpdatePreferHd,
                        testTag = "switch_prefer_hd"
                    )

                    SettingsSwitchRow(
                        title = "Deteksi Papan Klip Otomatis",
                        subtitle = "Tawarkan tempel cepat saat membuka aplikasi dengan tautan di clipboard.",
                        checked = settings.autoPasteClipboard,
                        onCheckedChange = onUpdateAutoPaste,
                        testTag = "switch_auto_paste"
                    )
                }
            }

            item {
                SettingsGroupCard(title = "Akselerator Unduhan Cepat") {
                    SettingsSwitchRow(
                        title = "Unduhan Multi-Thread (HTTP Range)",
                        subtitle = "Memecah file besar menjadi beberapa aliran paralel agar lebih cepat.",
                        checked = settings.multiThreadFastDownload,
                        onCheckedChange = onUpdateMultiThread,
                        testTag = "switch_multi_thread"
                    )

                    if (settings.multiThreadFastDownload) {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    text = "Jumlah Koneksi Paralel",
                                    style = MaterialTheme.typography.bodyMedium
                                )
                                Text(
                                    text = "${settings.threadCount} Thread",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                            Slider(
                                value = settings.threadCount.toFloat(),
                                onValueChange = { onUpdateThreadCount(it.roundToInt()) },
                                valueRange = 2f..6f,
                                steps = 3,
                                modifier = Modifier.testTag("slider_thread_count")
                            )
                        }
                    }
                }
            }

            item {
                SettingsGroupCard(title = "Tampilan Studio") {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ThemeMode.entries.forEach { mode ->
                            FilterChip(
                                selected = settings.themeMode == mode,
                                onClick = { onUpdateThemeMode(mode) },
                                label = { Text(mode.label) },
                                modifier = Modifier.testTag("theme_${mode.name.lowercase()}")
                            )
                        }
                    }
                }
            }

            item {
                SettingsGroupCard(title = "Server Cobalt Eksternal (Opsional)") {
                    Text(
                        text = "TikTok, Instagram, X, Reddit, dan tautan MP4/MP3 langsung bekerja bawaan. Tambahkan URL API Cobalt pribadi jika ingin dukungan ekstra untuk YouTube & Facebook.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    OutlinedTextField(
                        value = cobaltDraft,
                        onValueChange = { cobaltDraft = it },
                        placeholder = { Text("https://api-cobalt-anda.example.com/") },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("cobalt_url_input")
                    )
                    Button(
                        onClick = { onUpdateCobaltUrl(cobaltDraft) },
                        shape = MaterialTheme.shapes.small,
                        modifier = Modifier
                            .align(Alignment.End)
                            .height(48.dp)
                            .testTag("save_cobalt_button")
                    ) {
                        Text("Simpan Server")
                    }
                }
            }

            item {
                Spacer(modifier = Modifier.height(16.dp))
            }
        }
    }
}

@Composable
private fun SettingsGroupCard(
    title: String,
    content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit
) {
    Card(
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.primary
            )
            content()
        }
    }
}

@Composable
private fun SettingsSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    testTag: String
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(end = 12.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            modifier = Modifier.testTag(testTag)
        )
    }
}
