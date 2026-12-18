/*
 * Copyright (C) 2022 The Android Open Source Project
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

package com.android.bluetooth.opp;

import static com.android.bluetooth.TestUtils.mockGetBluetoothManager;
import static com.android.bluetooth.TestUtils.mockGetSystemService;

import static com.google.common.truth.Truth.assertThat;

import static org.junit.Assert.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doCallRealMethod;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import android.app.NotificationManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Environment;
import android.os.Handler;
import android.os.PowerManager;

import androidx.test.platform.app.InstrumentationRegistry;

import com.android.bluetooth.BluetoothMethodProxy;
import com.android.bluetooth.obex.BluetoothObexTransport;
import com.android.obex.HeaderSet;
import com.android.obex.Operation;
import com.android.obex.ResponseCodes;
import com.android.tests.bluetooth.BluetoothTestRunner;
import com.android.tests.bluetooth.MockitoRule;

import org.junit.After;
import org.junit.Assume;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.Mock;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.List;
import java.util.Map;

/** Test cases for {@link BluetoothOppObexServerSession}. */
@RunWith(BluetoothTestRunner.class)
public class BluetoothOppObexServerSessionTest {
    @Rule public final MockitoRule mMockitoRule = new MockitoRule();

    @Mock BluetoothMethodProxy mMethodProxy;
    @Mock BluetoothObexTransport mTransport;
    @Mock BluetoothOppService mBluetoothOppService;
    @Mock Operation mOperation;
    @Mock Context mMockContext;

    private static final String TEST_PREF = "OppObexServer";
    private static final Map<String, String> MIME_BY_EXTENSION =
            Map.of("apk", "application/vnd.android.package-archive");

    private final Context mContext = InstrumentationRegistry.getInstrumentation().getContext();
    private final PowerManager mPowerManager = mContext.getSystemService(PowerManager.class);

    private BluetoothOppObexServerSession mServerSession;
    private SharedPreferences mPrefs;

    @Before
    public void setUp() throws IOException {
        mPrefs = mContext.getSharedPreferences(TEST_PREF, Context.MODE_PRIVATE);
        mPrefs.edit().clear().apply();

        mockGetSystemService(mMockContext, NotificationManager.class);
        mockGetSystemService(mMockContext, PowerManager.class, mPowerManager);
        mockGetBluetoothManager(mMockContext);

        doReturn(mContext.getContentResolver()).when(mMockContext).getContentResolver();
        doReturn(mPrefs).when(mMockContext).getSharedPreferences(anyString(), anyInt());

        // to control the mServerSession.mSession
        InputStream input = mock(InputStream.class);
        OutputStream output = mock(OutputStream.class);
        doReturn(-1).when(input).read();
        doReturn(input).when(mTransport).openInputStream();
        doReturn(output).when(mTransport).openOutputStream();

        BluetoothMethodProxy.setInstanceForTesting(mMethodProxy);

        mServerSession =
                new BluetoothOppObexServerSession(mMockContext, mTransport, mBluetoothOppService);
    }

    @After
    public void tearDown() {
        mPrefs.edit().clear().apply();
        mContext.deleteSharedPreferences(TEST_PREF);
        BluetoothMethodProxy.setInstanceForTesting(null);
    }

    @Test
    public void unblock() {
        assertThat(mServerSession.mServerBlocking).isTrue();
        mServerSession.unblock();
        assertThat(mServerSession.mServerBlocking).isFalse();
    }

    @Test
    public void preStart_thenStart_thenStop_flowWorksCorrectly() {
        Handler handler = mock(Handler.class);
        assertThat(mServerSession.mSession).isNull();
        assertThat(mServerSession.mCallback).isNull();
        mServerSession.preStart();
        assertThat(mServerSession.mSession).isNotNull();
        assertThat(mServerSession.mCallback).isNull();
        mServerSession.start(handler, 0);
        assertThat(mServerSession.mSession).isNotNull();
        assertThat(mServerSession.mCallback).isEqualTo(handler);
        mServerSession.stop();
        assertThat(mServerSession.mSession).isNull();
        assertThat(mServerSession.mCallback).isNull();
    }

