package ir.hobab.app;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.util.Base64;
import javax.net.ssl.*;

/** Small WebSocket client. Trusts only the certificate key whose hash came with the QR code. */
final class WsClient implements Closeable {
    static final class Message { final int op; final byte[] data; Message(int o, byte[] d) { op = o; data = d; } }

    private final SSLSocket socket;
    private final DataInputStream in;
    private final OutputStream out;
    private final SecureRandom random = new SecureRandom();

    WsClient(Link link, String name) throws Exception { this(link, "/ws", name); }

    WsClient(Link link, String path, String name) throws Exception {
        X509TrustManager pinned = new X509TrustManager() {
            public void checkClientTrusted(X509Certificate[] c, String a) throws CertificateException { throw new CertificateException(); }
            public void checkServerTrusted(X509Certificate[] c, String a) throws CertificateException {
                try {
                    byte[] h = MessageDigest.getInstance("SHA-256").digest(c[0].getPublicKey().getEncoded());
                    if (!Base64.getUrlEncoder().withoutPadding().encodeToString(h).equals(link.pin))
                        throw new CertificateException("certificate does not match the QR code");
                } catch (java.security.NoSuchAlgorithmException e) { throw new CertificateException(e); }
            }
            public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
        };
        SSLContext ctx = SSLContext.getInstance("TLS");
        ctx.init(null, new TrustManager[]{pinned}, null);
        Socket raw = new Socket();
        try {
            raw.connect(new InetSocketAddress(link.host, link.port), 5000);
            raw.setTcpNoDelay(true);
            raw.setSoTimeout(8000);
            socket = (SSLSocket) ctx.getSocketFactory().createSocket(raw, link.host, link.port, true);
            socket.startHandshake();
            in = new DataInputStream(new BufferedInputStream(socket.getInputStream()));
            out = socket.getOutputStream();
            byte[] nonce = new byte[16]; random.nextBytes(nonce);
            out.write(("GET " + path + "?key=" + link.key + "&name=" + URLEncoder.encode(name, "UTF-8") + " HTTP/1.1\r\n"
                    + "Host: " + link.host + ":" + link.port + "\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n"
                    + "Sec-WebSocket-Key: " + Base64.getEncoder().encodeToString(nonce)
                    + "\r\nSec-WebSocket-Version: 13\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
            StringBuilder head = new StringBuilder();
            while (!head.toString().endsWith("\r\n\r\n")) {
                head.append((char) in.readUnsignedByte());
                if (head.length() > 4096) throw new IOException("bad response");
            }
            if (!head.toString().startsWith("HTTP/1.1 101")) throw new IOException("rejected");
        } catch (Exception e) { raw.close(); throw e; }
    }

    /** True when connected through the cable (adb reverse) instead of Wi-Fi. */
    boolean viaUsb;

    /** Tries the cable first (127.0.0.1 is the PC through adb reverse), then the saved address. */
    static WsClient open(Link link, String name) throws Exception { return open(link, "/ws", name); }

    static WsClient open(Link link, String path, String name) throws Exception {
        if (!link.isUsb()) {
            try {
                WsClient w = new WsClient(link.at("127.0.0.1", link.port), path, name);
                w.viaUsb = true;
                return w;
            } catch (Exception ignored) { }       // no cable: use Wi-Fi
        }
        WsClient w = new WsClient(link, path, name);
        w.viaUsb = link.isUsb();
        return w;
    }

    Message read() throws IOException {
        int op = in.readUnsignedByte() & 15;
        long n = in.readUnsignedByte() & 127;
        if (n == 126) n = in.readUnsignedShort(); else if (n == 127) n = in.readLong();
        if (n < 0 || n > 1 << 20) throw new IOException("frame too large");
        byte[] d = new byte[(int) n];
        in.readFully(d);
        return new Message(op, d);
    }

    /** Sends one unfragmented, masked frame. Handles video frames larger than 64 KiB. */
    synchronized void send(int op, byte[] d, int n) throws IOException {
        int head = n < 126 ? 2 : n < 65536 ? 4 : 10;
        byte[] f = new byte[head + 4 + n];
        f[0] = (byte) (0x80 | op);
        if (n < 126) f[1] = (byte) (0x80 | n);
        else if (n < 65536) { f[1] = (byte) (0x80 | 126); f[2] = (byte) (n >> 8); f[3] = (byte) n; }
        else { f[1] = (byte) (0x80 | 127); f[6] = (byte) (n >> 24); f[7] = (byte) (n >> 16); f[8] = (byte) (n >> 8); f[9] = (byte) n; }
        byte[] mask = new byte[4]; random.nextBytes(mask);
        System.arraycopy(mask, 0, f, head, 4);
        for (int i = 0; i < n; i++) f[head + 4 + i] = (byte) (d[i] ^ mask[i & 3]);
        out.write(f); out.flush();
    }

    void text(String s) throws IOException { byte[] b = s.getBytes(StandardCharsets.UTF_8); send(1, b, b.length); }

    public void close() { try { socket.close(); } catch (IOException ignored) { } }
}
