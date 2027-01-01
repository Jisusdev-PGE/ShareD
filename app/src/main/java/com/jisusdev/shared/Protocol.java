package com.jisusdev.shared;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;

/**
 * Formato del flujo sobre TCP.
 * Emisor:   MAGIC, PIN, ancho, alto.
 * Receptor: 1 byte (1 = aceptado, 0 = PIN incorrecto).
 * Emisor:   paquetes [longitud int][flags byte][datos H.264]. Longitud 0 = latido.
 */
final class Protocol {
    static final int PORT = 47800;
    static final int MAGIC = 0x53484431; // "SHD1"
    static final int MAX_PACKET = 4 * 1024 * 1024;
    static final int MAX_SIDE = 4096;
    static final int FLAG_CONFIG = 1;
    static final int FLAG_KEY = 2;

    static final class Packet {
        final int flags;
        final byte[] data;

        Packet(int flags, byte[] data) {
            this.flags = flags;
            this.data = data;
        }

        boolean isConfig() { return (flags & FLAG_CONFIG) != 0; }
        boolean isKey() { return (flags & FLAG_KEY) != 0; }
    }

    static final class Hello {
        final int pin, width, height;

        Hello(int pin, int width, int height) {
            this.pin = pin;
            this.width = width;
            this.height = height;
        }
    }

    static void writeHello(DataOutputStream out, Hello h) throws IOException {
        out.writeInt(MAGIC);
        out.writeInt(h.pin);
        out.writeInt(h.width);
        out.writeInt(h.height);
        out.flush();
    }

    static Hello readHello(DataInputStream in) throws IOException {
        if (in.readInt() != MAGIC) throw new IOException("No es ShareD");
        int pin = in.readInt();
        int width = in.readInt();
        int height = in.readInt();
        if (width <= 0 || height <= 0 || width > MAX_SIDE || height > MAX_SIDE) {
            throw new IOException("Tamaño de video no válido");
        }
        return new Hello(pin, width, height);
    }

    static void writePacket(DataOutputStream out, Packet p) throws IOException {
        out.writeInt(p.data.length);
        out.writeByte(p.flags);
        out.write(p.data);
        out.flush();
    }

    static Packet readPacket(DataInputStream in) throws IOException {
        int length = in.readInt();
        if (length < 0 || length > MAX_PACKET) throw new IOException("Paquete no válido");
        int flags = in.readByte();
        byte[] data = new byte[length];
        in.readFully(data);
        return new Packet(flags, data);
    }
}
