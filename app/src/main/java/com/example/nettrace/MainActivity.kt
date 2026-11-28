package com.example.nettrace

import android.Manifest
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            NetTraceApp()
        }
    }
}

@Composable
fun NetTraceApp() {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    var selectedTab by remember { mutableIntStateOf(0) }
    var hasPermissions by remember { mutableStateOf(NetworkReader.hasRequiredPermissions(context)) }
    var snapshot by remember { mutableStateOf(NetworkReader.readSnapshot(context)) }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        hasPermissions = result[Manifest.permission.ACCESS_FINE_LOCATION] == true &&
            result[Manifest.permission.READ_PHONE_STATE] == true
        snapshot = NetworkReader.readSnapshot(context)
    }

    LaunchedEffect(Unit) {
        if (!hasPermissions) {
            permissionLauncher.launch(
                arrayOf(
                    Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION,
                    Manifest.permission.READ_PHONE_STATE
                )
            )
        }
    }

    DisposableEffect(lifecycleOwner, hasPermissions) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                hasPermissions = NetworkReader.hasRequiredPermissions(context)
                snapshot = NetworkReader.readSnapshot(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)

        val unregisterCallback = if (hasPermissions && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            NetworkReader.registerLiveUpdates(context) { updated ->
                snapshot = updated
            }
        } else {
            null
        }

        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            unregisterCallback?.invoke()
        }
    }

    Scaffold(
        bottomBar = {
            NavigationBar {
                NavigationBarItem(
                    selected = selectedTab == 0,
                    onClick = {
                        selectedTab = 0
                        snapshot = NetworkReader.readSnapshot(context)
                    },
                    label = { Text("Trace & Voisines") },
                    icon = {}
                )
                NavigationBarItem(
                    selected = selectedTab == 1,
                    onClick = {
                        selectedTab = 1
                        snapshot = NetworkReader.readSnapshot(context)
                    },
                    label = { Text("Contrôles") },
                    icon = {}
                )
            }
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(16.dp)
        ) {
            if (!hasPermissions) {
                PermissionPromptCard(
                    onRequestPermissions = {
                        permissionLauncher.launch(
                            arrayOf(
                                Manifest.permission.ACCESS_FINE_LOCATION,
                                Manifest.permission.ACCESS_COARSE_LOCATION,
                                Manifest.permission.READ_PHONE_STATE
                            )
                        )
                    }
                )
            } else if (selectedTab == 0) {
                Screen1TraceAndNeighbors(
                    snapshot = snapshot,
                    onRefresh = { snapshot = NetworkReader.readSnapshot(context) }
                )
            } else {
                Screen2NetworkControls(
                    context = context,
                    snapshot = snapshot,
                    onRefresh = { snapshot = NetworkReader.readSnapshot(context) }
                )
            }
        }
    }
}

@Composable
private fun PermissionPromptCard(onRequestPermissions: () -> Unit) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(
                "Permissions requises",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )
            Text(
                "Android exige la localisation et l'état du téléphone pour lire les cellules connectées et voisines (PLMN, CID, niveau radio)."
            )
            Button(onClick = onRequestPermissions) {
                Text("Autoriser les permissions")
            }
        }
    }
}

