package net.skynes.neronos.lanmcp;

import android.content.Context;
import android.hardware.usb.UsbAccessory;
import android.hardware.usb.UsbManager;
import android.os.ParcelFileDescriptor;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;

final class UsbBridge implements Closeable {
    private final Socket socket = new Socket();
    private ParcelFileDescriptor descriptor;

    static UsbAccessory find(UsbManager manager) {
        var devices = manager == null ? null : manager.getAccessoryList();
        if (devices != null) for (var device : devices) {
            if ("Neron".equals(device.getManufacturer()) && "Neron MCP".equals(device.getModel())
                    && "1".equals(device.getVersion())) return device;
        }
        return null;
    }

    synchronized void open(Context context, InetAddress address, int port) throws IOException {
        var manager = context.getSystemService(UsbManager.class);
        var device = find(manager);
        if (socket.isClosed() || device == null || !manager.hasPermission(device)) throw new IOException();
        descriptor = manager.openAccessory(device);
        if (descriptor == null) throw new IOException();
        socket.connect(new InetSocketAddress(address, port), 1500);
        socket.setTcpNoDelay(true);
        pump(new java.io.FileInputStream(descriptor.getFileDescriptor()), socket.getOutputStream());
        pump(socket.getInputStream(), new java.io.FileOutputStream(descriptor.getFileDescriptor()));
    }

    int port() { return socket.getLocalPort(); }

    private void pump(InputStream input, OutputStream output) {
        new Thread(() -> {
            byte[] block = new byte[16384];
            try {
                int count;
                while ((count = input.read(block)) > 0) output.write(block, 0, count);
            } catch (IOException disconnected) {
            } finally {
                try { close(); } catch (IOException ignored) { }
            }
        }, "neron-usb").start();
    }

    @Override public synchronized void close() throws IOException {
        try { socket.close(); } finally { if (descriptor != null) descriptor.close(); }
    }
}
