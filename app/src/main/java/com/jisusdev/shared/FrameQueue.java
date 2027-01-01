package com.jisusdev.shared;

import java.util.ArrayDeque;
import java.util.Iterator;

/**
 * Cola corta entre el codificador y la red. Si la red no da abasto descarta video
 * atrasado (para no acumular retraso) y espera al siguiente cuadro clave.
 */
final class FrameQueue {
    private final ArrayDeque<Protocol.Packet> items = new ArrayDeque<>();
    private final int capacity;
    private boolean waitingKey;

    FrameQueue(int capacity) {
        this.capacity = capacity;
    }

    /** @return true si hay que pedir un cuadro clave al codificador. */
    synchronized boolean offer(Protocol.Packet p) {
        if (!p.isConfig()) {
            if (waitingKey && !p.isKey()) return false;
            if (items.size() >= capacity) {
                for (Iterator<Protocol.Packet> it = items.iterator(); it.hasNext(); ) {
                    if (!it.next().isConfig()) it.remove();
                }
                if (!p.isKey()) {
                    waitingKey = true;
                    return true;
                }
            }
            waitingKey = false;
        }
        items.add(p);
        notifyAll();
        return false;
    }

    /** @return el siguiente paquete, o null si no llegó ninguno en el plazo. */
    synchronized Protocol.Packet poll(long timeoutMs) throws InterruptedException {
        long end = System.nanoTime() + timeoutMs * 1_000_000L;
        while (items.isEmpty()) {
            long left = (end - System.nanoTime()) / 1_000_000L;
            if (left <= 0) return null;
            wait(left);
        }
        return items.poll();
    }
}
