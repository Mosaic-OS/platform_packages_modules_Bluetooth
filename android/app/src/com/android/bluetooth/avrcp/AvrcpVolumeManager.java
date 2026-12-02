/*
 * Copyright (C) 2018 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.android.bluetooth.avrcp;

import android.annotation.NonNull;
import android.annotation.Nullable;
import android.bluetooth.BluetoothDevice;
import android.media.AudioDeviceAttributes;
import android.media.AudioDeviceCallback;
import android.media.AudioDeviceInfo;
import android.media.AudioDeviceVolumeManager;
import android.media.AudioManager;
import android.media.VolumeInfo;
import android.os.SystemProperties;
import android.provider.Settings;
import android.util.Log;

import com.android.bluetooth.BluetoothEventLogger;
import com.android.bluetooth.Utils;
import com.android.bluetooth.audio_util.VolumeScaling;
import com.android.bluetooth.btservice.AdapterService;
import com.android.bluetooth.storage.BluetoothStorageManager;
import com.android.internal.annotations.VisibleForTesting;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;

/**
 * Handles volume changes from or to the remote device or system.
 *
 * <p>{@link AudioManager#setDeviceVolumeBehavior} is used to inform Media Framework of the current
 * active {@link BluetoothDevice} and its absolute volume support.
 *
 * <p>When absolute volume is supported, the volume should be synced between Media framework and the
 * remote device. Otherwise, only system volume is used.
 *
 * <p>AVRCP volume ranges from 0 to 127 which might not correspond to the system volume. As such,
 * volume sent to either Media Framework or remote device is converted accordingly.
 *
 * <p>Remembered indexes retain the maximum in effect when they were saved.
 */
class AvrcpVolumeManager extends AudioDeviceCallback {
    private static final String TAG = AvrcpVolumeManager.class.getSimpleName();

    // All volumes are stored at system volume values, not AVRCP values
    private static final String VOLUME_CHANGE_LOG_TITLE = "BTAudio Volume Events";

    private static final String CONFIG_SAFE_MEDIA_VOLUME_PROP =
            "bluetooth.avrcp.target.safe_media_volume.config";

    @VisibleForTesting static final int AVRCP_MAX_VOL = 127;
    private static final int VOLUME_CHANGE_LOGGER_SIZE = 30;
    private final int mSafeMediaVolume;
    private final int mDefaultMaxVolume;
    private int mLastMusicMax;

    private int mCurrentSystemVolume = -1;

    private final BluetoothEventLogger mVolumeEventLogger =
            new BluetoothEventLogger(VOLUME_CHANGE_LOGGER_SIZE, VOLUME_CHANGE_LOG_TITLE);

    private final AudioManager mAudioManager;
    private final AdapterService mAdapterService;
    private final BluetoothStorageManager mStorage;
    private final AvrcpNativeInterface mNativeInterface;

    // Absolute volume support map.
    final HashMap<BluetoothDevice, Boolean> mDeviceMap = new HashMap<>();

    BluetoothDevice mCurrentDevice = null;

