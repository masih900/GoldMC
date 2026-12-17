package com.goldmc.launcher

import android.content.Intent
import android.os.Build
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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

private val Gold = Color(0xFFFFD21F)
private val Background = Color(0xFF101010)
private val Panel = Color(0xFF1B1B1B)
private val Muted = Color(0xFFAAAAAA)

class MainActivity : ComponentActivity() {
    private lateinit var microsoftAccount: GoldMcMicrosoftAccountProvider
    private val accountStatus = mutableStateOf("Microsoft sign-in is not configured.")
    private val launchStatus = mutableStateOf("Select a local Minecraft version to check launch readiness.")
    private lateinit var launchCoordinator: GoldMcLaunchCoordinator
    private val microsoftRequestCode = 7314
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, true)
        window.navigationBarColor = android.graphics.Color.rgb(16, 16, 16)
        window.statusBarColor = android.graphics.Color.rgb(16, 16, 16)
        val capabilities = DeviceCapabilities.detect(this)
        val directoryManager = GameDirectoryManager(this)
        val runtime = GoldMcRuntime(this)
        launchCoordinator = GoldMcLaunchCoordinator(this)
        microsoftAccount = GoldMcMicrosoftAccountProvider(
            this, MicrosoftOAuthConfig(BuildConfig.MICROSOFT_CLIENT_ID)
        )
        accountStatus.value = microsoftAccount.configurationError()
            ?: microsoftAccount.cachedMinecraftSession()?.let { "Signed in as ${it.playerName} • Minecraft Java verified" }
            ?: "Not signed in. Minecraft Java ownership will be checked after sign-in."
        setContent {
            GoldMcApp(
                capabilities, runtime.inspect(), directoryManager,
                accountStatus.value, microsoftAccount.configurationError() == null,
                launchStatus.value,
                onLaunchMinecraft = { version, memoryMb ->
                    val prepared = runCatching {
                        launchCoordinator.prepare(version, memoryMb, microsoftAccount.cachedMinecraftSession())
                    }.getOrElse { error ->
                        launchStatus.value = "Launch preparation failed: ${error.message ?: "unknown error"}"
                        return@GoldMcApp
                    }
                    if (!prepared.canLaunch) {
                        launchStatus.value = "NOT READY — ${prepared.blockingReasons.joinToString(" • ") { it.substringBefore(':') }}. ${prepared.blockingReasons.firstOrNull().orEmpty()}"
                    } else {
                        startActivity(Intent(this, GameDisplayActivity::class.java))
                        lifecycleScope.launch {
                            launchStatus.value = "Starting Minecraft…"
                            launchStatus.value = launchCoordinator.launch(prepared).fold(
                                { "Minecraft session ended with exit code ${it.exitCode}." },
                                { "Minecraft launch failed: ${it.message ?: "unknown error"}" }
                            )
                        }
                    }
                },
                onMicrosoftSignIn = {
                    runCatching { startActivityForResult(microsoftAccount.authorizationIntent(this), microsoftRequestCode) }
                        .onFailure { accountStatus.value = it.message ?: "Could not start Microsoft sign-in." }
                },
                onMicrosoftSignOut = {
                    lifecycleScope.launch { microsoftAccount.signOut(); accountStatus.value = "Signed out." }
                },
                onMicrosoftRefresh = {
                    lifecycleScope.launch {
                        accountStatus.value = microsoftAccount.refresh().fold(
                            { "Signed in as ${it.playerName} • Minecraft Java verified" },
                            { "Account refresh failed: ${it.message ?: "unknown error"}" }
                        )
                    }
                }
            )
        }
    }

    @Deprecated("AppAuth result is currently routed through the activity result callback.")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != microsoftRequestCode) return
        lifecycleScope.launch {
            val result = microsoftAccount.completeAuthorization(data)
            accountStatus.value = result.fold(
                { "Signed in as ${it.playerName} • Minecraft Java verified" },
                { "Sign-in failed: ${it.message ?: "unknown error"}" }
            )
        }
    }
}

