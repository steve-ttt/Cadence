package tech.thorley.cadence.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import tech.thorley.cadence.BuildConfig
import tech.thorley.cadence.data.AppSettings
import tech.thorley.cadence.tts.OnDeviceKokoroTtsProvider
import tech.thorley.cadence.tts.TtsProviderRegistry
import tech.thorley.cadence.ui.theme.OkGreen
import tech.thorley.cadence.ui.theme.OkGreenContainer
import tech.thorley.cadence.ui.theme.WarnContainer

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
    settings: AppSettings,
    registry: TtsProviderRegistry,
    cachedAudioBytes: Long,
    isPreviewLoading: Boolean,
    isPreviewPlaying: Boolean,
    isLanLoading: Boolean,
    isKokoroModelReady: Boolean,
    isKokoroDownloading: Boolean,
    kokoroDownloadProgress: Int?,
    onSelectProvider: (String) -> Unit,
    onSelectModel: (String) -> Unit,
    onSelectVoice: (String) -> Unit,
    onPreviewVoice: (String, String, String) -> Unit,
    onSaveApiKey: (String) -> Unit,
    onSaveLanConfig: (String, String?, String) -> Unit,
    onRefreshLanVoices: (String, String?, String?) -> Unit,
    onDownloadKokoroModel: () -> Unit,
    onDeleteKokoroModel: () -> Unit,
    onToggleBatchDefault: (Boolean) -> Unit,
    onClearAudio: () -> Unit
) {
    var apiKeyInput by remember { mutableStateOf("") }
    var lanBaseUrlInput by remember(settings.lanBaseUrl) { mutableStateOf(settings.lanBaseUrl) }
    var lanModelInput by remember(settings.lanModelId) { mutableStateOf(settings.lanModelId) }
    var lanTokenInput by remember { mutableStateOf("") }
    val descriptors = registry.descriptors()
    val activeProvider = registry.get(settings.providerId)
    val isLan = settings.providerId == tech.thorley.cadence.tts.OpenAiCompatibleLanTtsProvider.ID
    val isOnDevice = settings.providerId == OnDeviceKokoroTtsProvider.ID

    LazyColumn(
        modifier = Modifier.fillMaxSize().testTag("settings_list"),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Text(
                text = "Settings",
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.SemiBold
            )
        }

        item {
            Text("TTS Provider", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
        }

        // Active providers
        for (desc in descriptors.filter { !it.comingSoon }) {
            item(key = desc.id) {
                val selected = settings.providerId == desc.id
                Card(
                    onClick = { onSelectProvider(desc.id) },
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = if (selected) MaterialTheme.colorScheme.surfaceContainerLow else MaterialTheme.colorScheme.surfaceContainerLowest
                    ),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(14.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(selected = selected, onClick = { onSelectProvider(desc.id) })
                            Spacer(Modifier.width(6.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(desc.displayName, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Medium)
                                Text(desc.subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }

                        if (selected && activeProvider != null) {
                            Spacer(Modifier.height(10.dp))
                            if (isLan) {
                                OutlinedTextField(
                                    value = lanBaseUrlInput,
                                    onValueChange = { lanBaseUrlInput = it },
                                    label = { Text("LAN base URL (e.g. http://192.168.1.20:8880/v1)") },
                                    singleLine = false,
                                    maxLines = 2,
                                    modifier = Modifier.fillMaxWidth()
                                )
                                Spacer(Modifier.height(6.dp))
                                OutlinedTextField(
                                    value = lanModelInput,
                                    onValueChange = { lanModelInput = it.replace("\n", "").replace("\r", "") },
                                    label = { Text("Model id (exact id from /v1/models)") },
                                    singleLine = false,
                                    maxLines = 3,
                                    modifier = Modifier.fillMaxWidth()
                                )
                                Spacer(Modifier.height(6.dp))
                                OutlinedTextField(
                                    value = lanTokenInput,
                                    onValueChange = { lanTokenInput = it },
                                    label = {
                                        Text(
                                            if (settings.hasLanToken) "Replace bearer token (optional)"
                                            else "Bearer token (optional)"
                                        )
                                    },
                                    visualTransformation = PasswordVisualTransformation(),
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth()
                                )
                                Spacer(Modifier.height(6.dp))
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                                    Button(
                                        onClick = {
                                            onSaveLanConfig(lanBaseUrlInput, lanTokenInput.takeIf { it.isNotBlank() }, lanModelInput)
                                            lanTokenInput = ""
                                        },
                                        modifier = Modifier.weight(1f)
                                    ) { Text("Save LAN settings") }
                                    OutlinedButton(
                                        onClick = {
                                            onRefreshLanVoices(
                                                lanBaseUrlInput,
                                                lanTokenInput.takeIf { it.isNotBlank() },
                                                lanModelInput
                                            )
                                            lanTokenInput = ""
                                        },
                                        enabled = !isLanLoading,
                                        modifier = Modifier.weight(1f)
                                    ) { Text(if (isLanLoading) "Fetching..." else "Test & fetch voices") }
                                }
                                Spacer(Modifier.height(6.dp))
                                Text(
                                    text = when {
                                        !settings.isSecureStorageAvailable && settings.hasLanToken ->
                                            "Secure Keystore unavailable; saved token cannot be read"
                                        settings.hasLanToken -> "Bearer token stored in EncryptedSharedPreferences"
                                        else -> "No bearer token saved (optional)"
                                    },
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            } else if (isOnDevice) {
                                Text("On-device model", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                Spacer(Modifier.height(4.dp))
                                Text(
                                    text = activeProvider.models.firstOrNull()?.displayName ?: "Kokoro-82M int8 (multi-lang v1.0)",
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Medium
                                )
                                Spacer(Modifier.height(4.dp))
                                Text(
                                    text = if (isKokoroModelReady) {
                                        "Installed — synthesis runs fully offline on this device."
                                    } else {
                                        "Not installed. Download once (~132 MB). After that, synthesis works with no network or cloud API calls."
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                if (isKokoroDownloading) {
                                    Spacer(Modifier.height(8.dp))
                                    val pct = kokoroDownloadProgress
                                    if (pct != null && pct in 0..99) {
                                        LinearProgressIndicator(
                                            progress = { pct / 100f },
                                            modifier = Modifier.fillMaxWidth()
                                        )
                                        Spacer(Modifier.height(4.dp))
                                        Text(
                                            text = "Downloading model... $pct%",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    } else {
                                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                                        Spacer(Modifier.height(4.dp))
                                        Text(
                                            text = "Verifying and extracting model files...",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                                Spacer(Modifier.height(8.dp))
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                                    Button(
                                        onClick = onDownloadKokoroModel,
                                        enabled = !isKokoroDownloading && !isKokoroModelReady,
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        Text(
                                            when {
                                                isKokoroDownloading -> "Downloading..."
                                                isKokoroModelReady -> "Model installed"
                                                else -> "Download Kokoro-82M"
                                            }
                                        )
                                    }
                                    if (isKokoroModelReady && !isKokoroDownloading) {
                                        OutlinedButton(onClick = onDeleteKokoroModel) {
                                            Text("Delete")
                                        }
                                    }
                                }
                            } else if (activeProvider.models.isNotEmpty()) {
                                // Models
                                Text("Model", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                Spacer(Modifier.height(4.dp))
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    for (m in activeProvider.models) {
                                        FilterChip(
                                            selected = settings.modelId == m.id,
                                            onClick = { onSelectModel(m.id) },
                                            label = { Text(m.displayName) }
                                        )
                                    }
                                }
                            }

                            // Voices + Preview voice button right next to voice selector
                            if (activeProvider.voices.isNotEmpty()) {
                                Spacer(Modifier.height(10.dp))
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Column {
                                        Text("Voice", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        if (isLan) {
                                            val voiceCount = settings.lanVoices.size
                                            Text(
                                                text = if (voiceCount > 0) "$voiceCount voices from server"
                                                else "Showing defaults — fetch voices from your server",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        } else if (isOnDevice) {
                                            Text(
                                                text = activeProvider.voices.size.toString() + " offline voices (multi-lang v1.0)",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                    }
                                    OutlinedButton(
                                        onClick = { onPreviewVoice(desc.id, settings.modelId, settings.voiceId) },
                                        enabled = !isPreviewLoading,
                                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                                    ) {
                                        Icon(Icons.AutoMirrored.Filled.VolumeUp, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(Modifier.width(6.dp))
                                        Text(
                                            when {
                                                isPreviewLoading -> "Synthesizing..."
                                                isPreviewPlaying -> "Playing..."
                                                else -> "Preview voice"
                                            }
                                        )
                                    }
                                }
                                Spacer(Modifier.height(4.dp))
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    for (v in activeProvider.voices) {
                                        FilterChip(
                                            selected = settings.voiceId == v.id,
                                            onClick = { onSelectVoice(v.id) },
                                            label = {
                                                Text(
                                                    if (isLan && v.tone.isNotBlank()) v.displayName + " (" + v.tone + ")"
                                                    else v.displayName,
                                                    maxLines = 1
                                                )
                                            }
                                        )
                                    }
                                }
                            }

                            // API key input for Gemini
                            if (desc.requiresApiKey) {
                                Spacer(Modifier.height(12.dp))
                                OutlinedTextField(
                                    value = apiKeyInput,
                                    onValueChange = { apiKeyInput = it },
                                    label = { Text(if (settings.hasApiKey) "Replace Google AI Studio API Key" else "Google AI Studio API Key") },
                                    visualTransformation = PasswordVisualTransformation(),
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth()
                                )
                                Spacer(Modifier.height(6.dp))
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                                        Icon(
                                            imageVector = if (settings.hasApiKey) Icons.Default.CheckCircle else Icons.Default.Lock,
                                            contentDescription = null,
                                            tint = if (settings.hasApiKey) OkGreen else MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.size(16.dp)
                                        )
                                        Spacer(Modifier.width(6.dp))
                                        Text(
                                            text = when {
                                                !settings.isSecureStorageAvailable -> "Secure Keystore unavailable (cannot store key)"
                                                settings.hasApiKey -> "Key saved in EncryptedSharedPreferences"
                                                else -> "Stored in Android EncryptedSharedPreferences"
                                            },
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    Button(onClick = {
                                        onSaveApiKey(apiKeyInput)
                                        apiKeyInput = ""
                                    }) {
                                        Text("Save")
                                    }
                                }

                                Spacer(Modifier.height(8.dp))
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text("Default to Batch / Flex (0.5×)", style = MaterialTheme.typography.bodyMedium)
                                    Switch(checked = settings.batchDefault, onCheckedChange = onToggleBatchDefault)
                                }
                            }
                        }
                    }
                }
            }
        }

        // Phase 2 Coming Soon slots
        item {
            Spacer(Modifier.height(4.dp))
            Text("Phase 2 Providers", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
        }

        for (desc in descriptors.filter { it.comingSoon }) {
            item(key = desc.id) {
                Card(
                    shape = RoundedCornerShape(14.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow.copy(alpha = 0.65f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(desc.displayName, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
                            Text(desc.subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Spacer(Modifier.width(8.dp))
                        Surface(color = WarnContainer, shape = RoundedCornerShape(8.dp)) {
                            Text(
                                text = "Coming soon",
                                style = MaterialTheme.typography.labelSmall,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                            )
                        }
                    }
                }
            }
        }

        // Storage section
        item {
            Spacer(Modifier.height(4.dp))
            Text("Output & Storage", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(6.dp))
            Card(
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Rendered audio cache", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                        val mb = cachedAudioBytes / (1024.0 * 1024.0)
                        Text(
                            text = "%.1f MB on device (chapter/book M4B; M4B exports are unaffected)".format(mb),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    OutlinedButton(onClick = onClearAudio) {
                        Icon(Icons.Default.Delete, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Clear")
                    }
                }
            }
        }

        // About section
        item {
            Spacer(Modifier.height(4.dp))
            Text("About", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(6.dp))
            Card(
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(14.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "Cadence",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = "Version " + BuildConfig.VERSION_NAME + " (" + BuildConfig.VERSION_CODE + ")",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = "On-device ebook-to-audiobook converter and player. Import EPUB, HTML, or TXT books, render speech with Gemini, a self-hosted LAN TTS server, or the on-device Kokoro-82M engine, and export chaptered M4B audiobooks.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = "Your library and playback progress stay on this device. API keys and LAN tokens are stored using Android Keystore-backed EncryptedSharedPreferences.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}