    @Test
    public void addShare_updatesShareInfo() {
        Uri uri = Uri.parse("file://Idontknow//Justmadeitup");
        String hintString = "this is a object that take 4 bytes";
        String filename = "random.jpg";
        String mimetype = "image/jpeg";
        int direction = BluetoothShare.DIRECTION_INBOUND;
        String destination = "01:23:45:67:89:AB";
        int visibility = BluetoothShare.VISIBILITY_VISIBLE;
        int confirm = BluetoothShare.USER_CONFIRMATION_CONFIRMED;
        int status = BluetoothShare.STATUS_PENDING;
        int totalBytes = 1023;
        int currentBytes = 42;
        int timestamp = 123456789;
        boolean mediaScanned = false;
        BluetoothOppShareInfo info =
                new BluetoothOppShareInfo(
                        0,
                        uri,
                        hintString,
                        filename,
                        mimetype,
                        direction,
                        destination,
                        visibility,
                        confirm,
                        status,
                        totalBytes,
                        currentBytes,
                        timestamp,
                        mediaScanned);

        mServerSession.addShare(info);
        assertThat(mServerSession.mInfo).isEqualTo(info);
    }

    @Test
    public void onPut_withUserConfirmationDenied_returnsObexHttpForbidden() {
        mServerSession.mAccepted = BluetoothShare.USER_CONFIRMATION_DENIED;
        assertThat(mServerSession.onPut(mOperation)).isEqualTo(ResponseCodes.OBEX_HTTP_FORBIDDEN);
    }

    @Test
    public void onPut_withClosedOperation_returnsObexHttpBadRequest() throws IOException {
        doThrow(new IOException()).when(mOperation).getReceivedHeader();
        assertThat(mServerSession.onPut(mOperation)).isEqualTo(ResponseCodes.OBEX_HTTP_BAD_REQUEST);
    }

    @Test
    public void onPut_withZeroLengthInHeader_returnsLengthRequired() throws IOException {
        String name = "";
        long length = 0;
        String mimeType = "text/plain";
        HeaderSet headerSet = new HeaderSet();
        doReturn(headerSet).when(mOperation).getReceivedHeader();
        headerSet.setHeader(HeaderSet.NAME, name);
        headerSet.setHeader(HeaderSet.LENGTH, length);
        headerSet.setHeader(HeaderSet.TYPE, mimeType);
        assertThat(mServerSession.onPut(mOperation))
                .isEqualTo(ResponseCodes.OBEX_HTTP_LENGTH_REQUIRED);
    }

    @Test
    public void onPut_withMissingLengthInHeader_returnsLengthRequired() throws IOException {
        HeaderSet headerSet = new HeaderSet();
        headerSet.setHeader(HeaderSet.NAME, "file.txt");
        doReturn(headerSet).when(mOperation).getReceivedHeader();

        assertThat(mServerSession.onPut(mOperation))
                .isEqualTo(ResponseCodes.OBEX_HTTP_LENGTH_REQUIRED);
    }

    @Test
    public void onPut_withZeroLengthNameInHeader_returnsHttpBadRequest() throws IOException {
        String name = "";
        long length = 10;
        String mimeType = "text/plain";
        HeaderSet headerSet = new HeaderSet();
        doReturn(headerSet).when(mOperation).getReceivedHeader();
        headerSet.setHeader(HeaderSet.NAME, name);
        headerSet.setHeader(HeaderSet.LENGTH, length);
        headerSet.setHeader(HeaderSet.TYPE, mimeType);
        assertThat(mServerSession.onPut(mOperation)).isEqualTo(ResponseCodes.OBEX_HTTP_BAD_REQUEST);
    }

    @Test
    public void resolveInboundMimeType_apkExtensionOverridesHeader() {
        assertEquals(
                "application/vnd.android.package-archive",
                Constants.resolveInboundMimeType("app.APK", "text/plain", MIME_BY_EXTENSION::get));
    }

    @Test
    public void resolveInboundMimeType_unknownExtensionUsesHeader() {
        assertEquals(
                "model/vnd.example+zip",
                Constants.resolveInboundMimeType(
                        "scene.unknown", "model/vnd.example+zip", MIME_BY_EXTENSION::get));
    }