@Composable
private fun GoldMcApp(
    device: DeviceCapabilities,
    runtime: RuntimeStatus,
    directoryManager: GameDirectoryManager,
    accountStatus: String,
    accountConfigured: Boolean,
    launchStatus: String,
    onLaunchMinecraft: (GameDirectoryManager.ImportedVersion, Int) -> Unit,
    onMicrosoftSignIn: () -> Unit,
    onMicrosoftSignOut: () -> Unit,
    onMicrosoftRefresh: () -> Unit
) {
    val context = LocalContext.current
    var selectedTab by remember { mutableStateOf("Home") }
    var selectedVersion by remember {
        mutableStateOf(context.getSharedPreferences("goldmc_game_directory", android.content.Context.MODE_PRIVATE)
            .getString("selected_version_id", null))
    }
    var memory by remember {
        mutableFloatStateOf(context.getSharedPreferences("goldmc_settings", android.content.Context.MODE_PRIVATE)
            .getInt("java_heap_mb", device.recommendedMemoryMb()).toFloat())
    }
    var scanMessage by remember { mutableStateOf("Loading the official Minecraft version catalog…") }
    var importedVersions by remember { mutableStateOf(emptyList<GameDirectoryManager.ImportedVersion>()) }
    val gameInstaller = remember(context) { MinecraftVersionInstaller(context) }
    var remoteVersions by remember { mutableStateOf(emptyList<MinecraftVersionInstaller.RemoteVersion>()) }
    var installStatus by remember { mutableStateOf("Official Mojang version catalog is not loaded yet.") }
    var installingVersion by remember { mutableStateOf<String?>(null) }
    var installProgress by remember { mutableFloatStateOf(0f) }
    var inspections by remember { mutableStateOf(emptyMap<String, MinecraftVersionInspector.Inspection>()) }
    var runtimeImportStatus by remember { mutableStateOf("No Android Java runtime imported.") }
    val coroutineScope = rememberCoroutineScope()
    val runtimeImporter = remember(context) {
        RuntimeArchiveImporter(
            AndroidJavaRuntimeManager(context), context.contentResolver,
            File(context.cacheDir, "runtime-import")
        )
    }
    val runtimePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            val abi = Build.SUPPORTED_ABIS.firstOrNull().orEmpty()
            coroutineScope.launch {
                runtimeImportStatus = "Importing Android Java runtime…"
                val result = runtimeImporter.importRuntimeArchive(uri, "android-runtime-$abi", "user-imported", abi)
                runtimeImportStatus = result.fold(
                    { "Imported Java ${it.runtime.version} for $abi. SHA-256: ${it.sha256.take(16)}…" },
                    { "Runtime import failed: ${it.message ?: "unknown error"}" }
                )
            }
        }
    }
    val versionInspector = remember(directoryManager) {
        MinecraftVersionInspector(context.contentResolver, directoryManager)
    }
    val modProfiles = remember(context, directoryManager) { ModProfileManager(context, directoryManager, context.contentResolver) }
    val performanceManager = remember(context) { PerformanceManager(context) }
    LaunchedEffect(memory) {
        context.getSharedPreferences("goldmc_settings", android.content.Context.MODE_PRIVATE)
            .edit().putInt("java_heap_mb", memory.toInt()).apply()
    }
    LaunchedEffect(selectedVersion) {
        context.getSharedPreferences("goldmc_game_directory", android.content.Context.MODE_PRIVATE)
            .edit().putString("selected_version_id", selectedVersion).apply()
    }
    var modRefresh by remember { mutableIntStateOf(0) }

    fun scan(uri: android.net.Uri, flags: Int) {
        try {
            directoryManager.saveSelectedTree(uri, flags)
            val result = directoryManager.scan(uri)
            val local = directoryManager.scanLocalDirectory(gameInstaller.installedRoot()).versions
            importedVersions = (local + result.versions).distinctBy { it.id }
            inspections = importedVersions.associate { it.id to versionInspector.inspect(it) }
            scanMessage = result.message
            if (selectedVersion !in importedVersions.map { it.id }) selectedVersion = importedVersions.firstOrNull()?.id
        } catch (error: Exception) {
            scanMessage = "Folder permission failed: ${error.message ?: "unknown error"}"
        }
    }

    val folderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) scan(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }

    LaunchedEffect(Unit) {
        val external = directoryManager.scanSavedDirectory()?.versions.orEmpty()
        val local = withContext(Dispatchers.IO) { directoryManager.scanLocalDirectory(gameInstaller.installedRoot()).versions }
        importedVersions = (local + external).distinctBy { it.id }
        inspections = importedVersions.associate { version -> version.id to versionInspector.inspect(version) }
        scanMessage = "${local.size} GoldMC-installed version(s) • ${external.size} external version(s)."
        val savedSelection = context.getSharedPreferences("goldmc_game_directory", android.content.Context.MODE_PRIVATE)
            .getString("selected_version_id", null)
        selectedVersion = importedVersions.firstOrNull { it.id == savedSelection }?.id ?: importedVersions.firstOrNull()?.id
        installStatus = "Loading official Mojang version catalog…"
        runCatching { withContext(Dispatchers.IO) { gameInstaller.listRemoteVersions() } }
            .onSuccess { remoteVersions = it; installStatus = "${it.size} official versions available, sorted oldest to newest." }
            .onFailure { installStatus = "Could not load official version list: ${it.message ?: "network error"}" }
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
                    listOf("Home", "Versions", "Mods", "Settings").forEach { tab ->
                        val active = selectedTab == tab
                        OutlinedButton(onClick = { selectedTab = tab }, colors = ButtonDefaults.outlinedButtonColors(
                            containerColor = if (active) Gold else Color.Transparent,
                            contentColor = if (active) Color.Black else Color.White
                        )) { Text(tab, fontWeight = FontWeight.Bold) }
                    }
                }
                when (selectedTab) {
                    "Versions" -> VersionsPanel(
                        selectedVersion, importedVersions, inspections, scanMessage,
                        remoteVersions, installingVersion, installStatus, installProgress,
                        onChooseFolder = { folderPicker.launch(directoryManager.savedTreeUri()) },
                        onSelect = { selectedVersion = it },
                        onRefreshCatalog = {
                            coroutineScope.launch {
                                installStatus = "Refreshing official Mojang catalog…"
                                runCatching { withContext(Dispatchers.IO) { gameInstaller.listRemoteVersions(forceRefresh = true) } }
                                    .onSuccess { remoteVersions = it; installStatus = "${it.size} official versions available, sorted oldest to newest." }
                                    .onFailure { installStatus = "Catalog refresh failed: ${it.message ?: "network error"}" }
                            }
                        },
                        onInstall = { remote ->
                            coroutineScope.launch {
                                installingVersion = remote.id
                                installProgress = 0f
                                installStatus = "Preparing ${remote.id}…"
                                runCatching {
                                    withContext(Dispatchers.IO) {
                                        gameInstaller.install(remote) { progress ->
                                            installProgress = progress.fraction
                                            installStatus = "${progress.stage}: ${progress.completed}/${progress.total} • ${progress.current}"
                                        }
                                        directoryManager.scanLocalDirectory(gameInstaller.installedRoot())
                                    }
                                }.onSuccess { scanResult ->
                                    importedVersions = (scanResult.versions + importedVersions).distinctBy { it.id }
                                    inspections = importedVersions.associate { item -> item.id to versionInspector.inspect(item) }
                                    selectedVersion = remote.id
                                    installProgress = 1f
                                    installStatus = "Minecraft ${remote.id} installed and selected."
                                    scanMessage = scanResult.message
                                }.onFailure { error -> installStatus = "Install failed for ${remote.id}: ${error.message ?: "unknown error"}" }
                                installingVersion = null
                            }
                        }
                    )
                    "Mods" -> ModsPanel(
                        importedVersions.firstOrNull { it.id == selectedVersion },
                        inspections[selectedVersion], modProfiles, modRefresh,
                        onChanged = { modRefresh++ }
                    )
                    "Settings" -> SettingsPanel(device, memory.toInt(), { memory = it.toFloat() }, performanceManager)
                    else -> HomePanel(device, importedVersions.firstOrNull { it.id == selectedVersion }, memory.toInt(), importedVersions.size, accountStatus, accountConfigured, launchStatus, onLaunchMinecraft, runtimeImportStatus, { runtimePicker.launch(arrayOf("*/*")) }, onMicrosoftSignIn, onMicrosoftSignOut, onMicrosoftRefresh) { selectedTab = "Versions" }
                }
                Text("GOLDMC • BUILT FROM ZERO", color = Color(0xFF666666), fontSize = 10.sp,
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
            }
        }
    }
}

