package com.f2p.neron.classes.device;

import android.net.LinkProperties;
import android.net.Network;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.function.BooleanSupplier;
import javax.net.SocketFactory;
import javax.xml.parsers.DocumentBuilderFactory;
import org.w3c.dom.Element;
import org.xmlpull.v1.XmlPullParser;

final class Dlna {
    private static final String RENDERER = "urn:schemas-upnp-org:device:MediaRenderer:";
    private static final String TRANSPORT = "urn:schemas-upnp-org:service:AVTransport:";
    private static final int LIMIT = 65536;
    record Target(URI control, String service) {}

    static URI pinned(URI uri, InetAddress peer) throws IOException {
        if (!"http".equalsIgnoreCase(uri.getScheme()) || !peer.getHostAddress().equals(uri.getHost())
                || uri.getRawUserInfo() != null || uri.getRawFragment() != null || uri.getPort() == 0
                || uri.getPort() > 65535 || uri.toASCIIString().length() > 2048) throw new IOException();
        return uri;
    }

    private static boolean local(LinkProperties links, InetAddress peer) {
        if (!(peer instanceof Inet4Address) || !peer.isSiteLocalAddress()) return false;
        for (var link : links.getLinkAddresses()) if (peer.equals(link.getAddress())) return false;
        for (var link : links.getLinkAddresses()) {
            if (link.getAddress() instanceof Inet4Address && link.getPrefixLength() > 0
                    && new android.net.IpPrefix(link.getAddress(), link.getPrefixLength()).contains(peer)) return true;
        }
        return false;
    }

    static void discover(Network network, LinkProperties links, Map<String, CastSender.Device> devices,
                         BooleanSupplier allowed, long deadline) throws IOException {
        discover(network, links, devices, allowed, deadline, false);
    }

    static void discover(Network network, LinkProperties links, Map<String, CastSender.Device> devices,
                         BooleanSupplier allowed, long deadline, boolean remotes) throws IOException {
        if (links == null) throw new IOException();
        byte[] query = ("M-SEARCH * HTTP/1.1\r\nHOST: 239.255.255.250:1900\r\nMAN: \"ssdp:discover\"\r\n"
                + "MX: 1\r\nST: " + RENDERER + "1\r\n\r\n").getBytes(StandardCharsets.US_ASCII);
        try (var socket = new DatagramSocket()) {
            network.bindSocket(socket);
            socket.send(new DatagramPacket(query, query.length, InetAddress.getByName("239.255.255.250"), 1900));
            if (remotes) {
                for (String type : List.of("urn:lge-com:service:webos-second-screen:1", "urn:schemas-upnp-org:device:MainTVAgent2:1")) {
                    byte[] extra = new String(query, StandardCharsets.US_ASCII).replace(RENDERER + "1", type).getBytes(StandardCharsets.US_ASCII);
                    socket.send(new DatagramPacket(extra, extra.length, InetAddress.getByName("239.255.255.250"), 1900));
                }
            }
            var seen = new HashSet<InetAddress>();
            byte[] buffer = new byte[4096];
            for (int count = 0; count < 64 && seen.size() < 12 && allowed.getAsBoolean(); count++) {
                int left = remaining(deadline);
                if (left < 1) return;
                socket.setSoTimeout(left);
                var packet = new DatagramPacket(buffer, buffer.length);
                try { socket.receive(packet); } catch (SocketTimeoutException done) { return; }
                InetAddress peer = packet.getAddress();
                if (!local(links, peer) || seen.contains(peer)) continue;
                String reply = new String(buffer, 0, packet.getLength(), StandardCharsets.US_ASCII);
                if (!reply.startsWith("HTTP/1.1 200 ")) continue;
                for (String header : reply.split("\r?\n")) {
                    if (!header.regionMatches(true, 0, "location:", 0, 9)) continue;
                    try {
                        URI location = pinned(URI.create(header.substring(9).trim()), peer);
                        seen.add(peer);
                        if (!allowed.getAsBoolean()) return;
                        String xml = request(network.getSocketFactory(), peer, location, "", new byte[0],
                                Math.min(800, remaining(deadline)));
                        var device = remotes ? television(peer, xml) : describe(peer, location, xml);
                        if (device != null) devices.put(device.protocol() + ":" + peer.getHostAddress(), device);
                    } catch (IOException | IllegalArgumentException invalid) { }
                    break;
                }
            }
        }
    }

    private static int remaining(long deadline) {
        return (int) ((deadline - System.nanoTime()) / 1_000_000);
    }

