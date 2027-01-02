package io.mrarm.irc.upnp;

import org.xml.sax.Attributes;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;
import org.xml.sax.XMLReader;
import org.xml.sax.ext.DefaultHandler2;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.URL;
import java.util.ArrayDeque;
import java.util.ArrayList;

import javax.xml.parsers.ParserConfigurationException;
import javax.xml.parsers.SAXParserFactory;

/** Stream the two UPnP descriptions without retaining a device or action tree. */
final class UPnPDescription extends DefaultHandler2 {
    static final class Service {
        String type, controlURL, scpdURL;

        int priority() {
            if (UPnPTypes.UPNP_WAN_IP_CONNECTION_V2.equals(type)) return 3;
            if (UPnPTypes.UPNP_WAN_PPP_CONNECTION_V1.equals(type)) return 2;
            if (UPnPTypes.UPNP_WAN_IP_CONNECTION_V1.equals(type)) return 1;
            return 0;
        }
    }

    private static final class Device {
        final int depth, order;
        String type;
        Service best;
        Device(int depth, int order) {
            this.depth = depth;
            this.order = order;
        }
    }

    private final String action;
    private final ArrayList<String> path = new ArrayList<>();
    private final ArrayDeque<Device> devices = new ArrayDeque<>();
    private final StringBuilder text = new StringBuilder();
    private Service service, selected;
    private int serviceDepth, order, selectedOrder, selectedVersion;
    private boolean supported;

    private UPnPDescription(String action) {
        this.action = action;
    }

    static Service gateway(URL url) throws IOException, SAXException {
        return parseGateway(fetch(url));
    }

    static boolean supports(URL url, String action) throws IOException, SAXException {
        return parseAction(fetch(url), action);
    }

    private static byte[] fetch(URL url) throws IOException {
        UPnPHttpClient.Response response = UPnPHttpClient.get(url);
        response.requireSuccess();
        return response.getBody();
    }

    static Service parseGateway(byte[] bytes) throws IOException, SAXException {
        UPnPDescription parser = new UPnPDescription(null);
        parser.parse(bytes);
        return parser.selected;
    }

    static boolean parseAction(byte[] bytes, String action) throws IOException, SAXException {
        UPnPDescription parser = new UPnPDescription(action);
        parser.parse(bytes);
        return parser.supported;
    }

    private void parse(byte[] bytes) throws IOException, SAXException {
        try {
            SAXParserFactory factory = SAXParserFactory.newInstance();
            factory.setNamespaceAware(true);
            XMLReader reader = factory.newSAXParser().getXMLReader();
            reader.setFeature("http://xml.org/sax/features/external-general-entities", false);
            reader.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
            reader.setProperty("http://xml.org/sax/properties/lexical-handler", this);
            reader.setContentHandler(this);
            reader.parse(new InputSource(new ByteArrayInputStream(bytes)));
        } catch (ParserConfigurationException e) {
            throw new IOException("Cannot initialize UPnP description parser", e);
        }
    }

    @Override public void startDTD(String name, String publicId, String systemId)
            throws SAXException {
        throw new SAXException("DTD not allowed in UPnP descriptions");
    }

    @Override public void startElement(String uri, String name, String qName, Attributes attrs) {
        path.add(name);
        text.setLength(0);
        if (action != null) return;
        int depth = path.size();
        Device parent = devices.peek();
        if ("device".equals(name) && ((depth == 2 && at(1, "root")) ||
                (parent != null && depth == parent.depth + 2 && at(depth - 1, "deviceList")))) {
            devices.push(new Device(depth, order++));
        } else if ("service".equals(name) && parent != null && depth == parent.depth + 2
                && at(depth - 1, "serviceList")) {
            service = new Service();
            serviceDepth = depth;
        }
    }

    private boolean at(int depth, String name) {
        return depth > 0 && path.get(depth - 1).equals(name);
    }

    @Override public void characters(char[] ch, int start, int length) {
        text.append(ch, start, length);
    }

    @Override public void endElement(String uri, String name, String qName) {
        int depth = path.size();
        if (action != null) {
            if (depth == 4 && at(1, "scpd") && at(2, "actionList") && at(3, "action")
                    && "name".equals(name) && action.equals(text.toString().trim()))
                supported = true;
        } else {
            Device device = devices.peek();
            if (service != null && depth == serviceDepth + 1) {
                switch (name) {
                    case "serviceType": service.type = text.toString().trim(); break;
                    case "controlURL": service.controlURL = text.toString().trim(); break;
                    case "SCPDURL": service.scpdURL = text.toString().trim(); break;
                }
            } else if (service != null && depth == serviceDepth) {
                if (service.priority() > (device.best == null ? 0 : device.best.priority()))
                    device.best = service;
                service = null;
            } else if (device != null && depth == device.depth + 1 && "deviceType".equals(name)) {
                device.type = text.toString().trim();
            } else if (device != null && depth == device.depth) {
                devices.pop();
                int version = UPnPTypes.UPNP_WAN_CONNECTION_DEVICE_V2.equals(device.type) ? 2 :
                        UPnPTypes.UPNP_WAN_CONNECTION_DEVICE_V1.equals(device.type) ? 1 : 0;
                // Preserve the first device of the highest supported version, even if it
                // has no supported service. Device start order is preorder, not close order.
                if (version > selectedVersion || (version > 0 && version == selectedVersion
                        && device.order < selectedOrder)) {
                    selectedVersion = version;
                    selectedOrder = device.order;
                    selected = device.best;
                }
            }
        }
        path.remove(depth - 1);
        text.setLength(0);
    }
}