@Composable
private fun HomePanel(
    device: DeviceCapabilities, version: GameDirectoryManager.ImportedVersion?, memory: Int,
    importedCount: Int, accountStatus: String, accountConfigured: Boolean,
    launchStatus: String, onLaunchMinecraft: (GameDirectoryManager.ImportedVersion, Int) -> Unit,
    runtimeImportStatus: String, onImportRuntime: () -> Unit,
    onMicrosoftSignIn: () -> Unit, onMicrosoftSignOut: () -> Unit, onMicrosoftRefresh: () -> Unit, onVersions: () -> Unit
) {
    val context = LocalContext.current
    val runtimeManager = remember(context) { AndroidJavaRuntimeManager(context) }
    var runtimeRefresh by remember { mutableIntStateOf(0) }
    var runtimePendingRemoval by remember { mutableStateOf<String?>(null) }
    var installingRuntime by remember { mutableStateOf<String?>(null) }
    var runtimeCatalogStatus by remember { mutableStateOf("Choose a runtime matching the selected Minecraft version.") }
    val runtimeScope = rememberCoroutineScope()
    val installedRuntimes = remember(runtimeManager, runtimeRefresh) { runtimeManager.installedRuntimes() }
    val availableRuntimes = remember(runtimeManager, runtimeRefresh) { runtimeManager.availableRuntimePackages() }
    val currentRuntimeStatus = remember(runtimeManager, runtimeRefresh) { GoldMcRuntime(context).inspect() }
    LaunchedEffect(runtimeImportStatus) {
        if (runtimeImportStatus.startsWith("Imported Java ")) runtimeRefresh++
    }
    runtimePendingRemoval?.let { runtimeId ->
        AlertDialog(
            onDismissRequest = { runtimePendingRemoval = null },
            title = { Text("Remove Java runtime?") },
            text = { Text("GoldMC will delete the private runtime package '$runtimeId'. This does not affect your Minecraft game files.") },
            confirmButton = {
                TextButton(onClick = {
                    if (runtimeManager.remove(runtimeId)) runtimeRefresh++
                    runtimePendingRemoval = null
                }) { Text("REMOVE") }
            },
            dismissButton = { TextButton(onClick = { runtimePendingRemoval = null }) { Text("CANCEL") } }
        )
    }
    Card(colors = CardDefaults.cardColors(containerColor = Panel), shape = RoundedCornerShape(20.dp)) {
        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("YOUR MINECRAFT LIBRARY", color = Gold, fontSize = 12.sp, fontWeight = FontWeight.Bold)
            Text(version?.let { "Minecraft ${it.id}" } ?: "No game version selected", fontSize = 22.sp, fontWeight = FontWeight.Bold)
            Text("$importedCount imported version folder(s)", color = Muted)
            Button(onClick = onVersions, modifier = Modifier.fillMaxWidth(), colors = ButtonDefaults.buttonColors(containerColor = Gold, contentColor = Color.Black)) {
                Text("MANAGE VERSIONS", fontWeight = FontWeight.Black)
            }
            Text("Install official Minecraft versions directly from Mojang, or import an existing game folder.", color = Muted, fontSize = 12.sp)
            Button(onClick = { version?.let { onLaunchMinecraft(it, memory) } }, enabled = version != null,
                modifier = Modifier.fillMaxWidth(), colors = ButtonDefaults.buttonColors(containerColor = Gold, contentColor = Color.Black)) {
                Text("PLAY MINECRAFT", fontWeight = FontWeight.Black)
            }
            Text(launchStatus, color = if (launchStatus.startsWith("NOT READY")) Color(0xFFFFB74D) else Muted, fontSize = 11.sp)
        }
    }
    InfoCard("MICROSOFT ACCOUNT", accountStatus,
        "Official Microsoft → Xbox Live → XSTS → Minecraft Services authentication. No password is collected by GoldMC.")
    Button(onClick = onMicrosoftSignIn, enabled = accountConfigured,
        modifier = Modifier.fillMaxWidth(),
        colors = ButtonDefaults.buttonColors(containerColor = Gold, contentColor = Color.Black)) {
        Text("SIGN IN WITH MICROSOFT", fontWeight = FontWeight.Black)
    }
    OutlinedButton(onClick = onMicrosoftRefresh, modifier = Modifier.fillMaxWidth()) {
        Text("REFRESH MICROSOFT / MINECRAFT SESSION")
    }
    OutlinedButton(onClick = onMicrosoftSignOut, modifier = Modifier.fillMaxWidth()) {
        Text("SIGN OUT / CLEAR LOCAL SESSION")
    }
    InfoCard("JAVA RUNTIME", currentRuntimeStatus.engineName, currentRuntimeStatus.detail)
    InfoCard("INSTALLED RUNTIMES", "${installedRuntimes.size} verified runtime package(s)",
        "Only runtimes with valid metadata, supported ABI, release file and libjvm.so are listed.")
    installedRuntimes.forEach { installed ->
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Java ${installed.version} • ${installed.abi}", color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 12.sp)
                Text(installed.id, color = Muted, fontSize = 10.sp)
            }
            OutlinedButton(onClick = { runtimePendingRemoval = installed.id }) { Text("REMOVE") }
        }
    }
    Text("AVAILABLE ANDROID JAVA RUNTIMES", color = Gold, fontWeight = FontWeight.Bold, fontSize = 12.sp)
    availableRuntimes.filterNot { packageInfo -> installedRuntimes.any { it.id == packageInfo.id } }.forEach { packageInfo ->
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Java ${packageInfo.version} • ${packageInfo.abi}", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                Text("Android API ${packageInfo.minAndroidApi}+ • SHA-256 verified", color = Muted, fontSize = 10.sp)
            }
            OutlinedButton(
                enabled = installingRuntime == null,
                onClick = {
                    runtimeScope.launch {
                        installingRuntime = packageInfo.id
                        runtimeCatalogStatus = "Downloading and verifying Java ${packageInfo.version}…"
                        when (val result = runtimeManager.install(packageInfo)) {
                            is AndroidJavaRuntimeManager.InstallResult.Success -> {
                                runtimeCatalogStatus = "Installed Java ${result.runtime.version} (${result.runtime.abi})."
                                runtimeRefresh++
                            }
                            is AndroidJavaRuntimeManager.InstallResult.Failure -> {
                                runtimeCatalogStatus = "Runtime installation failed: ${result.reason}"
                            }
                        }
                        installingRuntime = null
                    }
                }
            ) { Text(if (installingRuntime == packageInfo.id) "INSTALLING" else "INSTALL") }
        }
    }
    if (installingRuntime != null) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
    Text(runtimeCatalogStatus, color = Muted, fontSize = 11.sp)
    Text(runtimeImportStatus, color = Muted, fontSize = 11.sp)
    OutlinedButton(onClick = onImportRuntime, modifier = Modifier.fillMaxWidth()) {
        Text("IMPORT ANDROID JAVA RUNTIME (.ZIP / .TAR.XZ)", fontWeight = FontWeight.Bold)
    }
    Text("Only install Android/Bionic JRE archives matching this device. Java 21 packages require Android 10 (API 29) or newer. The listed Java 21 build is experimental; device compatibility still needs testing.",
        color = Muted, fontSize = 11.sp)
    InfoCard("DEVICE", "Android ${device.androidVersion} • API ${device.sdkInt}",
        "${device.primaryAbi} • ${device.totalMemoryMb?.let { "${it} MB RAM" } ?: "RAM unknown"} • ${if (device.lowRamDevice) "Low-RAM device" else "Standard memory profile"}")
    InfoCard("JAVA HEAP TARGET", "$memory MB", "GoldMC applies a safe -Xmx value to the embedded JVM at launch, capped by current Android memory headroom.")
    Text(device.compatibilitySummary(), color = Muted, fontSize = 12.sp)
}

