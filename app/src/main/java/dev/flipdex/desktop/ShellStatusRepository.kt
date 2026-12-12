package dev.flipdex.desktop

import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import android.os.BatteryManager
import android.provider.Settings
import dev.flipdex.desktop.core.AudioOutputDevice
import dev.flipdex.desktop.core.SystemStatusSnapshot
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class ShellStatusRepository(
    private val context: Context,
    private val preferredAudioOutputProvider: () -> Pair<Int, String>? = { null },
) {
    private val appCtx = context.applicationContext
    private val audio = appCtx.getSystemService(AudioManager::class.java)
    private val connectivity = appCtx.getSystemService(ConnectivityManager::class.java)

    private val timeFmt = SimpleDateFormat("HH:mm", Locale.getDefault())
    private val dateFmt = SimpleDateFormat("EEE, dd/MM", Locale("vi", "VN"))

    fun snapshot(): SystemStatusSnapshot {
        val now = Date()
        val battIntent = runCatching {
            appCtx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        }.getOrNull()
        val level = battIntent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = battIntent?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val battPct = if (level >= 0 && scale > 0) (level * 100) / scale else 100
        val status = battIntent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
            status == BatteryManager.BATTERY_STATUS_FULL

        val wifiEnabled = runCatching {
            appCtx.getSystemService(WifiManager::class.java)?.isWifiEnabled == true
        }.getOrDefault(false)

        val wifiConnected = runCatching {
            val active = connectivity?.activeNetwork
            val caps = active?.let { connectivity.getNetworkCapabilities(it) }
            caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true ||
                caps?.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) == true
        }.getOrDefault(false) || wifiEnabled

        val bluetoothOn = runCatching {
            appCtx.getSystemService(BluetoothManager::class.java)?.adapter?.isEnabled == true
        }.getOrDefault(false)

        val maxVol = runCatching { audio?.getStreamMaxVolume(AudioManager.STREAM_MUSIC) ?: 15 }.getOrDefault(15)
        val curVol = runCatching { audio?.getStreamVolume(AudioManager.STREAM_MUSIC) ?: 8 }.getOrDefault(8)
        val volPct = if (maxVol > 0) (curVol * 100) / maxVol else 50
        val muted = curVol == 0

        val outputs = queryAudioOutputs()
        val activeName = outputs.firstOrNull { it.isActive }?.name
            ?: outputs.firstOrNull()?.name
            ?: "Loa điện thoại"

        return SystemStatusSnapshot(
            clockText = timeFmt.format(now),
            dateText = dateFmt.format(now),
            batteryPercent = battPct,
            isCharging = charging,
            wifiConnected = wifiConnected,
            wifiName = if (wifiConnected) "Wi-Fi" else "Ngoại tuyến",
            volumePercent = volPct,
            isMuted = muted,
            bluetoothOn = bluetoothOn,
            audioOutputs = outputs,
            activeAudioOutputName = activeName,
        )
    }

    private fun queryAudioOutputs(): List<AudioOutputDevice> {
        val raw = runCatching {
            audio?.getDevices(AudioManager.GET_DEVICES_OUTPUTS)?.toList().orEmpty()
        }.getOrDefault(emptyList())

        val supportedTypes = setOf(
            AudioDeviceInfo.TYPE_BUILTIN_SPEAKER,
            AudioDeviceInfo.TYPE_HDMI,
            AudioDeviceInfo.TYPE_HDMI_ARC,
            AudioDeviceInfo.TYPE_HDMI_EARC,
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
            AudioDeviceInfo.TYPE_BLE_HEADSET,
            AudioDeviceInfo.TYPE_BLE_SPEAKER,
            AudioDeviceInfo.TYPE_USB_DEVICE,
            AudioDeviceInfo.TYPE_USB_HEADSET,
            AudioDeviceInfo.TYPE_WIRED_HEADSET,
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
        )

        val seen = LinkedHashSet<String>()
        val candidates = raw.filter { it.type in supportedTypes }.mapNotNull { dev ->
            val addr = runCatching { dev.address }.getOrDefault("").orEmpty()
            val key = "${dev.type}:$addr"
            if (!seen.add(key)) return@mapNotNull null
            val (name, sub) = describeOutput(dev)
            AudioOutputDevice(
                id = dev.id,
                type = dev.type,
                address = addr,
                name = name,
                subtitle = sub,
                isActive = false,
            )
        }

        if (candidates.isEmpty()) return emptyList()

        val preferred = runCatching { preferredAudioOutputProvider() }.getOrNull()
        val activeIdx = when {
            preferred != null -> candidates.indexOfFirst {
                it.type == preferred.first && (preferred.second.isEmpty() || it.address == preferred.second)
            }.takeIf { it >= 0 }
            else -> null
        } ?: candidates.indexOfFirst {
            it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                it.type == AudioDeviceInfo.TYPE_BLE_HEADSET ||
                it.type == AudioDeviceInfo.TYPE_BLE_SPEAKER ||
                it.type == AudioDeviceInfo.TYPE_USB_HEADSET ||
                it.type == AudioDeviceInfo.TYPE_USB_DEVICE ||
                it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
                it.type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES ||
                it.type == AudioDeviceInfo.TYPE_HDMI ||
                it.type == AudioDeviceInfo.TYPE_HDMI_ARC ||
                it.type == AudioDeviceInfo.TYPE_HDMI_EARC
        }.takeIf { it >= 0 } ?: 0

        return candidates.mapIndexed { idx, item -> item.copy(isActive = idx == activeIdx) }
    }

    private fun describeOutput(dev: AudioDeviceInfo): Pair<String, String> {
        val product = dev.productName?.toString()?.trim().orEmpty()
        return when (dev.type) {
            AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> "Loa điện thoại" to "Loa tích hợp"
            AudioDeviceInfo.TYPE_HDMI,
            AudioDeviceInfo.TYPE_HDMI_ARC,
            AudioDeviceInfo.TYPE_HDMI_EARC -> {
                val label = if (product.isNotEmpty() && !product.equals("SM-F731B", ignoreCase = true)) product else "Màn hình ngoài (HDMI)"
                label to "HDMI / DisplayPort"
            }
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
            AudioDeviceInfo.TYPE_BLE_HEADSET,
            AudioDeviceInfo.TYPE_BLE_SPEAKER -> (product.ifEmpty { "Thiết bị Bluetooth" }) to "Bluetooth Audio"
            AudioDeviceInfo.TYPE_USB_DEVICE,
            AudioDeviceInfo.TYPE_USB_HEADSET -> (product.ifEmpty { "Âm thanh USB" }) to "USB Audio"
            AudioDeviceInfo.TYPE_WIRED_HEADSET,
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES -> (product.ifEmpty { "Tai nghe có dây" }) to "Jack 3.5mm"
            else -> (product.ifEmpty { "Thiết bị âm thanh" }) to "Đầu ra"
        }
    }

    fun setVolumePercent(percent: Int) {
        runCatching {
            val maxVol = audio?.getStreamMaxVolume(AudioManager.STREAM_MUSIC) ?: return
            val target = ((percent.coerceIn(0, 100) * maxVol) / 100f).toInt().coerceIn(0, maxVol)
            audio.setStreamVolume(AudioManager.STREAM_MUSIC, target, 0)
        }
    }

    fun toggleMute() {
        runCatching {
            val cur = audio?.getStreamVolume(AudioManager.STREAM_MUSIC) ?: return
            val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
            audio.setStreamVolume(AudioManager.STREAM_MUSIC, if (cur > 0) 0 else (max / 2).coerceAtLeast(1), 0)
        }
    }

    fun openWifiSettings() {
        runCatching {
            appCtx.startActivity(
                Intent(Settings.Panel.ACTION_INTERNET_CONNECTIVITY)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }.onFailure {
            runCatching {
                appCtx.startActivity(
                    Intent(Settings.ACTION_WIFI_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }
        }
    }

    fun openBluetoothSettings() {
        runCatching {
            appCtx.startActivity(
                Intent(Settings.ACTION_BLUETOOTH_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }
    }
}
