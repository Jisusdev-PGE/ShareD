package com.jisusdev.shared;

import android.app.Activity;
import android.graphics.Color;
import android.media.MediaCodec;
import android.media.MediaFormat;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Bundle;
import android.view.Gravity;
import android.view.Surface;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.net.DatagramSocket;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.security.SecureRandom;
import java.util.Collections;

public class ReceiverActivity extends Activity implements SurfaceHolder.Callback {
    private final int pin = 100000 + new SecureRandom().nextInt(900000);
    private FrameLayout root;
    private SurfaceView video;
    private TextView status;
    private volatile Session session;
    private int videoWidth, videoHeight;

    /** Estado de una escucha; se descarta cuando la superficie desaparece. */
    private static final class Session {
        volatile boolean running = true;
        ServerSocket server;
        volatile Socket client;
        Thread thread;
        DatagramSocket discovery;
        WifiManager.MulticastLock lock;
    }

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);
        video = new SurfaceView(this);
        root.addView(video, new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER));
        status = new TextView(this);
        status.setTextColor(Color.WHITE);
        status.setTextSize(22);
        status.setGravity(Gravity.CENTER);
        root.addView(status, new FrameLayout.LayoutParams(-1, -1));
        root.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> v.post(this::fitVideo));
        video.getHolder().addCallback(this);
        setContentView(root);
    }

    @Override
    public void surfaceCreated(SurfaceHolder holder) {
        Session s = new Session();
        session = s;
        Surface surface = holder.getSurface();
        s.thread = new Thread(() -> listen(s, surface), "shared-receive");
        s.thread.start();
        announce(s);
    }

    /** Deja que el emisor encuentre esta pantalla con "Buscar". */
    private void announce(Session s) {
        s.lock = getApplicationContext().getSystemService(WifiManager.class)
                .createMulticastLock("shared");
        s.lock.acquire();
        try {
            DatagramSocket socket = new DatagramSocket(Discovery.PORT);
            s.discovery = socket;
            new Thread(() -> Discovery.answer(socket, Build.MANUFACTURER + " " + Build.MODEL),
                    "shared-announce").start();
        } catch (IOException e) {
            Toast.makeText(this, "No aparecerás en la búsqueda; usa la IP", Toast.LENGTH_LONG).show();
        }
    }

    @Override
    public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) { }

    @Override
    public void surfaceDestroyed(SurfaceHolder holder) {
        Session s = session;
        if (s == null) return;
        s.running = false;
        synchronized (s) {
            close(s.server);
        }
        close(s.client);
        close(s.discovery);
        if (s.lock != null && s.lock.isHeld()) s.lock.release();
        try {
            s.thread.join(1500);
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }
        session = null;
    }

    private void listen(Session s, Surface surface) {
        try {
            synchronized (s) {
                if (!s.running) return;
                s.server = new ServerSocket();
                s.server.setReuseAddress(true);
                s.server.bind(new InetSocketAddress(Protocol.PORT));
            }
            while (s.running) {
                show(s, "Esperando transmisión\n\nIP: " + localAddresses() + "\nPIN: " + pin);
                try (Socket client = s.server.accept()) {
                    s.client = client;
                    if (s.running) receive(s, client, surface);
                } catch (IOException | RuntimeException e) {
                    if (s.running) {
                        show(s, "Conexión cerrada");
                        Thread.sleep(1500);
                    }
                }
            }
        } catch (IOException e) {
            show(s, "No se pudo abrir el puerto: " + e.getMessage());
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        } finally {
            close(s.server);
        }
    }

    private void receive(Session s, Socket client, Surface surface)
            throws IOException, InterruptedException {
        client.setSoTimeout(8000);
        DataInputStream in = new DataInputStream(new BufferedInputStream(client.getInputStream()));
        Protocol.Hello hello = Protocol.readHello(in);
        if (hello.pin != pin) {
            Thread.sleep(1000); // frena los intentos de adivinar el PIN
            client.getOutputStream().write(0);
            return;
        }
        client.getOutputStream().write(1);
        runOnUiThread(() -> {
            videoWidth = hello.width;
            videoHeight = hello.height;
            fitVideo();
            status.setVisibility(View.GONE);
        });

        MediaCodec codec = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_AVC);
        Thread render = null;
        boolean[] decoding = { true };
        try {
            codec.configure(MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC,
                    hello.width, hello.height), surface, null, 0);
            codec.start();
            render = new Thread(() -> render(codec, decoding), "shared-render");
            render.start();

            long frame = 0;
            while (s.running) {
                Protocol.Packet packet = Protocol.readPacket(in);
                if (packet.data.length == 0) continue;
                int index = -1;
                while (s.running && index < 0) index = codec.dequeueInputBuffer(10_000);
                if (index < 0) break;
                ByteBuffer buffer = codec.getInputBuffer(index);
                if (buffer == null || buffer.capacity() < packet.data.length) {
                    throw new IOException("Cuadro demasiado grande");
                }
                buffer.clear();
                buffer.put(packet.data);
                codec.queueInputBuffer(index, 0, packet.data.length, frame++ * 33_333,
                        packet.isConfig() ? MediaCodec.BUFFER_FLAG_CODEC_CONFIG : 0);
            }
        } finally {
            synchronized (decoding) {
                decoding[0] = false;
            }
            if (render != null) render.join();
            codec.release();
        }
    }

    private void render(MediaCodec codec, boolean[] decoding) {
        MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        try {
            while (true) {
                synchronized (decoding) {
                    if (!decoding[0]) return;
                }
                int index = codec.dequeueOutputBuffer(info, 10_000);
                if (index >= 0) codec.releaseOutputBuffer(index, true);
            }
        } catch (IllegalStateException e) {
            Session s = session;
            if (s != null) close(s.client);
        }
    }

    private void fitVideo() {
        if (videoWidth == 0 || root.getWidth() == 0) return;
        float scale = Math.min((float) root.getWidth() / videoWidth, (float) root.getHeight() / videoHeight);
        int width = Math.round(videoWidth * scale);
        int height = Math.round(videoHeight * scale);
        FrameLayout.LayoutParams params = (FrameLayout.LayoutParams) video.getLayoutParams();
        if (params.width != width || params.height != height) {
            video.setLayoutParams(new FrameLayout.LayoutParams(width, height, Gravity.CENTER));
        }
    }

    private void show(Session s, String message) {
        runOnUiThread(() -> {
            if (session != s) return;
            status.setText(message);
            status.setVisibility(View.VISIBLE);
        });
    }

    private static String localAddresses() {
        StringBuilder result = new StringBuilder();
        try {
            for (NetworkInterface network : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                String name = network.getName();
                // wlan = Wi-Fi; ap/swlan = hotspot propio
                if (!network.isUp() || !(name.startsWith("wlan") || name.startsWith("ap")
                        || name.startsWith("swlan"))) continue;
                for (InetAddress address : Collections.list(network.getInetAddresses())) {
                    if (address instanceof Inet4Address) {
                        if (result.length() > 0) result.append(" o ");
                        result.append(address.getHostAddress());
                    }
                }
            }
        } catch (IOException ignored) {
            // se muestra el aviso de abajo
        }
        return result.length() > 0 ? result.toString() : "sin Wi-Fi";
    }

    private static void close(AutoCloseable resource) {
        if (resource == null) return;
        try {
            resource.close();
        } catch (Exception ignored) {
            // cerrando de todos modos
        }
    }
}