@Composable
private fun VersionsPanel(
    selected: String?,
    versions: List<GameDirectoryManager.ImportedVersion>,
    inspections: Map<String, MinecraftVersionInspector.Inspection>,
    message: String,
    remoteVersions: List<MinecraftVersionInstaller.RemoteVersion>,
    installingVersion: String?,
    installStatus: String,
    installProgress: Float,
    onChooseFolder: () -> Unit,
    onSelect: (String) -> Unit,
    onRefreshCatalog: () -> Unit,
    onInstall: (MinecraftVersionInstaller.RemoteVersion) -> Unit,
) {
    var query by remember { mutableStateOf("") }
    var typeFilter by remember { mutableStateOf("All") }
    var visibleCount by remember(query, typeFilter) { mutableIntStateOf(120) }
    val filtered = remoteVersions.filter { remote ->
        (query.isBlank() || remote.id.contains(query.trim(), true)) &&
            (typeFilter == "All" || remote.type.equals(typeFilter, true))
    }
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("OFFICIAL MINECRAFT VERSIONS", color = Gold, fontWeight = FontWeight.Black, fontSize = 13.sp)
        Text("Choose a release, snapshot, old alpha or old beta. GoldMC downloads the official Mojang metadata, client, libraries and asset objects into its private game folder.", color = Muted, fontSize = 13.sp)
        OutlinedTextField(value = query, onValueChange = { query = it }, modifier = Modifier.fillMaxWidth(),
            label = { Text("Search version (e.g. 1.8.9 or a1.2.6)") }, singleLine = true)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf("All", "release", "snapshot", "old_alpha", "old_beta").forEach { type ->
                val label = when (type) { "old_alpha" -> "Alpha"; "old_beta" -> "Beta"; else -> type.replaceFirstChar { it.uppercase() } }
                OutlinedButton(onClick = { typeFilter = type }, colors = ButtonDefaults.outlinedButtonColors(
                    containerColor = if (typeFilter == type) Gold else Color.Transparent,
                    contentColor = if (typeFilter == type) Color.Black else Color.White
                )) { Text(label, fontSize = 10.sp) }
            }
        }
        InfoCard("MOJANG CATALOG", "${remoteVersions.size} versions", installStatus)
        if (installingVersion != null) LinearProgressIndicator(progress = installProgress.coerceIn(0f, 1f), modifier = Modifier.fillMaxWidth())
        OutlinedButton(onClick = onRefreshCatalog, modifier = Modifier.fillMaxWidth(), enabled = installingVersion == null) { Text("REFRESH VERSION LIST") }
        Text("Showing ${minOf(filtered.size, visibleCount)} of ${filtered.size} results • oldest first", color = Muted, fontSize = 11.sp)
        filtered.take(visibleCount).forEach { remote ->
            val existingVersion = versions.firstOrNull { it.id == remote.id }
            val installed = existingVersion?.let { version ->
                val folder = version.folderUri.path?.let(::File)
                folder?.let { File(it, ".goldmc-installed").isFile } == true
            } == true
            Card(colors = CardDefaults.cardColors(containerColor = Panel), shape = RoundedCornerShape(12.dp)) {
                Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Minecraft ${remote.id}", fontWeight = FontWeight.SemiBold)
                        Text("${remote.type} • ${remote.releaseTime.take(10)}", color = Muted, fontSize = 10.sp)
                    }
                    when {
                        installingVersion == remote.id -> Text("DOWNLOADING", color = Gold, fontSize = 10.sp)
                        installed -> Text("INSTALLED", color = Gold, fontSize = 10.sp)
                        else -> Button(onClick = { onInstall(remote) }, enabled = installingVersion == null,
                            colors = ButtonDefaults.buttonColors(containerColor = Gold, contentColor = Color.Black)) {
                            Text(if (existingVersion != null) "REPAIR" else "INSTALL")
                        }
                    }
                }
            }
        }
        if (filtered.size > visibleCount) OutlinedButton(onClick = { visibleCount += 120 }, modifier = Modifier.fillMaxWidth()) { Text("SHOW NEXT 120 VERSIONS") }
        Text("INSTALLED GAME VERSIONS", color = Gold, fontWeight = FontWeight.Black, fontSize = 13.sp)
        Text(message, color = Muted, fontSize = 11.sp)
        OutlinedButton(onClick = onChooseFolder, modifier = Modifier.fillMaxWidth()) { Text("IMPORT EXISTING .MINECRAFT FOLDER") }
        versions.forEach { version ->
            val inspection = inspections[version.id]
            Card(colors = CardDefaults.cardColors(containerColor = Panel), shape = RoundedCornerShape(14.dp)) {
                Row(Modifier.fillMaxWidth().padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Minecraft ${version.id}", fontWeight = FontWeight.SemiBold)
                        Text(if (version.clientJarUri != null) "Client JAR found" else "Client JAR not detected", color = Muted, fontSize = 11.sp)
                        inspection?.let {
                            Text("Loader: ${it.modLoader} • Libraries: ${it.libraries.size}", color = Muted, fontSize = 10.sp)
                            Text("Missing local files: ${it.missingFiles.size} • Assets missing: ${it.missingAssetCount}", color = if (it.missingFiles.isEmpty() && it.issues.isEmpty()) Gold else Color(0xFFFF8A65), fontSize = 10.sp)
                        }
                    }
                    if (selected == version.id) Text("SELECTED", color = Gold, fontSize = 10.sp)
                    else OutlinedButton(onClick = { onSelect(version.id) }) { Text("Select") }
                }
            }
        }
    }
}

