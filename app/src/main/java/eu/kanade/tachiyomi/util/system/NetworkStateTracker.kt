package eu.kanade.tachiyomi.util.system

import android.content.Context
import android.net.NetworkCapabilities
import android.os.Build

data class NetworkState(
    val isConnected: Boolean,
    val isValidated: Boolean,
    val isWifi: Boolean,
    // RC18-12: unmetered (wifi/ethernet) vs metered hotspot.
    val isUnmetered: Boolean = isWifi,
) {
    val isOnline = isConnected && isValidated
}

@Suppress("DEPRECATION")
fun Context.activeNetworkState(): NetworkState {
    val capabilities = connectivityManager.getNetworkCapabilities(connectivityManager.activeNetwork)
    return NetworkState(
        isConnected = connectivityManager.activeNetworkInfo?.isConnected ?: false,
        isValidated = capabilities?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) ?: false,
        isWifi = wifiManager.isWifiEnabled && capabilities?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ?: false,
        isUnmetered = capabilities?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) ?: false,
    )
}

private fun android.content.Context.isUnderlyingWifi(): Boolean {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        val caps = connectivityManager.getNetworkCapabilities(connectivityManager.activeNetwork)
        val underlying = caps?.underlyingNetworks?.toList().orEmpty()
        if (underlying.isNotEmpty()) {
            return underlying.any { network ->
                connectivityManager.getNetworkCapabilities(network)
                    ?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
            }
        }
    }
    // No underlying info: any WiFi network present counts, so wifi-only
    // downloads are not silently blocked for every VPN user.
    return connectivityManager.allNetworks.any { network ->
        connectivityManager.getNetworkCapabilities(network)
            ?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
    }
}