    private static Element parse(String xml) throws IOException {
        if (xml.length() > LIMIT || xml.contains("<!DOCTYPE") || xml.contains("<!ENTITY") || xml.indexOf(0) >= 0)
            throw new IOException();
        try {
            var parser = org.xmlpull.v1.XmlPullParserFactory.newInstance().newPullParser();
            parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true);
            if (parser.getFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL)) throw new IOException();
            parser.setInput(new StringReader(xml));
            var document = DocumentBuilderFactory.newInstance().newDocumentBuilder().newDocument();
            org.w3c.dom.Node parent = document;
            for (int event = parser.nextToken(); event != XmlPullParser.END_DOCUMENT; event = parser.nextToken()) {
                switch (event) {
                    case XmlPullParser.DOCDECL -> throw new IOException();
                    case XmlPullParser.START_TAG -> {
                        if (parser.getDepth() > 64) throw new IOException();
                        parent = parent.appendChild(document.createElementNS(parser.getNamespace(), parser.getName()));
                    }
                    case XmlPullParser.END_TAG -> parent = parent.getParentNode();
                    case XmlPullParser.TEXT, XmlPullParser.CDSECT, XmlPullParser.ENTITY_REF -> {
                        String value = parser.getText();
                        if (value == null) throw new IOException();
                        if (parent != document) parent.appendChild(document.createTextNode(value));
                        else if (!value.isBlank()) throw new IOException();
                    }
                }
            }
            if (parent != document || document.getDocumentElement() == null) throw new IOException();
            return document.getDocumentElement();
        } catch (Exception invalid) { throw new IOException(invalid); }
    }

    private static String child(Element parent, String name) {
        for (var node = parent.getFirstChild(); node != null; node = node.getNextSibling()) {
            if (name.equals(node.getLocalName())) return node.getTextContent().trim();
        }
        return "";
    }

    static CastSender.Device television(InetAddress peer, String xml) throws IOException {
        var nodes = parse(xml).getElementsByTagNameNS("*", "device");
        for (int index = 0; index < nodes.getLength(); index++) {
            var device = (Element) nodes.item(index);
            String vendor = child(device, "manufacturer").toLowerCase(Locale.ROOT);
            String model = (child(device, "modelName") + " " + child(device, "modelDescription") + " "
                    + child(device, "friendlyName") + " " + child(device, "deviceType")).toLowerCase(Locale.ROOT);
            String protocol;
            if (vendor.contains("samsung") && (model.contains("tv") || model.contains("mediarenderer"))) protocol = "samsung";
            else if (vendor.startsWith("lg") && (model.contains("tv") || model.contains("webos"))) protocol = "lg";
            else continue;
            String name = child(device, "friendlyName").replaceAll("[\\p{C}\\p{Zl}\\p{Zp}]", "").trim();
            if (name.isEmpty()) name = protocol;
            return new CastSender.Device(protocol, name.substring(0, Math.min(64, name.length())),
                    new InetSocketAddress(peer, protocol.equals("lg") ? 3001 : 8002), null);
        }
        return null;
    }

    static CastSender.Device describe(InetAddress peer, URI location, String xml) throws IOException {
        Element root = parse(xml);
        String base = child(root, "URLBase");
        URI origin = base.isEmpty() ? location : pinned(URI.create(base), peer);
        var renderers = root.getElementsByTagNameNS("*", "device");
        for (int index = 0; index < renderers.getLength(); index++) {
            Element device = (Element) renderers.item(index);
            if (!child(device, "deviceType").matches(RENDERER + "[1-3]")) continue;
            var services = device.getElementsByTagNameNS("*", "service");
            for (int number = 0; number < services.getLength(); number++) {
                Element service = (Element) services.item(number);
                if (service.getParentNode().getParentNode() != device) continue;
                String type = child(service, "serviceType");
                String path = child(service, "controlURL");
                if (!type.matches(TRANSPORT + "[1-3]") || path.isEmpty()) continue;
                URI control = pinned(origin.resolve(path), peer);
                String label = child(device, "friendlyName").replaceAll("[\\p{C}\\p{Zl}\\p{Zp}]", "").trim();
                if (label.isEmpty()) label = "TV";
                return new CastSender.Device("dlna", label.substring(0, Math.min(64, label.length())),
                        new InetSocketAddress(peer, port(control)), new Target(control, type));
            }
        }
        throw new IOException();
    }

    private static int port(URI uri) { return uri.getPort() < 0 ? 80 : uri.getPort(); }

    private static String escape(String value) {
        return value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    static String play(SocketFactory sockets, CastSender.Device device, String url, String mime,
                       BooleanSupplier allowed) throws IOException {
        Target target = device.target();
        String metadata = "<DIDL-Lite xmlns=\"urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/\" "
                + "xmlns:dc=\"http://purl.org/dc/elements/1.1/\" xmlns:upnp=\"urn:schemas-upnp-org:metadata-1-0/upnp/\">"
                + "<item id=\"1\" parentID=\"0\" restricted=\"1\"><dc:title>Neron Cast</dc:title>"
                + "<upnp:class>object.item." + (mime.startsWith("audio/") ? "audioItem" : "videoItem")
                + "</upnp:class><res protocolInfo=\"http-get:*:" + mime + ":*\">" + escape(url) + "</res></item></DIDL-Lite>";
        for (String action : List.of("SetAVTransportURI", "Play")) {
            if (!allowed.getAsBoolean()) return "blocked";
            String args = action.equals("Play") ? "<Speed>1</Speed>" : "<CurrentURI>" + escape(url)
                    + "</CurrentURI><CurrentURIMetaData>" + escape(metadata) + "</CurrentURIMetaData>";
            String body = "<s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\" "
                    + "s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\"><s:Body><u:" + action
                    + " xmlns:u=\"" + target.service + "\"><InstanceID>0</InstanceID>" + args + "</u:" + action
                    + "></s:Body></s:Envelope>";
            String reply = request(sockets, device.address().getAddress(), target.control, target.service + "#" + action,
                    body.getBytes(StandardCharsets.UTF_8), 4500);
            Element response = parse(reply);
            if (response.getElementsByTagNameNS("*", "Fault").getLength() != 0
                    || response.getElementsByTagNameNS(target.service, action + "Response").getLength() != 1) throw new IOException();
        }
        return allowed.getAsBoolean() ? "accepted" : "blocked";
    }

    private static String request(SocketFactory sockets, InetAddress peer, URI uri, String action, byte[] body,
                                  int timeout) throws IOException {
        if (timeout < 1) throw new SocketTimeoutException();
        pinned(uri, peer);
        try (var socket = sockets.createSocket()) {
            var timer = new Timer(true);
            try {
                timer.schedule(new TimerTask() {
                    public void run() { try { socket.close(); } catch (IOException ignored) {} }
                }, timeout);
                socket.connect(new InetSocketAddress(peer, port(uri)), timeout);
                String path = uri.toASCIIString().substring(uri.getScheme().length() + 3 + uri.getRawAuthority().length());
                if (!path.startsWith("/")) path = "/" + path;
                String headers = (action.isEmpty() ? "GET " : "POST ") + path + " HTTP/1.1\r\nHost: " + uri.getRawAuthority()
                        + "\r\nConnection: close\r\n" + (action.isEmpty() ? "" : "Content-Type: text/xml; charset=\"utf-8\"\r\n"
                        + "SOAPACTION: \"" + action + "\"\r\nContent-Length: " + body.length + "\r\n") + "\r\n";
                var output = socket.getOutputStream();
                output.write(headers.getBytes(StandardCharsets.US_ASCII));
                output.write(body);
                return read(new BufferedInputStream(socket.getInputStream()));
            } finally { timer.cancel(); }
        }
    }

    private static String line(InputStream input) throws IOException {
        var text = new StringBuilder();
        while (text.length() < 4096) {
            int next = input.read();
            if (next < 0) throw new EOFException();
            if (next == '\n') return text.toString().trim();
            text.append((char) next);
        }
        throw new IOException();
    }

    static String read(InputStream input) throws IOException {
        if (!line(input).matches("HTTP/1\\.[01] 200( .*)?")) throw new IOException();
        int length = -1;
        boolean chunks = false;
        for (int count = 0; ; count++) {
            if (count > 64) throw new IOException();
            String header = line(input).toLowerCase(Locale.ROOT);
            if (header.isEmpty()) break;
            if (header.startsWith("content-length:")) length = Integer.parseInt(header.substring(15).trim());
            if (header.startsWith("transfer-encoding:")) chunks = header.substring(18).trim().equals("chunked");
        }
        var data = new ByteArrayOutputStream();
        do {
            int size = chunks ? Integer.parseInt(line(input).split(";", 2)[0], 16) : length;
            if (size == 0) break;
            if (size > LIMIT - data.size() || size < (chunks ? 0 : -1)) throw new IOException();
            byte[] bytes = input.readNBytes(size < 0 ? LIMIT + 1 : size);
            if (bytes.length > LIMIT || (size >= 0 && bytes.length != size)) throw new IOException();
            data.write(bytes);
            if (chunks && !line(input).isEmpty()) throw new IOException();
        } while (chunks);
        return data.toString("UTF-8");
    }
}