@Composable
private fun SettingsPanel(device: DeviceCapabilities, memory: Int, onMemory: (Int) -> Unit, performance: PerformanceManager) {
    val snapshot = performance.snapshot(memory)
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("DEVICE & PERFORMANCE", color = Gold, fontWeight = FontWeight.Black)
        InfoCard("CPU ARCHITECTURES", device.supportedAbis.joinToString().ifBlank { "Unknown" },
            if (device.supported64Bit) "64-bit ABI available" else "No 64-bit ABI detected")
        InfoCard("ANDROID", "${device.androidVersion} (API ${device.sdkInt})", "Minimum supported Android version: 8.0 (API 26).")
        InfoCard("LIVE MEMORY", "${snapshot.availableRamMb} MB available / ${snapshot.totalRamMb} MB total",
            "Android app heap limit: ${snapshot.appHeapLimitMb} MB • process PSS: ${performance.processPssMb()} MB • ${if (snapshot.lowMemory) "Low-memory state detected" else "Memory state normal"}")
        InfoCard("THERMAL STATE", snapshot.thermalStatus,
            "Android thermal status is advisory. GoldMC does not override system thermal throttling; reduce render load or pause play if the device reports severe heat.")
        InfoCard("JAVA HEAP TARGET", "${snapshot.selectedHeapMb} MB", "Recommended now: ${snapshot.recommendedHeapMb} MB. The value is capped by the current Android heap limit and available memory.")
        Slider(value = memory.toFloat(), onValueChange = { onMemory(it.toInt()) }, valueRange = 256f..minOf(4096, snapshot.appHeapLimitMb).coerceAtLeast(256).toFloat(), steps = 14)
        OutlinedButton(onClick = { onMemory(snapshot.recommendedHeapMb) }, modifier = Modifier.fillMaxWidth()) { Text("USE SAFE RECOMMENDED RAM") }
        Text("These are JVM heap recommendations, not a guarantee of game performance. Device-specific runtime and graphics compatibility still need testing.", color = Muted, fontSize = 12.sp)
    }
}

