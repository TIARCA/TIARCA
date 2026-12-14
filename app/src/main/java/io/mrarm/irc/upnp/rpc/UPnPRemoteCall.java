package io.mrarm.irc.upnp.rpc;

import android.util.Log;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.xml.sax.SAXException;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.StringWriter;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import javax.xml.transform.OutputKeys;
import javax.xml.transform.Transformer;
import javax.xml.transform.TransformerException;
import javax.xml.transform.TransformerFactory;
import javax.xml.transform.dom.DOMSource;
import javax.xml.transform.stream.StreamResult;

import io.mrarm.irc.upnp.UPnPHttpClient;
import io.mrarm.irc.upnp.XMLParseHelper;

/** The four WAN control actions share the same SOAP transport and argument encoding. */
public final class UPnPRemoteCall {
    private static final String NS_SOAP = "http://schemas.xmlsoap.org/soap/envelope/";
    public static final String ADD_ANY = "AddAnyPortMapping";
    public static final String PROTOCOL_TCP = "TCP";

    private UPnPRemoteCall() {}

    public static String externalAddress(URL endpoint, String service)
            throws IOException, SAXException, TransformerException, UPnPRPCError {
        Element body = send(endpoint, service, "GetExternalIPAddress");
        return XMLParseHelper.getChildElementValue(response(body, "GetExternalIPAddress"),
                "NewExternalIPAddress", null);
    }

    public static int addMapping(URL endpoint, String service, boolean any, int externalPort,
                                 String protocol, int internalPort, String client,
                                 String description, int lease)
            throws IOException, SAXException, TransformerException, UPnPRPCError {
        if (externalPort == -1 || internalPort == -1 || protocol == null || client == null)
            throw new IllegalArgumentException("Invalid UPnP mapping");
        String action = any ? ADD_ANY : "AddPortMapping";
        Element body = send(endpoint, service, action, mappingArguments(externalPort, protocol,
                internalPort, client, description, lease));
        return any ? Integer.parseInt(XMLParseHelper.getChildElementValue(response(body, action),
                "NewReservedPort", "")) : externalPort;
    }

    public static void removeMapping(URL endpoint, String service, int port, String protocol)
            throws IOException, SAXException, TransformerException, UPnPRPCError {
        if (port == -1 || protocol == null)
            throw new IllegalArgumentException("Invalid UPnP mapping");
        send(endpoint, service, "DeletePortMapping", "NewRemoteHost", "",
                "NewExternalPort", String.valueOf(port), "NewProtocol", protocol);
    }

    static String[] mappingArguments(int externalPort, String protocol, int internalPort,
                                     String client, String description, int lease) {
        return new String[] {"NewRemoteHost", "", "NewExternalPort", String.valueOf(externalPort),
                "NewProtocol", protocol, "NewInternalPort", String.valueOf(internalPort),
                "NewInternalClient", client, "NewEnabled", "1",
                "NewPortMappingDescription", description != null ? description : "",
                "NewLeaseDuration", String.valueOf(lease)};
    }

    private static Element send(URL endpoint, String service, String action, String... arguments)
            throws IOException, SAXException, TransformerException, UPnPRPCError {
        String soapAction = service + "#" + action;
        Log.d("UPnPRemoteCall", "Request action: " + soapAction);
        Transformer transformer = TransformerFactory.newInstance().newTransformer();
        transformer.setOutputProperty(OutputKeys.METHOD, "xml");
        transformer.setOutputProperty(OutputKeys.ENCODING, "UTF-8");
        StringWriter writer = new StringWriter();
        transformer.transform(new DOMSource(buildDocument(service, action, arguments)),
                new StreamResult(writer));
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("Content-Type", "text/xml; charset=\"utf-8\"");
        headers.put("SOAPAction", "\"" + soapAction + "\"");
        UPnPHttpClient.Response reply = UPnPHttpClient.post(endpoint, headers,
                writer.toString().getBytes(StandardCharsets.UTF_8));
        Log.d("UPnPRemoteCall", "Response status: " + reply.getStatusCode());
        return parseBody(reply.getBody());
    }

    static Element parseBody(byte[] bytes) throws IOException, SAXException, UPnPRPCError {
        if (bytes.length == 0)
            throw new IOException("Empty UPnP RPC response");
        Document doc;
        try {
            doc = factory().newDocumentBuilder().parse(new ByteArrayInputStream(bytes));
        } catch (ParserConfigurationException e) {
            throw new IOException("Cannot initialize UPnP XML parser", e);
        }
        if (!"Envelope".equals(doc.getDocumentElement().getLocalName()))
            throw new IOException("Invalid reply");
        Element body = XMLParseHelper.findChildElement(doc.getDocumentElement(), "Body");
        if (body == null)
            throw new IOException("Missing SOAP body");
        Element fault = XMLParseHelper.findChildElement(body, "Fault");
        if (fault != null)
            throw new UPnPRPCError(fault);
        return body;
    }

    static Element response(Element body, String action) throws IOException {
        Element result = XMLParseHelper.findChildElement(body, action + "Response");
        if (result == null)
            throw new IOException("No response element");
        return result;
    }

    private static DocumentBuilderFactory factory() {
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(true);
        return factory;
    }

    static Document buildDocument(String service, String action, String... arguments) {
        Document doc;
        try {
            doc = factory().newDocumentBuilder().getDOMImplementation()
                    .createDocument(NS_SOAP, "s:Envelope", null);
        } catch (ParserConfigurationException e) {
            throw new IllegalStateException(e);
        }
        Element envelope = doc.getDocumentElement();
        envelope.setAttribute("s:encodingStyle", "http://schemas.xmlsoap.org/soap/encoding/");
        Element body = doc.createElementNS(NS_SOAP, "s:Body");
        envelope.appendChild(body);
        Element request = doc.createElementNS(service, "u:" + action);
        body.appendChild(request);
        for (int i = 0; i < arguments.length; i += 2) {
            Element arg = doc.createElement(arguments[i]);
            arg.setTextContent(arguments[i + 1]);
            request.appendChild(arg);
        }
        return doc;
    }
}
