package com.lix.app.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.lix.app.domain.port.AudioRoutingPort

/**
 * Owns Android communication audio mode, AudioFocus pause/resume (e.g. incoming phone calls),
 * and live Bluetooth/headset hot-swap routing via [AudioDeviceCallback].
 */
class AudioSessionCoordinator(context: Context) : AudioRoutingPort {
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val mainHandler = Handler(Looper.getMainLooper())
    private val routingLock = Any()

    private var focusRequest: AudioFocusRequest? = null
    private var deviceCallback: AudioDeviceCallback? = null
    private var preferSpeakerphone: Boolean = true
    private var forceBuiltInSpeaker: Boolean = false
    private var acquired = false

    override fun acquire(
        useSpeakerphone: Boolean,
        onFocusPaused: () -> Unit,
        onFocusResumed: () -> Unit,
    ) {
        synchronized(routingLock) {
            preferSpeakerphone = useSpeakerphone
            forceBuiltInSpeaker = false
            if (!acquired) {
                val attributes = AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()

                val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE)
                    .setAudioAttributes(attributes)
                    .setOnAudioFocusChangeListener { change ->
                        when (change) {
                            AudioManager.AUDIOFOCUS_LOSS,
                            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT,
                            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK,
                            -> {
                                Log.i(TAG, "Audio focus lost/paused (change=$change)")
                                onFocusPaused()
                            }

                            AudioManager.AUDIOFOCUS_GAIN -> {
                                Log.i(TAG, "Audio focus regained")
                                synchronized(routingLock) {
                                    if (acquired) {
                                        applyRoutingLocked()
                                    }
                                }
                                onFocusResumed()
                            }
                        }
                    }
                    .build()

                val focusResult = audioManager.requestAudioFocus(request)
                if (focusResult != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
                    Log.w(TAG, "Audio focus request not granted (result=$focusResult)")
                }
                focusRequest = request
                audioManager.mode = AudioManager.MODE_IN_COMMUNICATION
                registerDeviceHotSwapCallbackLocked()
                acquired = true
            }
            applyRoutingLocked()
        }
    }

    override fun setSpeakerphone(enabled: Boolean) {
        synchronized(routingLock) {
            preferSpeakerphone = enabled
            forceBuiltInSpeaker = enabled
            if (acquired) {
                applyRoutingLocked()
            }
        }
    }

    override fun release() {
        synchronized(routingLock) {
            if (!acquired) return
            unregisterDeviceHotSwapCallbackLocked()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                audioManager.clearCommunicationDevice()
            } else {
                // API 29-30 fallback before setCommunicationDevice/clearCommunicationDevice existed.
                @Suppress("DEPRECATION")
                audioManager.isSpeakerphoneOn = false
            }
            audioManager.mode = AudioManager.MODE_NORMAL
            focusRequest?.let { audioManager.abandonAudioFocusRequest(it) }
            focusRequest = null
            forceBuiltInSpeaker = false
            acquired = false
        }
    }

    private fun registerDeviceHotSwapCallbackLocked() {
        if (deviceCallback != null) return
        val callback = object : AudioDeviceCallback() {
            override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) {
                synchronized(routingLock) {
                    if (acquired && addedDevices.any { it.isExternalHeadset() }) {
                        Log.i(TAG, "External headset connected mid-call; routing to headset")
                        forceBuiltInSpeaker = false
                        applyRoutingLocked()
                    }
                }
            }

            override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) {
                synchronized(routingLock) {
                    if (acquired && removedDevices.any { it.isExternalHeadset() }) {
                        Log.i(TAG, "External headset disconnected mid-call; restoring preferred route")
                        forceBuiltInSpeaker = false
                        applyRoutingLocked()
                    }
                }
            }
        }
        deviceCallback = callback
        audioManager.registerAudioDeviceCallback(callback, mainHandler)
    }

    private fun unregisterDeviceHotSwapCallbackLocked() {
        deviceCallback?.let { audioManager.unregisterAudioDeviceCallback(it) }
        deviceCallback = null
    }

    private fun applyRoutingLocked() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val devices = audioManager.availableCommunicationDevices
            val externalHeadset = devices.firstOrNull { it.isExternalHeadset() }
            val targetDevice = when {
                externalHeadset != null && !forceBuiltInSpeaker -> externalHeadset
                preferSpeakerphone -> devices.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
                else -> devices.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_EARPIECE }
            }
            if (targetDevice != null) {
                val ok = audioManager.setCommunicationDevice(targetDevice)
                if (!ok) {
                    Log.w(TAG, "Failed to route communication audio to device type=${targetDevice.type}")
                }
            }
        } else {
            // API 29-30 fallback before setCommunicationDevice existed.
            @Suppress("DEPRECATION")
            audioManager.isSpeakerphoneOn = preferSpeakerphone
        }
    }

    private fun AudioDeviceInfo.isExternalHeadset(): Boolean {
        val isBleHeadset = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            type == AudioDeviceInfo.TYPE_BLE_HEADSET
        return isBleHeadset ||
            type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
            type == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
            type == AudioDeviceInfo.TYPE_USB_HEADSET
    }

    companion object {
        private const val TAG = "AudioSessionCoordinator"
    }
}