@Composable
private fun ModsPanel(
    version: GameDirectoryManager.ImportedVersion?,
    inspection: MinecraftVersionInspector.Inspection?,
    manager: ModProfileManager,
    refresh: Int,
    onChanged: () -> Unit
) {
    var profileName by remember { mutableStateOf("") }
    var renameName by remember { mutableStateOf("") }
    var profileMessage by remember { mutableStateOf("") }
    val scan = remember(version, inspection, manager, refresh) {
        if (version != null && inspection != null) manager.scan(version, inspection.modLoader) else null
    }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("MODS & PROFILES", color = Gold, fontWeight = FontWeight.Black)
        if (version == null || inspection == null) {
            InfoCard("NO VERSION SELECTED", "Select a local game version first", "GoldMC reads the existing mods folder and does not download or install mod files.")
            return@Column
        }
        InfoCard("DETECTED LOADER", inspection.modLoader.name,
            "Loader identification is based on the selected version JSON and library coordinates. It does not install or update a loader.")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Profile", color = Muted)
            scan?.profiles?.forEach { name ->
                OutlinedButton(onClick = {
                    manager.selectProfile(name).onFailure { profileMessage = it.message ?: "Could not select profile." }
                    onChanged()
                }) {
                    Text(if (name == scan.activeProfile) "✓ $name" else name)
                }
            }
        }
        OutlinedTextField(value = renameName, onValueChange = { renameName = it },
            label = { Text("Rename active profile") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = {
                manager.renameProfile(scan?.activeProfile ?: "Default", renameName)
                    .onSuccess { renameName = ""; profileMessage = "Profile renamed." }
                    .onFailure { profileMessage = it.message ?: "Rename failed." }
                onChanged()
            }, enabled = !renameName.isBlank() && scan?.activeProfile != "Default", modifier = Modifier.weight(1f)) {
                Text("RENAME ACTIVE")
            }
            OutlinedButton(onClick = {
                manager.deleteProfile(scan?.activeProfile ?: "Default")
                    .onSuccess { profileMessage = "Profile deleted; Default selected." }
                    .onFailure { profileMessage = it.message ?: "Delete failed." }
                onChanged()
            }, enabled = scan?.activeProfile?.let { it != "Default" } == true, modifier = Modifier.weight(1f)) {
                Text("DELETE ACTIVE")
            }
        }
        if (profileMessage.isNotBlank()) Text(profileMessage, color = Muted, fontSize = 11.sp)
        OutlinedTextField(value = profileName, onValueChange = { profileName = it },
            label = { Text("New profile name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        Button(onClick = {
            manager.createProfile(profileName)
                .onSuccess { profileName = ""; profileMessage = "Profile created."; onChanged() }
                .onFailure { profileMessage = it.message ?: "Could not create profile." }
        }, enabled = profileName.isNotBlank(), modifier = Modifier.fillMaxWidth(),
            colors = ButtonDefaults.buttonColors(containerColor = Gold, contentColor = Color.Black)) { Text("CREATE MOD PROFILE") }
        Text("${scan?.mods?.size ?: 0} local mod JAR(s) in this version's mods folder", color = Muted)
        scan?.mods?.forEach { mod ->
            Card(colors = CardDefaults.cardColors(containerColor = Panel), shape = RoundedCornerShape(12.dp)) {
                Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(mod.displayName ?: mod.fileName, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                        Text("${mod.modId ?: mod.fileName} • ${mod.metadataFile ?: "Unknown metadata"}", color = Muted, fontSize = 10.sp)
                    }
                    Switch(checked = mod.enabled, onCheckedChange = { enabled ->
                        manager.setEnabled(mod.fileName, enabled, scan?.mods?.map { it.fileName }?.toSet().orEmpty())
                            .onSuccess { profileMessage = if (enabled) "${mod.fileName} enabled in this profile." else "${mod.fileName} disabled in this profile." }
                            .onFailure { profileMessage = it.message ?: "Could not update mod state." }
                        onChanged()
                    })
                }
            }
        }
        scan?.notes?.forEach { Text("• $it", color = Muted, fontSize = 11.sp) }
        Text("Important: profile toggles are saved as launcher metadata only. They are not yet applied to the JVM classpath or a real Minecraft mods directory mount.", color = Color(0xFFFFB74D), fontSize = 12.sp)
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