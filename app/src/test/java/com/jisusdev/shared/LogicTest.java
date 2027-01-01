package com.jisusdev.shared;

import static org.junit.Assert.*;

import java.io.*;
import org.junit.Test;

public class LogicTest {
    private static Protocol.Packet packet(int flags) {
        return new Protocol.Packet(flags, new byte[] { 1, 2, 3 });
    }

    @Test
    public void protocolRoundTrip() throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(bytes);
        Protocol.writeHello(out, new Protocol.Hello(123456, 384, 848));
        Protocol.writePacket(out, packet(Protocol.FLAG_KEY));
        DataInputStream in = new DataInputStream(new ByteArrayInputStream(bytes.toByteArray()));
        Protocol.Hello hello = Protocol.readHello(in);
        assertEquals(123456, hello.pin);
        assertEquals(848, hello.height);
        Protocol.Packet read = Protocol.readPacket(in);
        assertTrue(read.isKey());
        assertArrayEquals(new byte[] { 1, 2, 3 }, read.data);
    }

    @Test(expected = IOException.class)
    public void rejectsHugePacket() throws IOException {
        Protocol.readPacket(new DataInputStream(new ByteArrayInputStream(
                new byte[] { 127, 0, 0, 0, 0 })));
    }

    @Test
    public void queueDropsStaleVideoButKeepsConfig() throws InterruptedException {
        FrameQueue queue = new FrameQueue(2);
        queue.offer(packet(Protocol.FLAG_CONFIG));
        queue.offer(packet(Protocol.FLAG_KEY));
        assertTrue(queue.offer(packet(0)));
        assertFalse(queue.offer(packet(0)));
        queue.offer(packet(Protocol.FLAG_KEY));
        assertTrue(queue.poll(1).isConfig());
        assertTrue(queue.poll(1).isKey());
        assertNull(queue.poll(1));
    }

    @Test
    public void discoveryFindsReceiver() throws Exception {
        try (java.net.DatagramSocket socket = new java.net.DatagramSocket(Discovery.PORT)) {
            new Thread(() -> Discovery.answer(socket, "Moto")).start();
            java.util.Map<String, String> found = Discovery.search(
                    java.util.Collections.singletonList(java.net.InetAddress.getByName("127.0.0.1")), 1000);
            assertEquals("Moto", found.get("127.0.0.1"));
        }
    }

    @Test
    public void sizeKeepsProportion() {
        assertArrayEquals(new int[] { 384, 848 }, VideoSize.fit(1080, 2400, 854));
    }
}
