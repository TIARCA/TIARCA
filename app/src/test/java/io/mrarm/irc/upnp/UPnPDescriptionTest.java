package io.mrarm.irc.upnp;

import org.junit.Test;
import org.xml.sax.SAXException;
import java.nio.charset.StandardCharsets;

import static org.junit.Assert.*;

public class UPnPDescriptionTest {
    private static byte[] xml(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    private static String service(String type, String control) {
        return "<service><serviceType>" + type + "</serviceType><controlURL>" + control
                + "</controlURL><SCPDURL>/scpd.xml</SCPDURL></service>";
    }

    private static String device(String type, String services, String children) {
        return "<device><deviceType>" + type + "</deviceType><serviceList>" + services
                + "</serviceList><deviceList>" + children + "</deviceList></device>";
    }

    @Test public void choosesV2DeviceAndPreferredService() throws Exception {
        String v1 = device(UPnPTypes.UPNP_WAN_CONNECTION_DEVICE_V1,
                service(UPnPTypes.UPNP_WAN_IP_CONNECTION_V2, "/old"), "");
        String v2 = device(UPnPTypes.UPNP_WAN_CONNECTION_DEVICE_V2,
                service(UPnPTypes.UPNP_WAN_IP_CONNECTION_V1, "/ip1")
                + service(UPnPTypes.UPNP_WAN_PPP_CONNECTION_V1, "/ppp")
                + service(UPnPTypes.UPNP_WAN_IP_CONNECTION_V2, "/ip2"), "");
        UPnPDescription.Service result = UPnPDescription.parseGateway(xml(
                "<root xmlns='urn:schemas-upnp-org:device-1-0'>"
                + device("gateway", "", v1 + v2) + "</root>"));
        assertEquals("/ip2", result.controlURL);
        assertEquals("/scpd.xml", result.scpdURL);
        assertEquals(UPnPTypes.UPNP_WAN_IP_CONNECTION_V2, result.type);
    }

    @Test public void pppTakesPriorityAndFirstDeviceWins() throws Exception {
        String first = device(UPnPTypes.UPNP_WAN_CONNECTION_DEVICE_V1,
                service(UPnPTypes.UPNP_WAN_IP_CONNECTION_V1, "/ip")
                + service(UPnPTypes.UPNP_WAN_PPP_CONNECTION_V1, "/ppp"),
                device(UPnPTypes.UPNP_WAN_CONNECTION_DEVICE_V1,
                        service(UPnPTypes.UPNP_WAN_IP_CONNECTION_V2, "/nested"), ""));
        assertEquals("/ppp", UPnPDescription.parseGateway(xml("<root>" + first + "</root>")).controlURL);
    }

    @Test public void onlyDirectActionNamesCount() throws Exception {
        byte[] source = xml("<scpd xmlns='urn:schemas-upnp-org:service-1-0'><actionList>"
                + "<action><name>DeletePortMapping</name><argumentList><argument>"
                + "<name>AddAnyPortMapping</name></argument></argumentList></action></actionList></scpd>");
        assertFalse(UPnPDescription.parseAction(source, "AddAnyPortMapping"));
        assertTrue(UPnPDescription.parseAction(source, "DeletePortMapping"));
        assertFalse(UPnPDescription.parseAction(xml("<scpd/>"), "AddAnyPortMapping"));
    }

    @Test public void rejectsDtdAndMalformedXml() throws Exception {
        for (String invalid : new String[] {
                "<!DOCTYPE scpd [<!ENTITY x 'test'>]><scpd>&x;</scpd>",
                "<scpd><actionList></scpd>"}) {
            try {
                UPnPDescription.parseAction(xml(invalid), "test");
                fail("Invalid description accepted");
            } catch (SAXException expected) {}
        }
    }

    @Test public void doesNotUseAnUnsupportedDevice() throws Exception {
        assertNull(UPnPDescription.parseGateway(xml("<root>"
                + device("other", service(UPnPTypes.UPNP_WAN_IP_CONNECTION_V2, "/unrelated"), "")
                + "</root>")));
    }
}
