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

    WsClient(Link link, String name) throws Exception {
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
            out.write(("GET /ws?key=" + link.key + "&name=" + URLEncoder.encode(name, "UTF-8") + " HTTP/1.1\r\n"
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

    Message read() throws IOException {
        int op = in.readUnsignedByte() & 15;
        long n = in.readUnsignedByte() & 127;
        if (n == 126) n = in.readUnsignedShort(); else if (n == 127) n = in.readLong();
        if (n < 0 || n > 1 << 20) throw new IOException("frame too large");
        byte[] d = new byte[(int) n];
        in.readFully(d);
        return new Message(op, d);
    }

    synchronized void send(int op, byte[] d, int n) throws IOException {
        ByteArrayOutputStream f = new ByteArrayOutputStream(n + 8);
        f.write(0x80 | op);
        if (n < 126) f.write(0x80 | n);
        else { f.write(0x80 | 126); f.write(n >> 8); f.write(n & 255); }   // frames are always < 64 KiB
        byte[] mask = new byte[4]; random.nextBytes(mask); f.write(mask);
        for (int i = 0; i < n; i++) f.write(d[i] ^ mask[i & 3]);
        out.write(f.toByteArray()); out.flush();
    }

    void text(String s) throws IOException { byte[] b = s.getBytes(StandardCharsets.UTF_8); send(1, b, b.length); }

    public void close() { try { socket.close(); } catch (IOException ignored) { } }
}
