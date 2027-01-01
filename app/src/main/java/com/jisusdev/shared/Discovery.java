package com.jisusdev.shared;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InterfaceAddress;
import java.net.NetworkInterface;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Encuentra receptores en la red local preguntando por difusión UDP. Nunca envía el PIN. */
final class Discovery {
    static final int PORT = 47801;
    private static final String QUESTION = "SHARED?";
    private static final String ANSWER = "SHARED!";

    /** Contesta preguntas hasta que se cierre el socket. */
    static void answer(DatagramSocket socket, String name) {
        byte[] reply = (ANSWER + name).getBytes(StandardCharsets.UTF_8);
        byte[] buffer = new byte[64];
        while (!socket.isClosed()) {
            try {
                DatagramPacket packet = new DatagramPacket(buffer, buffer.length);
                socket.receive(packet);
                String text = new String(buffer, 0, packet.getLength(), StandardCharsets.UTF_8);
                if (QUESTION.equals(text)) {
                    socket.send(new DatagramPacket(reply, reply.length, packet.getSocketAddress()));
                }
            } catch (IOException e) {
                // socket cerrado o un envío fallido: el bucle decide
            }
        }
    }

    /** @return IP -> nombre de cada receptor que contestó dentro del plazo. */
    static Map<String, String> search(List<InetAddress> targets, int timeoutMs) throws IOException {
        Map<String, String> found = new LinkedHashMap<>();
        byte[] question = QUESTION.getBytes(StandardCharsets.UTF_8);
        byte[] buffer = new byte[256];
        try (DatagramSocket socket = new DatagramSocket()) {
            socket.setBroadcast(true);
            long end = System.currentTimeMillis() + timeoutMs;
            long nextAsk = 0;
            while (System.currentTimeMillis() < end) {
                if (System.currentTimeMillis() >= nextAsk) { // UDP puede perderse: se repite
                    for (InetAddress target : targets) {
                        try {
                            socket.send(new DatagramPacket(question, question.length, target, PORT));
                        } catch (IOException ignored) {
                            // interfaz sin ruta; se prueban las demás
                        }
                    }
                    nextAsk = System.currentTimeMillis() + 700;
                }
                socket.setSoTimeout(200);
                try {
                    DatagramPacket packet = new DatagramPacket(buffer, buffer.length);
                    socket.receive(packet);
                    String text = new String(buffer, 0, packet.getLength(), StandardCharsets.UTF_8);
                    if (text.startsWith(ANSWER)) {
                        found.put(packet.getAddress().getHostAddress(), text.substring(ANSWER.length()));
                    }
                } catch (SocketTimeoutException ignored) {
                    // todavía no contesta nadie
                }
            }
        }
        return found;
    }

    /** Direcciones de difusión de las redes Wi-Fi y hotspot (no las de datos móviles). */
    static List<InetAddress> broadcastAddresses() throws IOException {
        List<InetAddress> result = new ArrayList<>();
        for (NetworkInterface network : Collections.list(NetworkInterface.getNetworkInterfaces())) {
            String name = network.getName();
            if (!network.isUp() || !(name.startsWith("wlan") || name.startsWith("ap")
                    || name.startsWith("swlan"))) continue;
            for (InterfaceAddress address : network.getInterfaceAddresses()) {
                if (address.getBroadcast() != null) result.add(address.getBroadcast());
            }
        }
        return result;
    }
}