@Composable
private fun Screen1TraceAndNeighbors(
    snapshot: NetworkSnapshot,
    onRefresh: () -> Unit
) {
    Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                "Trace radio & PLMN",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold
            )
            Button(onClick = onRefresh) {
                Text("Actualiser")
            }
        }

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Cellule active (${snapshot.activeRat})", fontWeight = FontWeight.Bold)
                val serving = snapshot.servingCell
                if (serving != null) {
                    val plmn = listOfNotNull(serving.mcc, serving.mnc).joinToString("-")
                    Text("Opérateur : ${serving.operatorName ?: "N/A"} (PLMN: ${plmn.ifBlank { "N/A" }})")
                    Text("${serving.rat} · ${serving.cellId} · ${serving.tacOrLac}")
                    Text("Niveau : ${serving.levelDbm} dBm · ${serving.detailMetrics}")
                } else {
                    Text("Aucune cellule enregistrée détectée.")
                }
            }
        }

        Text(
            "Cellules voisines (${snapshot.neighborCells.size})",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold
        )

        if (snapshot.neighborCells.isEmpty()) {
            Text(
                "Aucune cellule voisine remontée par l'API (selon le modem et la version Android).",
                style = MaterialTheme.typography.bodyMedium
            )
        } else {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(snapshot.neighborCells) { cell ->
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            val plmn = listOfNotNull(cell.mcc, cell.mnc).joinToString("-")
                            Text(
                                "${cell.rat} — ${cell.operatorName ?: "PLMN ${plmn.ifBlank { "N/A" }}"}",
                                fontWeight = FontWeight.SemiBold
                            )
                            Text("PLMN: ${plmn.ifBlank { "N/A" }} · ${cell.cellId} · ${cell.tacOrLac}")
                            Text("Mesure : ${cell.levelDbm} dBm (${cell.detailMetrics})")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Screen2NetworkControls(
    context: Context,
    snapshot: NetworkSnapshot,
    onRefresh: () -> Unit
) {
    Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                "Contrôles réseau",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold
            )
            OutlinedButton(onClick = onRefresh) {
                Text("Actualiser")
            }
        }

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text("Cartes SIM & Données mobiles", fontWeight = FontWeight.Bold)

                if (snapshot.simSlots.isEmpty()) {
                    Text(
                        "Aucune carte SIM active détectée ou permission téléphonie manquante.",
                        style = MaterialTheme.typography.bodySmall
                    )
                } else {
                    snapshot.simSlots.forEach { sim ->
                        val plmn = listOfNotNull(sim.mcc, sim.mnc).joinToString("-")
                        val simType = if (sim.isEmbedded) "eSIM" else "SIM physique"
                        val dataTag = if (sim.isDataSubscription) " · Données actives" else ""

                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 4.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            Text(
                                "SIM ${sim.slotIndex + 1} (${sim.displayName})$dataTag",
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                "${sim.carrierName} · $simType" + if (plmn.isNotBlank()) " · PLMN $plmn" else "",
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                    }
                }

                Text(
                    "Le basculement SIM 1 / SIM 2 par une application tierce est restreint par Android. Ouvrez les réglages réseau pour changer la SIM data.",
                    style = MaterialTheme.typography.bodySmall
                )
                Button(onClick = { openNetworkSettings(context) }) {
                    Text("Ouvrir réglages SIM / Réseau mobile")
                }
            }
        }

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Wi-Fi : ${snapshot.wifiSummary}", fontWeight = FontWeight.Bold)
                Button(onClick = {
                    context.startActivity(Intent(Settings.ACTION_WIFI_SETTINGS))
                }) {
                    Text(if (snapshot.wifiEnabled) "Gérer / Désactiver le Wi-Fi" else "Activer / Gérer le Wi-Fi")
                }
            }
        }

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Type de réseau actuel : ${snapshot.activeRat}", fontWeight = FontWeight.Bold)
                Text(
                    "Sans privilèges opérateur ou root, Android interdit de forcer 5G / 4G / 3G / 2G directement depuis l'appli.",
                    style = MaterialTheme.typography.bodySmall
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("5G", "4G", "3G", "2G").forEach { mode ->
                        OutlinedButton(
                            onClick = { openNetworkSettings(context) },
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                        ) {
                            Text(mode)
                        }
                    }
                }
            }
        }
    }
}

private fun openNetworkSettings(context: Context) {
    val primary = Intent(Settings.ACTION_NETWORK_OPERATOR_SETTINGS)
    val fallback = Intent(Settings.ACTION_WIRELESS_SETTINGS)
    runCatching { context.startActivity(primary) }
        .onFailure { context.startActivity(fallback) }
}