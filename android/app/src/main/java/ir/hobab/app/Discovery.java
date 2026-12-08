package ir.hobab.app;

import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

/**
 * Finds the saved PC again after the router gave it a new IP. The reply is only a hint:
 * the TLS certificate pin is still checked before the pairing key is sent.
 */
final class Discovery {
    static final int PORT = 8764;

    static List<InetAddress> broadcastTargets() {
        List<InetAddress> out = new ArrayList<>();
        try {
            out.add(InetAddress.getByName("255.255.255.255"));
            for (NetworkInterface n : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!n.isUp() || n.isLoopback()) continue;
                for (InterfaceAddress a : n.getInterfaceAddresses())
                    if (a.getBroadcast() != null) out.add(a.getBroadcast());
            }
        } catch (Exception ignored) { }
        return out;
    }

    /** Returns the updated link, or null if the PC did not answer. */
    static Link find(Link link, List<InetAddress> targets) {
        try (DatagramSocket s = new DatagramSocket()) {
            s.setBroadcast(true);
            s.setSoTimeout(1200);
            byte[] q = ("HOBAB1 " + link.pin).getBytes(StandardCharsets.US_ASCII);
            for (InetAddress t : targets)
                try { s.send(new DatagramPacket(q, q.length, t, PORT)); } catch (Exception ignored) { }
            DatagramPacket r = new DatagramPacket(new byte[64], 64);
            s.receive(r);
            String[] f = new String(r.getData(), 0, r.getLength(), StandardCharsets.US_ASCII).split(" ");
            if (f.length != 2 || !f[0].equals("HOBAB1")) return null;
            int port = Integer.parseInt(f[1]);
            return port > 0 && port < 65536 ? link.at(r.getAddress().getHostAddress(), port) : null;
        } catch (Exception e) { return null; }
    }
}
