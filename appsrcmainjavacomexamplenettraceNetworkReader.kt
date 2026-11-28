package com.example.nettrace

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.net.wifi.WifiManager
import android.os.Build
import android.telephony.*
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import java.util.concurrent.Executors

data class CellMeasurement(
    val rat: String,
    val mcc: String?,
    val mnc: String?,
    val operatorName: String?,
    val cellId: String,
    val tacOrLac: String,
    val levelDbm: Int,
    val detailMetrics: String,
    val isRegistered: Boolean
)

data class SimSlotInfo(
    val slotIndex: Int,
    val displayName: String,
    val carrierName: String,
    val mcc: String?,
    val mnc: String?,
    val isDataSubscription: Boolean,
    val isEmbedded: Boolean
)

data class NetworkSnapshot(
    val activeRat: String = "Inconnu",
    val servingCell: CellMeasurement? = null,
    val neighborCells: List<CellMeasurement> = emptyList(),
    val simSlots: List<SimSlotInfo> = emptyList(),
    val wifiEnabled: Boolean = false,
    val wifiSummary: String = "Inactif"
)

object NetworkReader {

    fun hasRequiredPermissions(context: Context): Boolean {
        val loc = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        val phone = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.READ_PHONE_STATE
        ) == PackageManager.PERMISSION_GRANTED
        return loc && phone
    }

    @SuppressLint("MissingPermission")
    fun readSnapshot(
        context: Context,
        overrideNetworkType: Int = TelephonyDisplayInfo.OVERRIDE_NETWORK_TYPE_NONE
    ): NetworkSnapshot {
        val tm = context.getSystemService(Context.TELEPHONY_SERVICE) as TelephonyManager
        val wifiManager =
            context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager

        val wifiEnabled = wifiManager.isWifiEnabled
        @Suppress("DEPRECATION")
        val wifiInfo = if (wifiEnabled) wifiManager.connectionInfo else null
        val wifiSummary = if (wifiEnabled) {
            val ssid = wifiInfo?.ssid?.removeSurrounding("\"") ?: "Connecté"
            val rssi = wifiInfo?.rssi
            if (rssi != null && rssi != -127) "$ssid ($rssi dBm)" else ssid
        } else {
            "Désactivé"
        }

        val activeRat = resolveActiveRat(tm.dataNetworkType, overrideNetworkType)
        val simSlots = readSimSlots(context)

        if (!hasRequiredPermissions(context)) {
            return NetworkSnapshot(
                activeRat = activeRat,
                simSlots = simSlots,
                wifiEnabled = wifiEnabled,
                wifiSummary = wifiSummary
            )
        }

        val rawCells = tm.allCellInfo.orEmpty()
        val parsed = rawCells.mapNotNull { parseCellInfo(it, tm.networkOperatorName) }

        val serving = parsed.firstOrNull { it.isRegistered }
        val neighbors = parsed
            .filter { !it.isRegistered }
            .sortedByDescending { it.levelDbm }

        return NetworkSnapshot(
            activeRat = activeRat,
            servingCell = serving,
            neighborCells = neighbors,
            simSlots = simSlots,
            wifiEnabled = wifiEnabled,
            wifiSummary = wifiSummary
        )
    }

    @SuppressLint("MissingPermission")
    fun readSimSlots(context: Context): List<SimSlotInfo> {
        if (!hasRequiredPermissions(context)) return emptyList()

        val subManager = context.getSystemService(Context.TELEPHONY_SUBSCRIPTION_SERVICE) as? SubscriptionManager
            ?: return emptyList()

        val activeSubs = runCatching { subManager.activeSubscriptionInfoList }.getOrNull().orEmpty()
        val defaultDataSubId = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            SubscriptionManager.getDefaultDataSubscriptionId()
        } else {
            SubscriptionManager.INVALID_SUBSCRIPTION_ID
        }

        return activeSubs
            .sortedBy { it.simSlotIndex }
            .map { info ->
                val mcc = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    info.mccString
                } else {
                    @Suppress("DEPRECATION")
                    info.mcc.toString()
                }
                val mnc = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    info.mncString
                } else {
                    @Suppress("DEPRECATION")
                    info.mnc.toString()
                }
                val isEsim = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    info.isEmbedded
                } else {
                    false
                }

                SimSlotInfo(
                    slotIndex = info.simSlotIndex,
                    displayName = info.displayName?.toString().orEmpty().ifBlank { "SIM ${info.simSlotIndex + 1}" },
                    carrierName = info.carrierName?.toString().orEmpty().ifBlank { "Opérateur inconnu" },
                    mcc = mcc?.takeIf { it.isNotBlank() && it != "0" },
                    mnc = mnc?.takeIf { it.isNotBlank() && it != "0" },
                    isDataSubscription = info.subscriptionId == defaultDataSubId,
                    isEmbedded = isEsim
                )
            }
    }

    @RequiresApi(Build.VERSION_CODES.S)
    @SuppressLint("MissingPermission")
    fun registerLiveUpdates(
        context: Context,
        onUpdate: (NetworkSnapshot) -> Unit
    ): (() -> Unit)? {
        if (!hasRequiredPermissions(context)) return null
        val tm = context.getSystemService(Context.TELEPHONY_SERVICE) as TelephonyManager
        val executor = Executors.newSingleThreadExecutor()
        var currentOverride = TelephonyDisplayInfo.OVERRIDE_NETWORK_TYPE_NONE

        val callback = object : TelephonyCallback(),
            TelephonyCallback.CellInfoListener,
            TelephonyCallback.DisplayInfoListener {

            override fun onCellInfoChanged(cellInfo: MutableList<CellInfo>) {
                onUpdate(readSnapshot(context, currentOverride))
            }

            override fun onDisplayInfoChanged(telephonyDisplayInfo: TelephonyDisplayInfo) {
                currentOverride = telephonyDisplayInfo.overrideNetworkType
                onUpdate(readSnapshot(context, currentOverride))
            }
        }

        tm.registerTelephonyCallback(executor, callback)

        return {
            runCatching { tm.unregisterTelephonyCallback(callback) }
            executor.shutdown()
        }
    }

    private fun resolveActiveRat(dataNetworkType: Int, overrideType: Int): String {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            when (overrideType) {
                TelephonyDisplayInfo.OVERRIDE_NETWORK_TYPE_NR_NSA -> return "5G NSA (LTE anchor)"
                TelephonyDisplayInfo.OVERRIDE_NETWORK_TYPE_NR_NSA_MMWAVE -> return "5G NSA mmWave"
                TelephonyDisplayInfo.OVERRIDE_NETWORK_TYPE_NR_ADVANCED -> return "5G SA / Plus"
            }
        }
        return when (dataNetworkType) {
            TelephonyManager.NETWORK_TYPE_NR -> "5G SA"
            TelephonyManager.NETWORK_TYPE_LTE -> "4G LTE"
            TelephonyManager.NETWORK_TYPE_HSDPA,
            TelephonyManager.NETWORK_TYPE_HSUPA,
            TelephonyManager.NETWORK_TYPE_HSPA,
            TelephonyManager.NETWORK_TYPE_HSPAP,
            TelephonyManager.NETWORK_TYPE_UMTS -> "3G"
            TelephonyManager.NETWORK_TYPE_GPRS,
            TelephonyManager.NETWORK_TYPE_EDGE,
            TelephonyManager.NETWORK_TYPE_CDMA,
            TelephonyManager.NETWORK_TYPE_1xRTT,
            TelephonyManager.NETWORK_TYPE_EVDO_0,
            TelephonyManager.NETWORK_TYPE_EVDO_A,
            TelephonyManager.NETWORK_TYPE_EVDO_B,
            TelephonyManager.NETWORK_TYPE_EHRPD,
            TelephonyManager.NETWORK_TYPE_IDEN -> "2G"
            else -> "Inconnu"
        }
    }

    private fun parseCellInfo(cell: CellInfo, fallbackOperator: String?): CellMeasurement? {
        return when (cell) {
            is CellInfoNr -> {
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null
                val id = cell.cellIdentity as? CellIdentityNr ?: return null
                val sig = cell.cellSignalStrength as? CellSignalStrengthNr ?: return null
                val dbm = sig.dbm
                if (dbm == CellInfo.UNAVAILABLE) return null

                val opName = id.operatorAlphaLong?.toString()?.ifBlank { null } ?: fallbackOperator
                val details = buildList {
                    if (sig.ssRsrp != CellInfo.UNAVAILABLE) add("SS-RSRP ${sig.ssRsrp} dBm")
                    if (sig.ssRsrq != CellInfo.UNAVAILABLE) add("SS-RSRQ ${sig.ssRsrq} dB")
                    if (sig.ssSinr != CellInfo.UNAVAILABLE) add("SS-SINR ${sig.ssSinr} dB")
                }.joinToString(" · ").ifBlank { "$dbm dBm" }

                CellMeasurement(
                    rat = "5G NR",
                    mcc = id.mccString,
                    mnc = id.mncString,
                    operatorName = opName,
                    cellId = if (id.nci != CellInfo.UNAVAILABLE.toLong()) "NCI ${id.nci}" else "N/A",
                    tacOrLac = if (id.tac != CellInfo.UNAVAILABLE) "TAC ${id.tac}" else "N/A",
                    levelDbm = dbm,
                    detailMetrics = details,
                    isRegistered = cell.isRegistered
                )
            }

            is CellInfoLte -> {
                val id = cell.cellIdentity
                val sig = cell.cellSignalStrength
                val dbm = sig.dbm
                if (dbm == CellInfo.UNAVAILABLE) return null

                val opName = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    id.operatorAlphaLong?.toString()?.ifBlank { null }
                } else null ?: fallbackOperator

                val mcc = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) id.mccString else null
                val mnc = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) id.mncString else null

                val details = buildList {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        if (sig.rsrp != CellInfo.UNAVAILABLE) add("RSRP ${sig.rsrp} dBm")
                        if (sig.rsrq != CellInfo.UNAVAILABLE) add("RSRQ ${sig.rsrq} dB")
                        if (sig.rssnr != CellInfo.UNAVAILABLE) add("SINR ${sig.rssnr} dB")
                    }
                }.joinToString(" · ").ifBlank { "$dbm dBm" }

                CellMeasurement(
                    rat = "4G LTE",
                    mcc = mcc,
                    mnc = mnc,
                    operatorName = opName,
                    cellId = if (id.ci != CellInfo.UNAVAILABLE) "CID ${id.ci}" else "N/A",
                    tacOrLac = if (id.tac != CellInfo.UNAVAILABLE) "TAC ${id.tac}" else "N/A",
                    levelDbm = dbm,
                    detailMetrics = details,
                    isRegistered = cell.isRegistered
                )
            }

            is CellInfoWcdma -> {
                val id = cell.cellIdentity
                val sig = cell.cellSignalStrength
                val dbm = sig.dbm
                if (dbm == CellInfo.UNAVAILABLE) return null

                val opName = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    id.operatorAlphaLong?.toString()?.ifBlank { null }
                } else null ?: fallbackOperator

                val mcc = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) id.mccString else null
                val mnc = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) id.mncString else null

                CellMeasurement(
                    rat = "3G UMTS",
                    mcc = mcc,
                    mnc = mnc,
                    operatorName = opName,
                    cellId = if (id.cid != CellInfo.UNAVAILABLE) "CID ${id.cid}" else "N/A",
                    tacOrLac = if (id.lac != CellInfo.UNAVAILABLE) "LAC ${id.lac}" else "N/A",
                    levelDbm = dbm,
                    detailMetrics = "$dbm dBm",
                    isRegistered = cell.isRegistered
                )
            }

            is CellInfoGsm -> {
                val id = cell.cellIdentity
                val sig = cell.cellSignalStrength
                val dbm = sig.dbm
                if (dbm == CellInfo.UNAVAILABLE) return null

                val opName = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    id.operatorAlphaLong?.toString()?.ifBlank { null }
                } else null ?: fallbackOperator

                val mcc = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) id.mccString else null
                val mnc = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) id.mncString else null

                CellMeasurement(
                    rat = "2G GSM",
                    mcc = mcc,
                    mnc = mnc,
                    operatorName = opName,
                    cellId = if (id.cid != CellInfo.UNAVAILABLE) "CID ${id.cid}" else "N/A",
                    tacOrLac = if (id.lac != CellInfo.UNAVAILABLE) "LAC ${id.lac}" else "N/A",
                    levelDbm = dbm,
                    detailMetrics = "$dbm dBm",
                    isRegistered = cell.isRegistered
                )
            }

            else -> null
        }
    }
}