    @Test
    public void resolveInboundMimeType_extensionlessNameUsesNormalizedHeader() {
        assertEquals(
                "image/tiff",
                Constants.resolveInboundMimeType(
                        "apk", "IMAGE/TIFF ; version=6", MIME_BY_EXTENSION::get));
    }

    @Test
    public void resolveInboundMimeType_missingHeaderUsesOctetStream() {
        for (String name : List.of("README", "report.unknown", "report.")) {
            assertEquals(
                    name,
                    "application/octet-stream",
                    Constants.resolveInboundMimeType(name, null, MIME_BY_EXTENSION::get));
        }
    }

    @Test
    public void resolveInboundMimeType_invalidHeaderUsesOctetStream() {
        for (String header :
                List.of(
                        "",
                        "text",
                        "text/",
                        "/plain",
                        "text/plain/extra",
                        "-a/b",
                        "a/.b",
                        "a/b c",
                        "a/b%",
                        "a/\u212A",
                        "a/b\r\n",
                        "*/*",
                        "text/*",
                        "*/plain")) {
            assertEquals(
                    header,
                    "application/octet-stream",
                    Constants.resolveInboundMimeType("README", header, MIME_BY_EXTENSION::get));
        }
    }

    @Test
    public void resolveInboundMimeType_acceptsRestrictedNameCharacters() {
        String header = "3d/x!#$&^_.+-9";
        assertEquals(
                header, Constants.resolveInboundMimeType("README", header, MIME_BY_EXTENSION::get));
    }

    @Test
    public void resolveInboundMimeType_enforcesLengthBeforeParameters() {
        String longestType = "x/" + "a".repeat(125);
        assertEquals(
                longestType,
                Constants.resolveInboundMimeType(
                        "README", longestType + "; version=1", MIME_BY_EXTENSION::get));
        assertEquals(
                "application/octet-stream",
                Constants.resolveInboundMimeType(
                        "README", longestType + "a", MIME_BY_EXTENSION::get));
    }

    @Test
    public void onPut_returnsObexHttpOk() throws IOException {
        setUpReceiveFile(mock(OutputStream.class));
        assertThat(mServerSession.onPut(mOperation)).isEqualTo(ResponseCodes.OBEX_HTTP_OK);
    }

    @Test
    public void onPut_withOutputCloseFailure_removesFailedFile() throws IOException {
        OutputStream output = mock(OutputStream.class);
        setUpReceiveFile(output);
        doThrow(new IOException()).when(output).close();

        assertThat(mServerSession.onPut(mOperation))
                .isEqualTo(ResponseCodes.OBEX_HTTP_INTERNAL_ERROR);
        assertThat(mServerSession.mInfo.mStatus).isEqualTo(BluetoothShare.STATUS_FILE_ERROR);
        verify(mMethodProxy)
                .contentResolverDelete(
                        any(), eq(mServerSession.mFileInfo.mInsertUri), isNull(), isNull());
    }

    @Test
    public void onPut_withOutputFlushFailure_closesOutputAndRemovesFailedFile() throws IOException {
        OutputStream output = mock(OutputStream.class);
        setUpReceiveFile(output);
        doThrow(new IOException()).when(output).flush();

        assertThat(mServerSession.onPut(mOperation))
                .isEqualTo(ResponseCodes.OBEX_HTTP_INTERNAL_ERROR);
        assertThat(mServerSession.mInfo.mStatus).isEqualTo(BluetoothShare.STATUS_FILE_ERROR);
        verify(output).close();
        verify(mMethodProxy)
                .contentResolverDelete(
                        any(), eq(mServerSession.mFileInfo.mInsertUri), isNull(), isNull());
    }