    private int musicMax() {
        return Math.max(0, mAudioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC));
    }

    private int safeVolume(int index, int max) {
        int limit = mSafeMediaVolume == -1 ? max
                : VolumeScaling.scaleDown(mSafeMediaVolume,
                        mDefaultMaxVolume > 0 ? mDefaultMaxVolume : max, max);
        return Math.max(0, Math.min(index, limit));
    }

    private int rememberedVolume(BluetoothDevice device, int max) {
        return safeVolume(mStorage.getAvrcpVolume(device, max / 2, max), max);
    }

    synchronized int getRememberedVolume(BluetoothDevice device) {
        return rememberedVolume(device, musicMax());
    }

    /**
     * Informs {@link AudioManager} that a new {@link BluetoothDevice} has been connected and is the
     * new desired audio output.
     *
     * <p>If AVRCP absolute volume is supported, this will also send the saved or new volume to the
     * remote device.
     *
     * <p>Absolute volume support is conditional to its presence in the {@code mDeviceMap}.
     */
    private void switchVolumeDevice(@NonNull BluetoothDevice device) {
        // Inform the audio manager that the device has changed
        d("switchVolumeDevice: Set Absolute volume support to " + mDeviceMap.get(device));
        final AudioDeviceAttributes deviceAttributes =
                new AudioDeviceAttributes(
                        AudioDeviceAttributes.ROLE_OUTPUT,
                        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
                        device.getAddress());
        final int deviceVolumeBehavior =
                mDeviceMap.get(device)
                        ? AudioManager.DEVICE_VOLUME_BEHAVIOR_ABSOLUTE
                        : AudioManager.DEVICE_VOLUME_BEHAVIOR_VARIABLE;

        CompletableFuture.runAsync(
                        () ->
                                mAudioManager.setDeviceVolumeBehavior(
                                        deviceAttributes, deviceVolumeBehavior),
                        Utils.BackgroundExecutor)
                .exceptionally(
                        e -> {
                            Log.e(TAG, "switchVolumeDevice has thrown an Exception", e);
                            return null;
                        });

        // Get the current system volume and try to get the preference volume
        int max = musicMax();
        int savedVolume = rememberedVolume(device, max);

        d("switchVolumeDevice: savedVolume=" + savedVolume);

        // If absolute volume for the device is supported, set the volume for the device
        if (mDeviceMap.get(device)) {
            int avrcpVolume = VolumeScaling.scale(savedVolume, max, AVRCP_MAX_VOL);
            mVolumeEventLogger.logd(
                    TAG, "switchVolumeDevice: Updating device volume: avrcpVolume=" + avrcpVolume);
            mNativeInterface.sendVolumeChanged(device, avrcpVolume);
        }
    }

    AvrcpVolumeManager(
            AdapterService adapterService,
            BluetoothStorageManager storage,
            AvrcpNativeInterface nativeInterface) {
        this(adapterService, storage, nativeInterface,
                Settings.Global.getInt(
                        adapterService.getContentResolver(), "default_max_music_volume", 0),
                SystemProperties.getInt(CONFIG_SAFE_MEDIA_VOLUME_PROP, -1));
    }

    @VisibleForTesting
    AvrcpVolumeManager(AdapterService adapterService, BluetoothStorageManager storage,
            AvrcpNativeInterface nativeInterface, int defaultMax, int safeMediaVolume) {
        mAdapterService = adapterService;
        mStorage = storage;
        mAudioManager = mAdapterService.getSystemService(AudioManager.class);
        mNativeInterface = nativeInterface;
        mLastMusicMax = musicMax();
        mDefaultMaxVolume = Math.max(0, defaultMax);
        mSafeMediaVolume = safeMediaVolume;
        mStorage.migrateAvrcpVolumeMax(mDefaultMaxVolume);

        mAudioManager.registerAudioDeviceCallback(this, null);
    }

    private void storeVolumeForDevice(BluetoothDevice device, int index, int max) {
        mCurrentSystemVolume = index;
        if (max > 0 && mAdapterService.getBondState(device) == BluetoothDevice.BOND_BONDED) {
            mStorage.setAvrcpVolume(device, safeVolume(index, max), max);
        }
    }

    synchronized void setVolume(@NonNull BluetoothDevice device, int avrcpVolume) {
        int max = musicMax();
        if (max == 0) return;
        int index = VolumeScaling.scale(avrcpVolume, AVRCP_MAX_VOL, max);
        int saved = mStorage.getAvrcpVolume(device, -1, max);
        mAudioManager.setStreamVolume(AudioManager.STREAM_MUSIC, index,
                (index != saved ? AudioManager.FLAG_SHOW_UI : 0)
                        | AudioManager.FLAG_BLUETOOTH_ABS_VOLUME);
        storeVolumeForDevice(device, index, max);
    }

    @Nullable
    private VolumeInfo deviceVolume(BluetoothDevice device, boolean contextual) {
        AudioDeviceAttributes attributes = new AudioDeviceAttributes(
                AudioDeviceAttributes.ROLE_OUTPUT, AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
                device.getAddress());
        VolumeInfo request = contextual
                ? new VolumeInfo.Builder(AudioManager.USE_DEFAULT_STREAM_TYPE)
                        .setMinVolumeIndex(0).setMaxVolumeIndex(AVRCP_MAX_VOL).build()
                : new VolumeInfo.Builder(AudioManager.STREAM_MUSIC).build();
        AudioDeviceVolumeManager volumes =
                mAdapterService.getSystemService(AudioDeviceVolumeManager.class);
        return volumes == null ? null : volumes.getDeviceVolume(request, attributes);
    }

    synchronized void storeCurrentVolume(BluetoothDevice device) {
        VolumeInfo volume = deviceVolume(device, false);
        int max = musicMax();
        if (max > 0 && volume != null && volume.hasStreamType()
                && volume.getStreamType() == AudioManager.STREAM_MUSIC
                && volume.getVolumeIndex() >= 0 && volume.getMaxVolumeIndex() == max) {
            storeVolumeForDevice(device, volume.isMuted() ? 0 : volume.getVolumeIndex(), max);
        }
    }

    private void sendCurrentVolume(BluetoothDevice device, int requested, boolean remember) {
        VolumeInfo volume = deviceVolume(device, true);
        int max = musicMax();
        if (max <= 0 || volume == null || !volume.hasStreamType()
                || volume.getStreamType() != AudioManager.STREAM_MUSIC
                || volume.getMaxVolumeIndex() != max || volume.getVolumeIndex() < 0) {
            return;
        }
        int index = volume.isMuted() ? 0 : Math.min(volume.getVolumeIndex(), max);
        // An untagged broker message may outlive the stream range that produced it.
        if (requested > 0 && requested < index) return;
        boolean matches = requested == index;
        if (requested <= 0) index = 0;
        if (remember && matches && max == mDefaultMaxVolume
                && index == mStorage.getAvrcpVolume(device, -1, max)) {
            return;
        }
        int wire = VolumeScaling.scale(index, max, AVRCP_MAX_VOL);
        mVolumeEventLogger.logd(TAG, "Sending AVRCP volume " + wire + " for " + index + "/" + max);
        mCurrentSystemVolume = index;
        mNativeInterface.sendVolumeChanged(device, wire);
        if (remember && matches) storeVolumeForDevice(device, index, max);
    }

    synchronized void sendVolumeChanged(@NonNull BluetoothDevice device, int deviceVolume) {
        sendCurrentVolume(device, deviceVolume, true);
    }

    synchronized void onRangeChanged() {
        int max = musicMax();
        if (max == mLastMusicMax) return;
        mLastMusicMax = max;
        if (Boolean.TRUE.equals(mDeviceMap.get(mCurrentDevice))) {
            sendCurrentVolume(mCurrentDevice, Integer.MAX_VALUE, false);
        }
    }

    /** Returns whether absolute volume is supported by {@code device}. */
    synchronized boolean getAbsoluteVolumeSupported(BluetoothDevice device) {
        return Boolean.TRUE.equals(mDeviceMap.get(device));
    }

    /**
     * Callback from Media Framework to indicate new audio device was added.
     *
     * <p>Checks if the current active device is in the {@code addedDevices} list in order to inform
     * {@link AudioManager} to take it as selected audio output. See {@link #switchVolumeDevice}.
     *
     * <p>If the remote device absolute volume support hasn't been established yet or if the current
     * active device is not in the {@code addedDevices} list, this doesn't inform {@link
     * AudioManager}. See {@link #deviceConnected} and {@link #volumeDeviceSwitched}.
     */
    @Override
    public synchronized void onAudioDevicesAdded(AudioDeviceInfo[] addedDevices) {
        if (mCurrentDevice == null) {
            d("onAudioDevicesAdded: Not expecting device changed");
            return;
        }

        boolean foundDevice = false;
        d("onAudioDevicesAdded: size: " + addedDevices.length);
        for (int i = 0; i < addedDevices.length; i++) {
            d("onAudioDevicesAdded: address=" + addedDevices[i].getAddress());
            if (addedDevices[i].getType() == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP
                    && Objects.equals(addedDevices[i].getAddress(), mCurrentDevice.getAddress())) {
                foundDevice = true;
                break;
            }
        }

        if (!foundDevice) {
            d("Didn't find deferred device in list: device=" + mCurrentDevice);
            return;
        }

        // A2DP can sometimes connect and set a device to active before AVRCP has determined if the
        // device supports absolute volume. Defer switching the device until AVRCP returns the
        // info.
        if (!mDeviceMap.containsKey(mCurrentDevice)) {
            Log.w(TAG, "onAudioDevicesAdded: Device isn't connected: " + mCurrentDevice);
            return;
        }

        switchVolumeDevice(mCurrentDevice);
    }

    /**
     * Stores absolute volume support for {@code device}. If the current active device is the same
     * as {@code device}, calls {@link #switchVolumeDevice}.
     */
    synchronized void deviceConnected(@NonNull BluetoothDevice device, boolean absoluteVolume) {
        d("deviceConnected: device=" + device + " absoluteVolume=" + absoluteVolume);

        mDeviceMap.put(device, absoluteVolume);

        // AVRCP features lookup has completed after the device became active. Switch to the new
        // device now.
        if (device.equals(mCurrentDevice)) {
            switchVolumeDevice(device);
        }
    }

    /**
     * Called when the A2DP active device changed, this will call {@link #switchVolumeDevice} if we
     * already know the absolute volume support of {@code device}.
     */
    synchronized void volumeDeviceSwitched(@Nullable BluetoothDevice device) {
        d("volumeDeviceSwitched: mCurrentDevice=" + mCurrentDevice + " device=" + device);

        if (Objects.equals(device, mCurrentDevice)) {
            return;
        }

        mCurrentDevice = device;
        if (!mDeviceMap.containsKey(device)) {
            // Wait until AudioManager informs us that the new device is connected
            return;
        }
        switchVolumeDevice(device);
    }

    synchronized void deviceDisconnected(@NonNull BluetoothDevice device) {
        d("deviceDisconnected: device=" + device);
        mDeviceMap.remove(device);
    }

    /** Cleans up and unregisters any registered callbacks. */
    void cleanup() {
        mAudioManager.unregisterAudioDeviceCallback(this);
    }

    public synchronized void dump(StringBuilder sb) {
        sb.append("AvrcpVolumeManager:\n");
        sb.append("  mCurrentDevice: ").append(mCurrentDevice).append("\n");
        sb.append("  Current System Volume: ").append(mCurrentSystemVolume).append("\n");
        sb.append("  Device Absolute Volume Map:\n");
        for (Map.Entry<BluetoothDevice, Boolean> entry : mDeviceMap.entrySet()) {
            sb.append(entry.getKey()).append(": ").append(entry.getValue()).append("\n");
        }

        StringBuilder tempBuilder = new StringBuilder();
        mVolumeEventLogger.dump(tempBuilder);
        // Tab volume event logs over by two spaces
        sb.append(tempBuilder.toString().replaceAll("(?m)^", "  "));
        sb.append("\n");
    }

    static void d(String msg) {
        Log.d(TAG, msg);
    }
}
