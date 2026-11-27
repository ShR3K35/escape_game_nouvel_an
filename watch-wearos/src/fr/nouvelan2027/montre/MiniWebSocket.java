package fr.nouvelan2027.montre;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;

import android.util.Base64;

/** Client WebSocket minimal (ws:// seulement) : Android n'en fournit pas et la montre n'a pas de WebView. */
final class MiniWebSocket {
    interface Listener {
        void onOpen();
        void onText(String text);
    }

    private static final SecureRandom RANDOM = new SecureRandom();
    private Socket socket;
    private OutputStream out;

    /** Se connecte et lit les messages jusqu'à la fermeture (bloquant). */
    void run(android.net.Network network, String host, int port, String path, Listener listener) throws IOException {
        socket = new Socket();
        if (network != null) network.bindSocket(socket); // Wi-Fi, pas le Bluetooth du téléphone
        socket.connect(new InetSocketAddress(host, port), 5000);
        socket.setSoTimeout(45000); // pings toutes les 20 s : plus rien pendant 45 s = connexion morte
        socket.setTcpNoDelay(true);
        out = socket.getOutputStream();
        DataInputStream in = new DataInputStream(socket.getInputStream());

        byte[] nonce = new byte[16];
        RANDOM.nextBytes(nonce);
        String request = "GET " + path + " HTTP/1.1\r\n"
                + "Host: " + host + ":" + port + "\r\n"
                + "Upgrade: websocket\r\nConnection: Upgrade\r\n"
                + "Sec-WebSocket-Key: " + Base64.encodeToString(nonce, Base64.NO_WRAP) + "\r\n"
                + "Sec-WebSocket-Version: 13\r\n\r\n";
        out.write(request.getBytes(StandardCharsets.US_ASCII));
        out.flush();

        String status = readLine(in);
        if (!status.contains(" 101 ")) throw new IOException("réponse inattendue : " + status);
        while (!readLine(in).isEmpty()) { /* en-têtes */ }
        listener.onOpen();

        ByteArrayOutputStream message = new ByteArrayOutputStream();
        while (true) {
            int b0 = in.readUnsignedByte();
            int b1 = in.readUnsignedByte();
            boolean fin = (b0 & 0x80) != 0;
            int opcode = b0 & 0x0F;
            long len = b1 & 0x7F;
            if (len == 126) len = in.readUnsignedShort();
            else if (len == 127) len = in.readLong();
            byte[] mask = null;
            if ((b1 & 0x80) != 0) { mask = new byte[4]; in.readFully(mask); }
            if (len > 4 * 1024 * 1024) throw new IOException("message trop long");
            byte[] payload = new byte[(int) len];
            in.readFully(payload);
            if (mask != null) for (int i = 0; i < payload.length; i++) payload[i] ^= mask[i % 4];

            if (opcode == 0x8) throw new IOException("fermée par le serveur");
            if (opcode == 0x9) { send(0xA, payload); continue; }
            if (opcode == 0xA) continue;
            if (opcode == 0x1 || opcode == 0x0) {
                message.write(payload);
                if (fin) {
                    listener.onText(new String(message.toByteArray(), StandardCharsets.UTF_8));
                    message.reset();
                }
            }
        }
    }

    void sendText(String text) {
        try { send(0x1, text.getBytes(StandardCharsets.UTF_8)); } catch (IOException e) { close(); }
    }

    void ping() {
        try { send(0x9, new byte[0]); } catch (IOException e) { close(); }
    }

    private synchronized void send(int opcode, byte[] payload) throws IOException {
        if (out == null) return;
        ByteArrayOutputStream frame = new ByteArrayOutputStream(payload.length + 14);
        frame.write(0x80 | opcode);
        if (payload.length < 126) {
            frame.write(0x80 | payload.length);
        } else if (payload.length < 65536) {
            frame.write(0x80 | 126);
            frame.write(payload.length >> 8);
            frame.write(payload.length & 0xFF);
        } else {
            frame.write(0x80 | 127);
            for (int i = 7; i >= 0; i--) frame.write((int) ((long) payload.length >> (8 * i)) & 0xFF);
        }
        byte[] mask = new byte[4];
        RANDOM.nextBytes(mask);
        frame.write(mask);
        for (int i = 0; i < payload.length; i++) frame.write(payload[i] ^ mask[i % 4]);
        out.write(frame.toByteArray());
        out.flush();
    }

    void close() {
        try { if (socket != null) socket.close(); } catch (IOException e) { /* déjà fermée */ }
    }

    private static String readLine(DataInputStream in) throws IOException {
        StringBuilder sb = new StringBuilder();
        int c;
        while ((c = in.read()) != -1) {
            if (c == '\n') break;
            if (c != '\r') sb.append((char) c);
        }
        if (c == -1) throw new IOException("connexion fermée");
        return sb.toString();
    }
}
