/*
 * Hisense A10 (HNR667N): tell qcril that the telephony UI is ready, so it stops
 * buffering (and dropping) incoming SMS. See Android.bp for the background.
 */
package com.hisense.a10.qcriluiready;

import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.Parcel;
import android.os.RemoteException;
import android.os.SystemClock;
import android.telephony.TelephonyManager;
import android.util.Log;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicBoolean;

public class BootReceiver extends BroadcastReceiver {
    private static final String TAG = "QcrilUiReady";

    private static final ComponentName TUNNEL = new ComponentName(
            "com.qualcomm.qcrilmsgtunnel", "com.qualcomm.qcrilmsgtunnel.QcrilMsgTunnelService");
    private static final String TUNNEL_DESCRIPTOR = "com.qualcomm.qcrilmsgtunnel.IQcrilMsgTunnel";
    private static final int TRANSACTION_SEND_OEM_RIL_REQUEST_RAW = 1;
    // Same response buffer size as QcRilHook; returns >= 0 on success.
    private static final int RESPONSE_BUFFER_SIZE = 0x800;

    // QCRIL_EVT_HOOK_SET_ATEL_UI_STATUS (IQcRilHook), payload: one byte, 1 = ready.
    private static final int QCRIL_EVT_HOOK_SET_ATEL_UI_STATUS = 0x8001a;
    private static final String OEM_HOOK_TAG = "QOEMHOOK";

    // Keep well inside the broadcast's ~10 s goAsync() budget, for all SIMs together and
    // including the time the tunnel service takes to connect.
    private static final int ATTEMPTS = 4;
    private static final long RETRY_DELAY_MS = 2000;
    private static final long BUDGET_MS = 8000;

    @Override
    public void onReceive(Context context, Intent intent) {
        final PendingResult result = goAsync();
        final Context app = context.getApplicationContext();
        final int phones = Math.max(1,
                app.getSystemService(TelephonyManager.class).getActiveModemCount());

        HandlerThread thread = new HandlerThread(TAG);
        thread.start();
        final Handler handler = new Handler(thread.getLooper());
        final long deadline = SystemClock.uptimeMillis() + BUDGET_MS;
        final AtomicBoolean done = new AtomicBoolean();

        ServiceConnection conn = new ServiceConnection() {
            @Override
            public void onServiceConnected(ComponentName name, IBinder binder) {
                handler.post(() -> {
                    for (int phone = 0; phone < phones; phone++) {
                        sendUiReady(binder, phone, deadline);
                    }
                    finish(app, this, result, thread, done);
                });
            }

            @Override
            public void onServiceDisconnected(ComponentName name) {
            }
        };

        boolean bound;
        try {
            bound = app.bindService(new Intent().setComponent(TUNNEL), conn,
                    Context.BIND_AUTO_CREATE);
        } catch (SecurityException e) {
            Log.e(TAG, "cannot bind qcrilmsgtunnel", e);
            bound = false;
        }
        if (!bound) {
            Log.e(TAG, "qcrilmsgtunnel not available, incoming SMS will not work");
            thread.quitSafely();
            result.finish();
            return;
        }
        // The tunnel never connected: give up instead of overrunning the broadcast.
        handler.postAtTime(() -> {
            if (!done.get()) Log.e(TAG, "qcrilmsgtunnel did not connect in time");
            finish(app, conn, result, thread, done);
        }, deadline);
    }

    private static void finish(Context app, ServiceConnection conn, PendingResult result,
            HandlerThread thread, AtomicBoolean done) {
        if (!done.compareAndSet(false, true)) return;
        try {
            app.unbindService(conn);
        } catch (IllegalArgumentException ignored) {
        }
        thread.quitSafely();
        result.finish();
    }

    private static void sendUiReady(IBinder tunnel, int phone, long deadline) {
        byte[] request = buildRequest(QCRIL_EVT_HOOK_SET_ATEL_UI_STATUS, new byte[] {1});
        for (int attempt = 1; attempt <= ATTEMPTS; attempt++) {
            int ret = send(tunnel, request, phone);
            if (ret >= 0) {
                Log.i(TAG, "ATEL UI ready sent for phone " + phone + " (ret " + ret + ")");
                return;
            }
            Log.w(TAG, "ATEL UI ready for phone " + phone + " failed (ret " + ret
                    + "), attempt " + attempt + "/" + ATTEMPTS);
            // No wait after the last attempt, nor one that would end past the budget.
            if (attempt == ATTEMPTS
                    || SystemClock.uptimeMillis() + RETRY_DELAY_MS > deadline) {
                return;
            }
            try {
                Thread.sleep(RETRY_DELAY_MS);
            } catch (InterruptedException e) {
                return;
            }
        }
    }

    // Same layout as com.qualcomm.qcrilhook.QcRilHook: "QOEMHOOK", request id,
    // payload length (native byte order), payload.
    private static byte[] buildRequest(int requestId, byte[] payload) {
        byte[] tag = OEM_HOOK_TAG.getBytes(StandardCharsets.US_ASCII);
        ByteBuffer buf = ByteBuffer.allocate(tag.length + 8 + payload.length)
                .order(ByteOrder.nativeOrder());
        buf.put(tag).putInt(requestId).putInt(payload.length).put(payload);
        return buf.array();
    }

    // IQcrilMsgTunnel.sendOemRilRequestRaw(byte[] request, byte[] response, int sub).
    private static int send(IBinder tunnel, byte[] request, int phone) {
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(TUNNEL_DESCRIPTOR);
            data.writeByteArray(request);
            data.writeInt(RESPONSE_BUFFER_SIZE);
            data.writeInt(phone);
            tunnel.transact(TRANSACTION_SEND_OEM_RIL_REQUEST_RAW, data, reply, 0);
            reply.readException();
            return reply.readInt();
        } catch (RemoteException | RuntimeException e) {
            Log.w(TAG, "sendOemRilRequestRaw failed", e);
            return -1;
        } finally {
            data.recycle();
            reply.recycle();
        }
    }
}
