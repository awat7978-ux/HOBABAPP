package ir.hobab.app;

import java.net.URI;
import java.util.regex.Pattern;

/** Pairing link from the QR code: https://host:port/#key~certificatePin */
final class Link {
    final String host, key, pin; final int port;
    private static final Pattern TOKEN = Pattern.compile("[A-Za-z0-9_-]{8,64}");
    private Link(String h, int p, String k, String c) { host = h; port = p; key = k; pin = c; }

    Link at(String newHost, int newPort) { return new Link(newHost, newPort, key, pin); }

    boolean isUsb() { return host.equals("localhost") || host.equals("127.0.0.1"); }

    String url() { return "https://" + host + ":" + port + "/#" + key + "~" + pin; }

    static Link parse(String s) {
        try {
            URI u = new URI(s.trim());
            String[] f = u.getFragment().split("~");
            if (!"https".equals(u.getScheme()) || u.getHost() == null || u.getPort() < 1 || f.length != 2
                    || !TOKEN.matcher(f[0]).matches() || !TOKEN.matcher(f[1]).matches()) return null;
            return new Link(u.getHost(), u.getPort(), f[0], f[1]);
        } catch (Exception e) { return null; }
    }
}
