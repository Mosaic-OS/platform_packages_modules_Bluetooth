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

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;

import android.media.AudioDeviceAttributes;
import android.media.AudioDeviceInfo;
import android.media.AudioDeviceVolumeManager;
import android.media.AudioManager;
import android.media.VolumeInfo;

import java.util.List;

/** Supplies one routed volume snapshot from a profile test's mock AudioManager. */
public final class VolumeTestUtils {
    private VolumeTestUtils() {}

    public static void mockRoutedVolume(AudioManager audio, AudioDeviceVolumeManager volumes) {
        AudioDeviceAttributes device = new AudioDeviceAttributes(
                AudioDeviceAttributes.ROLE_OUTPUT, AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, "");
        doReturn(List.of(device)).when(audio).getDevicesForAttributes(any());
        doAnswer(invocation -> {
            VolumeInfo request = invocation.getArgument(0);
            int stream = request.getStreamType();
            int max = Math.max(0, audio.getStreamMaxVolume(stream));
            int index = Math.max(0, Math.min(audio.getStreamVolume(stream), max));
            return new VolumeInfo.Builder(stream)
                    .setMinVolumeIndex(0).setMaxVolumeIndex(max).setVolumeIndex(index).build();
        }).when(volumes).getDeviceVolume(any(), any());
    }
}