    private void setUpReceiveFile(OutputStream os) throws IOException {
        Assume.assumeTrue(
                "Ignore test when if there is not media mounted",
                Environment.getExternalStorageState().equals(Environment.MEDIA_MOUNTED));
        String name = "randomFile.txt";
        long length = 10;
        String mimeType = "text/plain";
        Uri contentUri = Uri.parse(BluetoothShare.CONTENT_URI + "/1");
        Uri uri = Uri.parse("file://Idontknow//Justmadeitup");
        int direction = BluetoothShare.DIRECTION_INBOUND;
        String hint = "file://Idontknow//Justmadeitup//" + name;
        String destination = "01:23:45:67:89:AB";
        int visibility = BluetoothShare.VISIBILITY_VISIBLE;
        int confirm = BluetoothShare.USER_CONFIRMATION_CONFIRMED;
        int status = BluetoothShare.STATUS_SUCCESS;
        int totalBytes = 1023;
        int currentBytes = 42;
        int timestamp = 123456789;
        boolean mediaScanned = false;
        mServerSession.mInfo =
                new BluetoothOppShareInfo(
                        0,
                        uri,
                        hint,
                        name,
                        mimeType,
                        direction,
                        destination,
                        visibility,
                        confirm,
                        status,
                        totalBytes,
                        currentBytes,
                        timestamp,
                        mediaScanned);
        mServerSession.mFileInfo = new BluetoothOppReceiveFileInfo(name, length, uri, status);

        HeaderSet headerSet = new HeaderSet();
        headerSet.setHeader(HeaderSet.NAME, name);
        headerSet.setHeader(HeaderSet.LENGTH, length);
        headerSet.setHeader(HeaderSet.TYPE, mimeType);
        doReturn(headerSet).when(mOperation).getReceivedHeader();

        doReturn(contentUri)
                .when(mMethodProxy)
                .contentResolverInsert(any(), eq(BluetoothShare.CONTENT_URI), any());

        // unblocking the session
        mServerSession.unblock();
        mServerSession.mAccepted = BluetoothShare.USER_CONFIRMATION_CONFIRMED;
        Handler handler = mock(Handler.class);
        doCallRealMethod().when(handler).obtainMessage(anyInt());
        doAnswer(
                        arg -> {
                            mServerSession.unblock();
                            // to ignore removeMessage, which is not mockable
                            mServerSession.mTimeoutMsgSent = false;
                            return true;
                        })
                .when(handler)
                .sendMessageDelayed(
                        argThat(arg -> arg.what == BluetoothOppObexSession.MSG_CONNECT_TIMEOUT),
                        anyLong());
        mServerSession.start(handler, 0);

        // manipulate ReceiveFile
        InputStream is = mock(InputStream.class);
        doReturn(is).when(mOperation).openInputStream();
        doReturn(10).when(mOperation).getMaxPacketSize();
        doReturn(os).when(mMethodProxy).contentResolverOpenOutputStream(any(), eq(uri));
        doReturn((int) length, -1).when(is).read(any());
    }

    @Test
    public void onConnect_withNonNullTargetInHeader_returnsHttpNotAcceptable() {
        HeaderSet request = new HeaderSet();
        HeaderSet reply = new HeaderSet();
        byte[] target = new byte[10];
        request.setHeader(HeaderSet.TARGET, target);
        assertThat(mServerSession.onConnect(request, reply))
                .isEqualTo(ResponseCodes.OBEX_HTTP_NOT_ACCEPTABLE);
    }

    @Test
    public void onConnect_returnsObexHttpOk() {
        HeaderSet request = new HeaderSet();
        HeaderSet reply = new HeaderSet();
        request.setHeader(HeaderSet.TARGET, null);
        BluetoothOppManager bluetoothOppManager = mock(BluetoothOppManager.class);
        BluetoothOppManager.setInstanceForTesting(bluetoothOppManager);

        assertThat(mServerSession.onConnect(request, reply)).isEqualTo(ResponseCodes.OBEX_HTTP_OK);
        BluetoothOppManager.setInstanceForTesting(null);
    }

    @Test
    public void onDisconnect_repliesObexHttpOk() {
        HeaderSet request = new HeaderSet();
        HeaderSet reply = new HeaderSet();
        mServerSession.onDisconnect(request, reply);
        assertThat(reply.responseCode).isEqualTo(ResponseCodes.OBEX_HTTP_OK);
    }

    @Test
    public void onClose_doesNotThrow() {
        Handler handler = mock(Handler.class);
        mServerSession.start(handler, 0);
        mServerSession.onClose();
    }
}
