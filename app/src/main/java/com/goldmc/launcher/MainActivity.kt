package com.goldmc.launcher

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Android
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val Gold = Color(0xFFFFD21F)
private val Background = Color(0xFF101010)
private val Panel = Color(0xFF1B1B1B)
private val Muted = Color(0xFFAAAAAA)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val capabilities = DeviceCapabilities.detect(this)
        val runtime = GoldMcRuntime(this)
        setContent { GoldMcApp(capabilities, runtime.inspect()) }
    }
}

@Composable
private fun GoldMcApp(device: DeviceCapabilities, runtime: RuntimeStatus) {
    var selectedTab by remember { mutableStateOf("Home") }
    var selectedVersion by remember { mutableStateOf("1.21.4") }
    var memory by remember { mutableStateOf(device.recommendedMemoryMb()) }

    MaterialTheme(colorScheme = MaterialTheme.colorScheme.copy(
        primary = Gold, secondary = Gold, background = Background, surface = Panel,
        onPrimary = Color.Black, onBackground = Color.White, onSurface = Color.White
    )) {
        Surface(modifier = Modifier.fillMaxSize(), color = Background) {
            Column(
                modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Gold", color = Gold, fontSize = 34.sp, fontWeight = FontWeight.Black)
                    Text("MC", color = Color(0xFFE7E7E7), fontSize = 34.sp, fontWeight = FontWeight.Black)
                    Spacer(Modifier.weight(1f))
                    Text("ALPHA 0.1", color = Gold, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                }
                Text("Minecraft Java on Android.", color = Muted, fontSize = 14.sp)

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("Home", "Versions", "Settings").forEach { tab ->
                        val active = selectedTab == tab
                        OutlinedButton(
                            onClick = { selectedTab = tab },
                            colors = ButtonDefaults.outlinedButtonColors(
                                containerColor = if (active) Gold else Color.Transparent,
                                contentColor = if (active) Color.Black else Color.White
                            )
                        ) { Text(tab, fontWeight = FontWeight.Bold) }
                    }
                }

                when (selectedTab) {
                    "Versions" -> VersionsPanel(selectedVersion) { selectedVersion = it }
                    "Settings" -> SettingsPanel(device, memory) { memory = it }
                    else -> HomePanel(device, runtime, selectedVersion, memory) { selectedTab = "Versions" }
                }

                Text("GOLDMC • BUILT FROM ZERO", color = Color(0xFF666666), fontSize = 10.sp,
                    modifier = Modifier.fillMaxWidth().padding(top = 12.dp))
            }
        }
    }
}

@Composable
private fun HomePanel(
    device: DeviceCapabilities,
    runtime: RuntimeStatus,
    version: String,
    memory: Int,
    onVersions: () -> Unit,
) {
    Card(colors = CardDefaults.cardColors(containerColor = Panel), shape = RoundedCornerShape(20.dp)) {
        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("READY FOR YOUR NEXT WORLD?", color = Gold, fontSize = 12.sp, fontWeight = FontWeight.Bold)
            Text("Minecraft Java Edition", fontSize = 22.sp, fontWeight = FontWeight.Bold)
            Text("Selected version: $version", color = Muted)
            Button(onClick = onVersions, modifier = Modifier.fillMaxWidth(), enabled = true,
                colors = ButtonDefaults.buttonColors(containerColor = Gold, contentColor = Color.Black)) {
                Text("MANAGE VERSIONS", fontWeight = FontWeight.Black)
            }
            Text("Game launch is not available yet: the Java runtime, Minecraft bootstrap and renderer are still under development.",
                color = Color(0xFFFFD98A), fontSize = 12.sp)
        }
    }
    InfoCard("ENGINE STATUS", runtime.engineName, runtime.detail)
    InfoCard("DEVICE", "Android ${device.androidVersion} • API ${device.sdkInt}",
        "${device.primaryAbi} • ${device.totalMemoryMb?.let { "${it} MB RAM" } ?: "RAM unknown"} • ${if (device.lowRamDevice) "Low-RAM device" else "Standard memory profile"}")
    InfoCard("MEMORY PROFILE", "$memory MB allocated target", "This is a suggested game-memory budget, not an active allocation yet.")
    Text(device.compatibilitySummary(), color = Muted, fontSize = 12.sp)
}

@Composable
private fun VersionsPanel(selected: String, onSelect: (String) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("GAME VERSIONS", color = Gold, fontWeight = FontWeight.Black, fontSize = 13.sp)
        Text("Choose a planned profile. Download and installation support will be added with the game manifest and asset pipeline.", color = Muted, fontSize = 13.sp)
        listOf("1.21.4", "1.20.1", "1.19.4", "1.18.2", "1.16.5").forEach { version ->
            Card(colors = CardDefaults.cardColors(containerColor = Panel), shape = RoundedCornerShape(14.dp)) {
                Row(Modifier.fillMaxWidth().padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Minecraft $version", modifier = Modifier.weight(1f), fontWeight = FontWeight.SemiBold)
                    if (selected == version) Text("SELECTED", color = Gold, fontSize = 10.sp)
                    else OutlinedButton(onClick = { onSelect(version) }) { Text("Select") }
                }
            }
        }
    }
}

@Composable
private fun SettingsPanel(device: DeviceCapabilities, memory: Int, onMemory: (Int) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("DEVICE & PERFORMANCE", color = Gold, fontWeight = FontWeight.Black)
        InfoCard("CPU ARCHITECTURES", device.supportedAbis.joinToString().ifBlank { "Unknown" },
            if (device.supported64Bit) "64-bit ABI available" else "No 64-bit ABI detected")
        InfoCard("ANDROID", "${device.androidVersion} (API ${device.sdkInt})", "Minimum supported Android version: 8.0 (API 26).")
        InfoCard("MEMORY BUDGET", "$memory MB", "Suggested range: 512–4096 MB. Actual safe allocation depends on device memory.")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { onMemory((memory - 256).coerceAtLeast(512)) }) { Text("− 256 MB") }
            OutlinedButton(onClick = { onMemory((memory + 256).coerceAtMost(4096)) }) { Text("+ 256 MB") }
        }
        Text("GoldMC will detect hardware and choose compatible runtime and renderer options as those components are implemented.", color = Muted, fontSize = 12.sp)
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
