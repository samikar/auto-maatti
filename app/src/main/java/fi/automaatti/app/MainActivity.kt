package fi.automaatti.app

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import fi.automaatti.app.location.PhoneLocationSource
import fi.automaatti.app.media.MediaSessionSource
import fi.automaatti.app.model.limitLabel
import fi.automaatti.app.model.secondaryCard
import fi.automaatti.app.model.speedLabel
import fi.automaatti.app.settings.AppLanguage
import fi.automaatti.app.settings.AppSettings

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val repository = (application as AutoMaattiApplication).driveRepository
        setContent { MaterialTheme { AppScreen(repository) } }
    }
}

@Composable
private fun MainActivity.AppScreen(repository: fi.automaatti.app.data.DriveRepository) {
    var locationGranted by remember {
        mutableStateOf(checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED)
    }
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { locationGranted = it[Manifest.permission.ACCESS_FINE_LOCATION] == true }
    val state by repository.state.collectAsStateWithLifecycle()
    val prefs = remember { getSharedPreferences("settings", android.content.Context.MODE_PRIVATE) }
    val appSettings = remember { AppSettings(this) }
    var notificationsEnabled by remember { mutableStateOf(prefs.getBoolean("notifications", false)) }
    var weatherEnabled by remember { mutableStateOf(prefs.getBoolean("weather", true)) }
    var newsEnabled by remember { mutableStateOf(prefs.getBoolean("news", true)) }
    var camerasEnabled by remember { mutableStateOf(prefs.getBoolean("cameras", true)) }
    var language by remember { mutableStateOf(appSettings.language) }
    var briefingServerUrl by remember { mutableStateOf(appSettings.briefingServerUrl) }
    var briefingAccessToken by remember { mutableStateOf(appSettings.briefingAccessToken) }

    DisposableEffect(locationGranted) {
        if (!locationGranted) return@DisposableEffect onDispose { }
        val location = PhoneLocationSource(this@AppScreen, repository).also { it.start() }
        val media = MediaSessionSource(this@AppScreen, repository).also { it.start() }
        onDispose { location.stop(); media.stop() }
    }

    Scaffold { padding ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .imePadding()
                .padding(horizontal = 20.dp, vertical = 20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text("Auto Maatti", style = MaterialTheme.typography.headlineLarge)
            Text("Private Android Auto driving dashboard")
            if (!locationGranted) {
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Precise location is required for speed and road matching.")
                        Button(onClick = {
                            permissionLauncher.launch(arrayOf(Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION))
                        }) { Text("Grant location") }
                    }
                }
            }
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Live preview", style = MaterialTheme.typography.titleMedium)
                    Text("Speed: ${state.speedLabel(System.currentTimeMillis())}")
                    Text("Limit: ${state.limitLabel()}")
                    val card = state.secondaryCard()
                    Text("${card.first}: ${card.second}")
                }
            }
            SettingRow("Show notification senders", notificationsEnabled) {
                notificationsEnabled = it
                prefs.edit().putBoolean("notifications", it).apply()
                if (it) startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
            }
            SettingRow("Weather forecast", weatherEnabled) {
                weatherEnabled = it; prefs.edit().putBoolean("weather", it).apply()
            }
            SettingRow("Yle headlines", newsEnabled) {
                newsEnabled = it; prefs.edit().putBoolean("news", it).apply()
            }
            SettingRow("Experimental speed cameras", camerasEnabled) {
                camerasEnabled = it; prefs.edit().putBoolean("cameras", it).apply()
            }
            Text("Spoken language", style = MaterialTheme.typography.titleMedium)
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                AppLanguage.entries.forEachIndexed { index, option ->
                    SegmentedButton(
                        selected = language == option,
                        onClick = { language = option; appSettings.language = option },
                        shape = SegmentedButtonDefaults.itemShape(index, AppLanguage.entries.size),
                    ) {
                        Text(when (option) {
                            AppLanguage.AUTOMATIC -> "Auto"
                            AppLanguage.FINNISH -> "Suomi"
                            AppLanguage.ENGLISH -> "English"
                        })
                    }
                }
            }
            Text("AI spoken briefings", style = MaterialTheme.typography.titleMedium)
            OutlinedTextField(
                value = briefingServerUrl,
                onValueChange = { briefingServerUrl = it; appSettings.briefingServerUrl = it },
                label = { Text("Backend URL") },
                placeholder = { Text("https://your-worker.example.workers.dev") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = briefingAccessToken,
                onValueChange = { briefingAccessToken = it; appSettings.briefingAccessToken = it },
                label = { Text("Backend access token") },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                modifier = Modifier.fillMaxWidth(),
            )
            Text(
                if (appSettings.aiBriefingsConfigured) "Natural AI speech enabled; Android speech remains the fallback."
                else "Add your private backend URL and access token to enable natural speech.",
                style = MaterialTheme.typography.bodySmall,
            )
            Text(
                "Notification bodies are never stored. Media metadata access uses the same system permission.",
                style = MaterialTheme.typography.bodySmall,
            )
            Text(
                "Road speed limits, cameras, weather and news require their external providers and are currently shown as unavailable.",
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}

@Composable
private fun SettingRow(label: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, Modifier.weight(1f))
        Switch(checked, onCheckedChange)
    }
}
