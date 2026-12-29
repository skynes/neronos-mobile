package com.f2p.neron.classes.device;

import android.media.MediaDataSource;
import android.media.MediaPlayer;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.Proxy;
import java.net.URL;

final class DesktopVideoSource extends MediaDataSource {
    private final URL url;
    private volatile boolean closed;
    private volatile HttpURLConnection connection;
    private InputStream stream;
    private long length = -1, offset;

    DesktopVideoSource(String address) throws IOException {
        if (!address.matches("http://127\\.0\\.0\\.1:[1-9][0-9]{0,4}/test-media\\?ticket=[A-Za-z0-9_-]{43}")) {
            throw new IOException();
        }
        url = new URL(address);
        if (url.getPort() > 65535) throw new IOException();
    }

    private void open(long position) throws IOException {
        if (connection != null) connection.disconnect();
        var request = (HttpURLConnection) url.openConnection(Proxy.NO_PROXY);
        connection = request;
        if (closed) throw new IOException();
        request.setUseCaches(false);
        request.setInstanceFollowRedirects(false);
        request.setConnectTimeout(3000);
        request.setReadTimeout(5000);
        request.setRequestProperty("Accept-Encoding", "identity");
        request.setRequestProperty("Range", "bytes=" + position + "-");
        if (request.getResponseCode() != 206) throw new IOException();
        long remaining = request.getContentLengthLong();
        long total = position + remaining;
        if (remaining <= 0 || total <= position || (length != -1 && length != total)
                || !("bytes " + position + "-" + (total - 1) + "/" + total).equals(request.getHeaderField("Content-Range"))) {
            throw new IOException();
        }
        stream = request.getInputStream();
        length = total;
        offset = position;
    }

    @Override public synchronized long getSize() throws IOException {
        if (closed) throw new IOException();
        if (length == -1) open(0);
        return length;
    }

    @Override public synchronized int readAt(long position, byte[] buffer, int start, int size) throws IOException {
        if (closed || position < 0) throw new IOException();
        if (size == 0) return 0;
        if (position >= getSize()) return -1;
        if (offset != position) open(position);
        int count = stream.read(buffer, start, size);
        if (closed || count < 0) throw new IOException();
        offset += count;
        return count;
    }

    void release(MediaPlayer player) {
        try { close(); }
        finally { if (player != null) player.release(); }
    }

    @Override public void close() {
        closed = true;
        var active = connection;
        connection = null;
        if (active != null) active.disconnect();
    }
}
