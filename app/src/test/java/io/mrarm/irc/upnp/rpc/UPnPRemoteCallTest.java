package io.mrarm.irc.upnp.rpc;

import org.junit.Test;
import org.w3c.dom.Element;
import java.nio.charset.StandardCharsets;
import java.io.IOException;

import static org.junit.Assert.*;

public class UPnPRemoteCallTest {
    private static final String SERVICE = "urn:schemas-upnp-org:service:WANIPConnection:2";

    @Test
    public void mappingWireArgumentsStayOrdered() {
        Element envelope = UPnPRemoteCall.buildDocument(SERVICE, UPnPRemoteCall.ADD_ANY,
                UPnPRemoteCall.mappingArguments(1234, "TCP", 4321, "192.168.1.2",
                        "DCC & test", 3600)).getDocumentElement();
        Element action = (Element) envelope.getFirstChild().getFirstChild();
        assertEquals(SERVICE, action.getNamespaceURI());
        assertEquals("AddAnyPortMapping", action.getLocalName());
        String[] names = {"NewRemoteHost", "NewExternalPort", "NewProtocol", "NewInternalPort",
                "NewInternalClient", "NewEnabled", "NewPortMappingDescription", "NewLeaseDuration"};
        String[] values = {"", "1234", "TCP", "4321", "192.168.1.2", "1", "DCC & test", "3600"};
        assertEquals(names.length, action.getChildNodes().getLength());
        for (int i = 0; i < names.length; i++) {
            assertEquals(names[i], action.getChildNodes().item(i).getNodeName());
            assertEquals(values[i], action.getChildNodes().item(i).getTextContent());
        }
    }

    @Test
    public void responseAndFaultAreDistinguished() throws Exception {
        Element body = parse("<u:AddAnyPortMappingResponse xmlns:u=\"" + SERVICE +
                "\"><NewReservedPort>5678</NewReservedPort></u:AddAnyPortMappingResponse>");
        assertEquals("5678", UPnPRemoteCall.response(body, "AddAnyPortMapping").getTextContent());
        try {
            UPnPRemoteCall.response(body, "GetExternalIPAddress");
            fail("Missing response");
        } catch (IOException expected) {}
        try {
            parse("<s:Fault><detail><UPnPError><errorCode>718</errorCode>" +
                    "<errorDescription>ConflictInMappingEntry</errorDescription>" +
                    "</UPnPError></detail></s:Fault>");
            fail("SOAP fault accepted");
        } catch (UPnPRPCError error) {
            assertEquals(718, error.getErrorCode());
            assertEquals("ConflictInMappingEntry", error.getErrorDescription());
        }
    }

    private static Element parse(String payload) throws Exception {
        return UPnPRemoteCall.parseBody(("<s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\">" +
                "<s:Body>" + payload + "</s:Body></s:Envelope>").getBytes(StandardCharsets.UTF_8));
    }
}
