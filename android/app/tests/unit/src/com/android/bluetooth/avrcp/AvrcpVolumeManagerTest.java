/*
 * Copyright (C) 2023 The Android Open Source Project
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

import static com.android.bluetooth.TestUtils.getTestDevice;
import static com.android.bluetooth.TestUtils.mockGetSystemService;
import static com.android.bluetooth.avrcp.AvrcpVolumeManager.AVRCP_MAX_VOL;

import static com.google.common.truth.Truth.assertThat;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;

import android.bluetooth.BluetoothDevice;
import android.media.AudioDeviceVolumeManager;
import android.media.AudioManager;
import android.media.VolumeInfo;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.filters.SmallTest;

import com.android.bluetooth.btservice.AdapterService;
import com.android.bluetooth.storage.BluetoothStorageManager;
import com.android.tests.bluetooth.MockitoRule;

import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.Mock;

/** Test cases for {@link AvrcpVolumeManager}. */
@SmallTest
@RunWith(AndroidJUnit4.class)
public class AvrcpVolumeManagerTest {
    @Rule public final MockitoRule mMockitoRule = new MockitoRule();

    @Mock private BluetoothStorageManager mStorage;
    @Mock private AvrcpNativeInterface mNativeInterface;
    @Mock private AdapterService mAdapterService;
    @Mock private AudioManager mAudioManager;
    @Mock private AudioDeviceVolumeManager mDeviceVolumes;

    private static final int TEST_DEVICE_MAX_VOLUME = 25;

    private final BluetoothDevice mDevice = getTestDevice(40);

    private AvrcpVolumeManager mAvrcpVolumeManager;

    @Before
    public void setUp() {
        doReturn(TEST_DEVICE_MAX_VOLUME)
                .when(mAudioManager)
                .getStreamMaxVolume(AudioManager.STREAM_MUSIC);
        mockGetSystemService(mAdapterService, AudioDeviceVolumeManager.class, mDeviceVolumes);
        mockGetSystemService(mAdapterService, AudioManager.class, mAudioManager);
        mAvrcpVolumeManager = new AvrcpVolumeManager(
                mAdapterService, mStorage, mNativeInterface, TEST_DEVICE_MAX_VOLUME, -1);
    }

    private void setLiveVolume(int index, int max) {
        doReturn(max).when(mAudioManager).getStreamMaxVolume(AudioManager.STREAM_MUSIC);
        VolumeInfo volume = new VolumeInfo.Builder(AudioManager.STREAM_MUSIC)
                .setVolumeIndex(index).setMinVolumeIndex(0).setMaxVolumeIndex(max).build();
        doReturn(volume).when(mDeviceVolumes).getDeviceVolume(any(), any());
    }

    @Test
    public void usesCurrentRangeBeforeBroadcastAndBoundsQueuedIndex() {
        setLiveVolume(81, 100);
        mAvrcpVolumeManager.sendVolumeChanged(mDevice, 81);
        verify(mNativeInterface).sendVolumeChanged(mDevice, 103);
        setLiveVolume(20, 25);
        mAvrcpVolumeManager.sendVolumeChanged(mDevice, 81);
        verify(mNativeInterface).sendVolumeChanged(mDevice, 102);
        mAvrcpVolumeManager.sendVolumeChanged(mDevice, -1);
        verify(mNativeInterface).sendVolumeChanged(mDevice, 0);
    }

    @Test
    public void newDeviceAndSafeVolumeUseCurrentRange() {
        setLiveVolume(100, 100);
        doReturn(50).when(mStorage).getAvrcpVolume(mDevice, 50, 100);
        assertThat(mAvrcpVolumeManager.getRememberedVolume(mDevice)).isEqualTo(50);
        AvrcpVolumeManager capped =
                new AvrcpVolumeManager(mAdapterService, mStorage, mNativeInterface, 25, 8);
        assertThat(capped.getRememberedVolume(mDevice)).isEqualTo(32);
        doReturn(BluetoothDevice.BOND_BONDED).when(mAdapterService).getBondState(mDevice);
        capped.sendVolumeChanged(mDevice, 100);
        verify(mStorage).setAvrcpVolume(mDevice, 32, 100);
        capped.cleanup();
    }

    @Test
    public void safeVolumeCapRoundsDownBetweenSteps() {
        doReturn(99).when(mAudioManager).getStreamMaxVolume(AudioManager.STREAM_MUSIC);
        doReturn(99).when(mStorage).getAvrcpVolume(mDevice, 49, 99);
        AvrcpVolumeManager capped =
                new AvrcpVolumeManager(mAdapterService, mStorage, mNativeInterface, 25, 8);
        assertThat(capped.getRememberedVolume(mDevice)).isEqualTo(31);
        capped.cleanup();
    }

    @Test
    public void dump() {
        StringBuilder sb = new StringBuilder();
        mAvrcpVolumeManager.dump(sb);

        assertThat(sb.toString()).isNotEmpty();
    }

    @Test
    public void sendVolumeChanged() {
        setLiveVolume(TEST_DEVICE_MAX_VOLUME, TEST_DEVICE_MAX_VOLUME);
        mAvrcpVolumeManager.sendVolumeChanged(mDevice, TEST_DEVICE_MAX_VOLUME);
        verify(mNativeInterface).sendVolumeChanged(mDevice, AVRCP_MAX_VOL);
    }

    @Test
    public void setVolume() {
        mAvrcpVolumeManager.setVolume(mDevice, AVRCP_MAX_VOL);
        verify(mAudioManager)
                .setStreamVolume(
                        eq(AudioManager.STREAM_MUSIC), eq(TEST_DEVICE_MAX_VOLUME), anyInt());
    }

    @Test
    public void switchVolumeDevice() throws InterruptedException {
        mAvrcpVolumeManager.volumeDeviceSwitched(mDevice);
        mAvrcpVolumeManager.deviceConnected(mDevice, true);

        // verify whether switchVolumeDevice is called by checking
        // mAudioManager.setDeviceVolumeBehavior().
        // Since it's done in an async thread, we need to add a timeout to await completion
        verify(mAudioManager, timeout(1_000)).setDeviceVolumeBehavior(any(), anyInt());
    }

    @Test
    public void switchVolumeDevice_reverseEventOrder() throws InterruptedException {
        mAvrcpVolumeManager.deviceConnected(mDevice, true);
        mAvrcpVolumeManager.volumeDeviceSwitched(mDevice);

        // verify whether switchVolumeDevice is called by checking
        // mAudioManager.setDeviceVolumeBehavior().
        // Since it's done in an async thread, we need to add a timeout to await completion
        verify(mAudioManager, timeout(1_000)).setDeviceVolumeBehavior(any(), anyInt());
    }
}
