/*
 * Copyright (C) 2026 The MosaicOS Project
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

package com.android.bluetooth.audio_util;

import android.media.AudioAttributes;
import android.media.AudioDeviceAttributes;
import android.media.AudioDeviceVolumeManager;
import android.media.AudioManager;
import android.media.VolumeInfo;

import java.util.List;

/** Conversions between Android stream indexes and Bluetooth profile volume units. */
public final class VolumeScaling {
    // The framework range broadcast is hidden from the Bluetooth module SDK.
    public static final String ACTION_MAX_CHANGED = "android.media.MAX_CHANGED_ACTION";
    public static final int HFP_MAX_GAIN = 15;

    private VolumeScaling() {}

    public static int scale(int index, int sourceMax, int targetMax) {
        return scale(index, sourceMax, targetMax, true);
    }

    public static int scaleDown(int index, int sourceMax, int targetMax) {
        return scale(index, sourceMax, targetMax, false);
    }

    private static int scale(int index, int sourceMax, int targetMax, boolean roundToNearest) {
        if (sourceMax <= 0 || targetMax <= 0) {
            return 0;
        }
        long numerator = (long) Math.max(0, Math.min(index, sourceMax)) * targetMax;
        return (int) ((numerator + (roundToNearest ? sourceMax / 2 : 0)) / sourceMax);
    }

    public static int current(AudioManager audio, AudioDeviceVolumeManager volumes, int stream,
            int targetMax) {
        int type = stream == AudioManager.STREAM_BLUETOOTH_SCO
                ? AudioManager.STREAM_VOICE_CALL : stream;
        AudioAttributes attributes =
                new AudioAttributes.Builder().setLegacyStreamType(type).build();
        List<AudioDeviceAttributes> devices = audio.getDevicesForAttributes(attributes);
        if (devices.isEmpty() || volumes == null) return 0;

        VolumeInfo request = new VolumeInfo.Builder(type).build();
        int level = targetMax;
        for (AudioDeviceAttributes device : devices) {
            VolumeInfo value = volumes.getDeviceVolume(request, device);
            if (value == null || !value.hasStreamType() || value.getStreamType() != type
                    || value.isMuted()
                    || value.getMaxVolumeIndex() != audio.getStreamMaxVolume(type)) {
                return 0;
            }
            int deviceLevel = scale(value.getVolumeIndex(), value.getMaxVolumeIndex(), targetMax);
            level = Math.min(level, deviceLevel);
        }
        return level;
    }
}
