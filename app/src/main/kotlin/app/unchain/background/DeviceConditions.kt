package app.unchain.background

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.BatteryManager
import androidx.core.content.ContextCompat
import app.unchain.core.model.AppSettings
import app.unchain.engine.downloader.TransferConditions
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn

/** The user's "only on unmetered networks" and "only while charging" rules. */
class DeviceConditions(context: Context, settings: StateFlow<AppSettings>, scope: CoroutineScope) : TransferConditions {

    private val connectivity = context.getSystemService(ConnectivityManager::class.java)
    private val unmetered = MutableStateFlow(currentUnmetered())
    private val charging = MutableStateFlow(context.getSystemService(BatteryManager::class.java).isCharging)

    init {
        connectivity.registerDefaultNetworkCallback(
            object : ConnectivityManager.NetworkCallback() {
                override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
                    unmetered.value = capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
                }

                override fun onLost(network: Network) {
                    unmetered.value = false
                }
            },
        )
        ContextCompat.registerReceiver(
            context,
            object : BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) {
                    charging.value = intent.action == Intent.ACTION_POWER_CONNECTED
                }
            },
            IntentFilter().apply {
                addAction(Intent.ACTION_POWER_CONNECTED)
                addAction(Intent.ACTION_POWER_DISCONNECTED)
            },
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
    }

    private fun currentUnmetered(): Boolean =
        connectivity.getNetworkCapabilities(connectivity.activeNetwork)
            ?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) == true

    private fun evaluate(settings: AppSettings, unmetered: Boolean, charging: Boolean): Boolean =
        (!settings.wifiOnly || unmetered) && (!settings.chargingOnly || charging)

    override val allowed: StateFlow<Boolean> = combine(settings, unmetered, charging, ::evaluate)
        .stateIn(scope, SharingStarted.Eagerly, evaluate(settings.value, unmetered.value, charging.value))
}
