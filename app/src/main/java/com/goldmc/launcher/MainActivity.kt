file: /sec/root/mcp-agent/GoldMC-work/app/src/main/java/com/goldmc/launcher/MainActivity.kt
lines 1-206 of 206

package com.goldmc.launcher

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat

private val Gold = Color(0xFFFFD21F)
private val Background = Color(0xFF101010)
private val Panel = Color(0xFF1B1B1B)
private val Muted = Color(0xFFAAAAAA)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, true)
        window.navigationBarColor = android.graphics.Color.rgb(16, 16, 16)
        window.statusBarColor = android.graphics.Color.rgb(16, 16, 16)
        val capabilities = DeviceCapabilities.detect(this)
        val runtime = GoldMcRuntime(this)
        val directoryManager = GameDirectoryManager(this)
        setContent { GoldMcApp(capabilities, runtime.inspect(), directoryManager) }
    }
}

@Composable
private fun GoldMcApp(
    device: DeviceCapabilities,
    runtime: RuntimeStatus,
    directoryManager: GameDirectoryManager
) {
    var selectedTab by remember { mutableStateOf("Home") }
    var selectedVersion by remember { mutableStateOf<String?>(null) }
    var memory by remember { mutableFloatStateOf(device.recommendedMemoryMb().toFloat()) }
    var scanMessage by remember { mutableStateOf("Choose your existing Minecraft folder. GoldMC will not download or install game files.") }
    var importedVersions by remember { mutableStateOf(emptyList<GameDirectoryManager.ImportedVersion>()) }

    fun scan(uri: android.net.Uri, flags: Int) {
        try {
            directoryManager.saveSelectedTree(uri, flags)
            val result = directoryManager.scan(uri)
            importedVersions = result.versions
            scanMessage = result.message
            if (selectedVersion == null) selectedVersion = importedVersions.firstOrNull()?.id
        } catch (error: Exception) {
            scanMessage = "Folder permission failed: ${error.message ?: "unknown error"}"
        }
    }

    val folderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) scan(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
    }

    LaunchedEffect(Unit) {
        directoryManager.scanSavedDirectory()?.let {
            importedVersions = it.versions
            scanMessage = it.message
            selectedVersion = it.versions.firstOrNull()?.id
        }
    }

    MaterialTheme(colorScheme = MaterialTheme.colorScheme.copy(
        primary = Gold, secondary = Gold, background = Background, surface = Panel,
        onPrimary = Color.Black, onBackground = Color.White, onSurface = Color.White
    )) {
        Surface(modifier = Modifier.fillMaxSize(), color = Background) {
            Column(
                modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 18.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Gold", color = Gold, fontSize = 34.sp, fontWeight = FontWeight.Black)
                    Text("MC", color = Color(0xFFE7E7E7), fontSize = 34.sp, fontWeight = FontWeight.Black)
                    Spacer(Modifier.weight(1f))
                    Text("ALPHA 0.2", color = Gold, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                }
                Text("Minecraft Java on Android.", color = Muted, fontSize = 14.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("Home", "Versions", "Settings").forEach { tab ->
                        val active = selectedTab == tab
                        OutlinedButton(onClick = { selectedTab = tab }, colors = ButtonDefaults.outlinedButtonColors(
                            containerColor = if (active) Gold else Color.Transparent,
                            contentColor = if (active) Color.Black else Color.White
                        )) { Text(tab, fontWeight = FontWeight.Bold) }
                    }
                }
                when (selectedTab) {
                    "Versions" -> VersionsPanel(
                        selectedVersion, importedVersions, scanMessage,
                        onChooseFolder = { folderPicker.launch(directoryManager.savedTreeUri()) },
                        onSelect = { selectedVersion = it }
                    )
                    "Settings" -> SettingsPanel(device, memory.toInt(), { memory = it.toFloat() })
                    else -> HomePanel(device, runtime, selectedVersion, memory.toInt(), importedVersions.size) { selectedTab = "Versions" }
                }
                Text("GOLDMC • BUILT FROM ZERO", color = Color(0xFF666666), fontSize = 10.sp,
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
            }
        }
    }
}

