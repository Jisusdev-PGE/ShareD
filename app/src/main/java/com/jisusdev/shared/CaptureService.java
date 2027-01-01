package com.jisusdev.shared;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaFormat;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.util.DisplayMetrics;
import android.view.Surface;
import android.view.WindowManager;
import android.widget.Toast;

import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.ByteBuffer;

public class CaptureService extends Service {
    private static final String STOP = "com.jisusdev.shared.STOP";
    // lado mayor, bits por segundo, cuadros por segundo
    private static final int[][] PRESETS = {
            { 854, 2_000_000, 30 }, { 1280, 4_000_000, 30 }, { 640, 900_000, 20 } };

    private final Handler main = new Handler(Looper.getMainLooper());
    private final Socket socket = new Socket();
    private volatile boolean running;
    private MediaProjection projection;
    private Thread worker;

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null || STOP.equals(intent.getAction())) {
            stopSelf();
            return START_NOT_STICKY;
        }
        if (worker != null) return START_NOT_STICKY;

        showNotification();
        Intent data = intent.getParcelableExtra("data");
        projection = getSystemService(MediaProjectionManager.class)
                .getMediaProjection(intent.getIntExtra("result", 0), data);
        if (projection == null) {
            stopSelf();
            return START_NOT_STICKY;
        }
        projection.registerCallback(new MediaProjection.Callback() {
            @Override
            public void onStop() {
                stopSelf();
            }
        }, main);

        running = true;
        String host = intent.getStringExtra("host");
        int pin = intent.getIntExtra("pin", 0);
        int[] preset = PRESETS[Math.max(0, Math.min(PRESETS.length - 1, intent.getIntExtra("quality", 0)))];
        worker = new Thread(() -> stream(host, pin, preset), "shared-send");
        worker.start();
        return START_NOT_STICKY;
    }

    private void stream(String host, int pin, int[] preset) {
        MediaCodec codec = null;
        Surface surface = null;
        VirtualDisplay display = null;
        Thread drain = null;
        try {
            DisplayMetrics metrics = new DisplayMetrics();
            getSystemService(WindowManager.class).getDefaultDisplay().getRealMetrics(metrics);
            int[] size = VideoSize.fit(metrics.widthPixels, metrics.heightPixels, preset[0]);

            socket.connect(new InetSocketAddress(host, Protocol.PORT), 8000);
            socket.setTcpNoDelay(true);
            socket.setSoTimeout(8000);
            DataOutputStream out = new DataOutputStream(new BufferedOutputStream(socket.getOutputStream()));
            Protocol.writeHello(out, new Protocol.Hello(pin, size[0], size[1]));
            if (new DataInputStream(socket.getInputStream()).read() != 1) {
                throw new IOException("PIN incorrecto");
            }

            MediaFormat format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, size[0], size[1]);
            format.setInteger(MediaFormat.KEY_COLOR_FORMAT,
                    MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface);
            format.setInteger(MediaFormat.KEY_BIT_RATE, preset[1]);
            format.setInteger(MediaFormat.KEY_FRAME_RATE, preset[2]);
            format.setFloat("max-fps-to-encoder", preset[2]);
            format.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2);
            format.setLong(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER, 200_000L);
            codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC);
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
            surface = codec.createInputSurface();
            codec.start();
            display = projection.createVirtualDisplay("ShareD", size[0], size[1], metrics.densityDpi,
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, surface, null, null);

            FrameQueue queue = new FrameQueue(8);
            MediaCodec encoder = codec;
            drain = new Thread(() -> drain(encoder, queue), "shared-encode");
            drain.start();

            Protocol.Packet heartbeat = new Protocol.Packet(0, new byte[0]);
            while (running) {
                Protocol.Packet packet = queue.poll(2000);
                Protocol.writePacket(out, packet != null ? packet : heartbeat);
            }
        } catch (Exception e) {
            if (running) report("Transmisión detenida: " + e.getMessage());
        } finally {
            running = false;
            if (drain != null) {
                try {
                    drain.join(1000);
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                }
            }
            if (display != null) display.release();
            if (codec != null) codec.release();
            if (surface != null) surface.release();
            closeSocket();
            main.post(this::stopSelf);
        }
    }

    private void drain(MediaCodec codec, FrameQueue queue) {
        MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        try {
            while (running) {
                int index = codec.dequeueOutputBuffer(info, 100_000);
                if (index < 0) continue;
                ByteBuffer buffer = codec.getOutputBuffer(index);
                if (buffer != null && info.size > 0) {
                    byte[] data = new byte[info.size];
                    buffer.position(info.offset);
                    buffer.get(data);
                    int flags = 0;
                    if ((info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) flags |= Protocol.FLAG_CONFIG;
                    if ((info.flags & MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0) flags |= Protocol.FLAG_KEY;
                    if (queue.offer(new Protocol.Packet(flags, data))) {
                        Bundle sync = new Bundle();
                        sync.putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0);
                        codec.setParameters(sync);
                    }
                }
                codec.releaseOutputBuffer(index, false);
            }
        } catch (IllegalStateException e) {
            if (running) {
                report("Falló el codificador de video");
                running = false;
                closeSocket();
            }
        }
    }

    private void showNotification() {
        NotificationManager manager = getSystemService(NotificationManager.class);
        manager.createNotificationChannel(
                new NotificationChannel("capture", "Transmisión", NotificationManager.IMPORTANCE_LOW));
        PendingIntent stop = PendingIntent.getService(this, 0,
                new Intent(this, CaptureService.class).setAction(STOP), PendingIntent.FLAG_IMMUTABLE);
        Notification notification = new Notification.Builder(this, "capture")
                .setSmallIcon(android.R.drawable.ic_menu_share)
                .setContentTitle("ShareD está compartiendo tu pantalla")
                .setContentText("Toca para detener")
                .setContentIntent(stop)
                .setOngoing(true)
                .build();
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(1, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);
        } else {
            startForeground(1, notification);
        }
    }

    private void report(String message) {
        main.post(() -> Toast.makeText(getApplicationContext(), message, Toast.LENGTH_LONG).show());
    }

    private void closeSocket() {
        try {
            socket.close();
        } catch (IOException ignored) {
            // ya estaba cerrado
        }
    }

    @Override
    public void onDestroy() {
        running = false;
        closeSocket();
        if (projection != null) projection.stop();
        super.onDestroy();
    }
}