@Composable
private fun HomePanel(device: DeviceCapabilities, runtime: RuntimeStatus, version: String?, memory: Int, importedCount: Int, onVersions: () -> Unit) {
    Card(colors = CardDefaults.cardColors(containerColor = Panel), shape = RoundedCornerShape(20.dp)) {
        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("YOUR MINECRAFT LIBRARY", color = Gold, fontSize = 12.sp, fontWeight = FontWeight.Bold)
            Text(version?.let { "Minecraft $it" } ?: "No game version selected", fontSize = 22.sp, fontWeight = FontWeight.Bold)
            Text("$importedCount imported version folder(s)", color = Muted)
            Button(onClick = onVersions, modifier = Modifier.fillMaxWidth(), colors = ButtonDefaults.buttonColors(containerColor = Gold, contentColor = Color.Black)) {
                Text("SELECT GAME FOLDER", fontWeight = FontWeight.Black)
            }
            Text("GoldMC uses files you already own. It does not download or install Minecraft game files.", color = Muted, fontSize = 12.sp)
        }
    }
    InfoCard("JAVA RUNTIME", runtime.engineName, runtime.detail)
    InfoCard("DEVICE", "Android ${device.androidVersion} • API ${device.sdkInt}",
        "${device.primaryAbi} • ${device.totalMemoryMb?.let { "${it} MB RAM" } ?: "RAM unknown"} • ${if (device.lowRamDevice) "Low-RAM device" else "Standard memory profile"}")
    InfoCard("MEMORY TARGET", "$memory MB", "Configurable target only. Runtime enforcement will be connected to the game process.")
    Text(device.compatibilitySummary(), color = Muted, fontSize = 12.sp)
}

@Composable
private fun VersionsPanel(
    selected: String?,
    versions: List<GameDirectoryManager.ImportedVersion>,
    message: String,
    onChooseFolder: () -> Unit,
    onSelect: (String) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("YOUR GAME FOLDERS", color = Gold, fontWeight = FontWeight.Black, fontSize = 13.sp)
        Text("Select the .minecraft folder, its versions folder, or one version folder. Existing files are read in place and never copied or installed.", color = Muted, fontSize = 13.sp)
        Button(onClick = onChooseFolder, modifier = Modifier.fillMaxWidth(), colors = ButtonDefaults.buttonColors(containerColor = Gold, contentColor = Color.Black)) {
            Text("CHOOSE EXISTING FOLDER", fontWeight = FontWeight.Black)
        }
        InfoCard("FOLDER SCAN", if (versions.isEmpty()) "No versions detected" else "${versions.size} version(s) found", message)
        versions.forEach { version ->
            Card(colors = CardDefaults.cardColors(containerColor = Panel), shape = RoundedCornerShape(14.dp)) {
                Row(Modifier.fillMaxWidth().padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Minecraft ${version.id}", fontWeight = FontWeight.SemiBold)
                        Text(if (version.clientJarUri != null) "Client JAR found" else "Client JAR not detected", color = Muted, fontSize = 11.sp)
                    }
                    if (selected == version.id) Text("SELECTED", color = Gold, fontSize = 10.sp)
                    else OutlinedButton(onClick = { onSelect(version.id) }) { Text("Select") }
                }
            }
        }
        if (versions.isEmpty()) Text("No example versions are shown: only folders found on your device appear here.", color = Muted, fontSize = 12.sp)
    }
}

@Composable
private fun SettingsPanel(device: DeviceCapabilities, memory: Int, onMemory: (Int) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("DEVICE & PERFORMANCE", color = Gold, fontWeight = FontWeight.Black)
        InfoCard("CPU ARCHITECTURES", device.supportedAbis.joinToString().ifBlank { "Unknown" },
            if (device.supported64Bit) "64-bit ABI available" else "No 64-bit ABI detected")
        InfoCard("ANDROID", "${device.androidVersion} (API ${device.sdkInt})", "Minimum supported Android version: 8.0 (API 26).")
        InfoCard("MEMORY TARGET", "$memory MB", "Choose a target. GoldMC will cap this against detected device memory when execution is implemented.")
        Slider(value = memory.toFloat(), onValueChange = { onMemory(it.toInt()) }, valueRange = 512f..4096f, steps = 13)
        Text("Touch controls, controller mappings, graphics backend and mod-loader integration are separate engine milestones; they are not represented as working yet.", color = Muted, fontSize = 12.sp)
    }
}

@Composable
private fun InfoCard(title: String, value: String, detail: String) {
    Card(colors = CardDefaults.cardColors(containerColor = Panel), shape = RoundedCornerShape(16.dp)) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Text(title, color = Gold, fontSize = 10.sp, fontWeight = FontWeight.Bold)
            Text(value, fontSize = 16.sp, fontWeight = FontWeight.Bold)
            Text(detail, color = Muted, fontSize = 12.sp)
        }
    }
}