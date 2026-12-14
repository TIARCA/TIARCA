package io.mrarm.irc.upnp;

import android.util.Log;

import org.xml.sax.SAXException;

import java.io.IOException;
import java.net.DatagramSocket;
import java.net.InetSocketAddress;
import java.net.URL;
import java.util.Random;

import javax.xml.transform.TransformerException;

import io.mrarm.irc.upnp.rpc.UPnPRPCError;
import io.mrarm.irc.upnp.rpc.UPnPRemoteCall;
import io.mrarm.irc.util.DiagnosticLog;

public class PortMapper {

    public static PortMappingResult mapPort(PortMappingRequest request) throws IOException {
        DiagnosticLog.i("UPNP", () -> "Port mapping start protocol=" + request.mProtocol +
                ", internalPort=" + request.mInternalPort + ", preferredExternalPort=" +
                request.mPreferredExternalPort);
        SSDPDiscovery discovery = new SSDPDiscovery();
        int deviceCount = 0;
        try {
            discovery.bind();
            final int discoveryAttempts = 2;
            for (int discoveryAttempt = 1; discoveryAttempt <= discoveryAttempts;
                 discoveryAttempt++) {
                final int currentDiscoveryAttempt = discoveryAttempt;
                discovery.setReceiveTimeout(3);
                discovery.sendSearch(UPnPTypes.UPNP_INTERNET_GATEWAY_DEVICE_V2, 2);
                discovery.sendSearch(UPnPTypes.UPNP_INTERNET_GATEWAY_DEVICE_V1, 2);
                DiagnosticLog.d("UPNP", () ->
                        "SSDP search sent attempt=" + currentDiscoveryAttempt +
                                " targets=IGDv2,IGDv1");

                SSDPDiscovery.Response response;
                while ((response = discovery.receive()) != null) {
                    deviceCount++;
                    final int currentDevice = deviceCount;
                    DiagnosticLog.d("UPNP", () ->
                            "SSDP response received index=" + currentDevice);
                    Log.d("PortMapper", "Found device using SSDP: " +
                            response.getDescriptionLocation());
                    UPnPDeviceDescription.Service service = getWANService(response);
                    if (service == null) {
                        Log.d("PortMapper", "Skipping device");
                        DiagnosticLog.d("UPNP", () ->
                                "Gateway candidate skipped: no supported WAN service");
                        continue;
                    }
                    final String serviceType = service.getServiceType();
                    DiagnosticLog.d("UPNP", () ->
                            "Supported WAN service found type=" + serviceType);
                    Log.d("DCCManager", "Found a valid service: " + service.getControlURL());

                    URL controlDescURL = new URL(new URL(response.getDescriptionLocation()),
                            service.getSCPDURL());
                    UPnPServiceControlDescription controlDescription =
                            new UPnPServiceControlDescription();
                    try {
                        controlDescription.loadFromUrl(controlDescURL.toString());
                        DiagnosticLog.d("UPNP", () ->
                                "Service control description loaded");
                    } catch (IOException | SAXException e) {
                        Log.w("PortMapper", "Failed to fetch service control description");
                        e.printStackTrace();
                        DiagnosticLog.w("UPNP", () ->
                                "Service control description unavailable; continuing with fallback mapping",
                                e);
                        controlDescription = null;
                    }

                    URL serviceURL = new URL(new URL(response.getDescriptionLocation()),
                            service.getControlURL());
                    String localIP = resolveLocalIP(serviceURL);
                    DiagnosticLog.d("UPNP", () -> "Local gateway route resolved");
                    String externalIP;
                    try {
                        externalIP = UPnPRemoteCall.externalAddress(serviceURL, serviceType);
                        DiagnosticLog.d("UPNP", () -> "External address query succeeded");
                    } catch (Exception e) {
                        Log.w("PortMapper", "Failed to send GetExternalIPAddressCall request");
                        e.printStackTrace();
                        DiagnosticLog.w("UPNP", () -> "External address query failed", e);
                        continue;
                    }

                    if (controlDescription != null &&
                            controlDescription.findAction(UPnPRemoteCall.ADD_ANY) !=
                                    null) {
                        DiagnosticLog.d("UPNP", () -> "Trying AddAnyPortMapping");
                        try {
                            final int reservedPort = addMapping(serviceURL, serviceType, request,
                                    localIP, request.mPreferredExternalPort, true);
                            DiagnosticLog.i("UPNP", () ->
                                    "AddAnyPortMapping succeeded externalPort=" + reservedPort);
                            return new PortMappingResult(request, externalIP, reservedPort,
                                    service.getServiceType(), serviceURL);
                        } catch (Exception e) {
                            Log.w("PortMapper", "Failed to send AddAnyPortMapping request");
                            e.printStackTrace();
                            DiagnosticLog.w("UPNP", () -> "AddAnyPortMapping failed", e);
                        }
                    }

                    int attempt = 0;
                    do {
                        final int currentAttempt = attempt + 1;
                        DiagnosticLog.d("UPNP", () ->
                                "Trying AddPortMapping attempt=" + currentAttempt);
                        try {
                            int preferredPort = attempt == 0 ? request.mPreferredExternalPort :
                                    1024 + new Random().nextInt(65535 - 1024);
                            final int externalPort = addMapping(serviceURL, serviceType, request,
                                    localIP, preferredPort, false);
                            DiagnosticLog.i("UPNP", () ->
                                    "AddPortMapping succeeded attempt=" + currentAttempt +
                                            ", externalPort=" + externalPort);
                            return new PortMappingResult(request, externalIP, externalPort,
                                    service.getServiceType(), serviceURL);
                        } catch (Exception e) {
                            if (e instanceof UPnPRPCError) {
                                int errorCode = ((UPnPRPCError) e).getErrorCode();
                                Log.w("PortMapper", "UPnP Error: " + errorCode + " " +
                                        ((UPnPRPCError) e).getErrorDescription());
                                DiagnosticLog.w("UPNP", () ->
                                        "AddPortMapping RPC failure attempt=" + currentAttempt +
                                                ", code=" + errorCode, e);
                            } else {
                                DiagnosticLog.w("UPNP", () ->
                                        "AddPortMapping failed attempt=" + currentAttempt, e);
                            }
                            Log.w("PortMapper", "Failed to send AddPortMapping request");
                            e.printStackTrace();
                        }
                        attempt++;
                    } while (attempt < 3);
                }
            }
        } finally {
            discovery.close();
        }

        final int finalDeviceCount = deviceCount;
        DiagnosticLog.w("UPNP", () ->
                "Port mapping failed: no supported gateway succeeded; responses=" +
                        finalDeviceCount, null);
        throw new IOException("No supported gateway found");
    }

    private static int addMapping(URL url, String type, PortMappingRequest request,
                                  String localIP, int externalPort, boolean any)
            throws IOException, SAXException, TransformerException, UPnPRPCError {
        int lease = any || UPnPTypes.UPNP_WAN_IP_CONNECTION_V2.equals(type) ? 3600 : 0;
        return UPnPRemoteCall.addMapping(url, type, any, externalPort, request.mProtocol,
                request.mInternalPort, localIP, request.mDescription, lease);
    }

    public static void removePortMapping(String serviceType, URL serviceURL,
                                         int port, String protocol)
            throws IOException, TransformerException, UPnPRPCError, SAXException {
        DiagnosticLog.d("UPNP", () ->
                "Removing port mapping protocol=" + protocol + ", externalPort=" + port);
        UPnPRemoteCall.removeMapping(serviceURL, serviceType, port, protocol);
        DiagnosticLog.d("UPNP", () -> "Port mapping removed externalPort=" + port);
    }

    public static void removePortMapping(PortMappingResult result) throws UPnPRPCError,
            SAXException, TransformerException, IOException {
        removePortMapping(result.mServiceType, result.mServiceURL, result.getExternalPort(),
                result.getRequest().mProtocol);
    }

    private static UPnPDeviceDescription.Service getWANService(
            SSDPDiscovery.Response ssdpResponese) {
        UPnPDeviceDescription description = new UPnPDeviceDescription();
        try {
            description.loadFromUrl(ssdpResponese.getDescriptionLocation());
        } catch (Exception ex) {
            Log.w("PortMapper", "Failed to fetch description");
            ex.printStackTrace();
            DiagnosticLog.w("UPNP", () -> "Gateway description fetch failed", ex);
            return null;
        }
        UPnPDeviceDescription wanDevice = description
                .findDeviceByType(UPnPTypes.UPNP_WAN_CONNECTION_DEVICE_V2);
        if (wanDevice == null)
            wanDevice = description.findDeviceByType(
                    UPnPTypes.UPNP_WAN_CONNECTION_DEVICE_V1);
        if (wanDevice == null) {
            Log.d("PortMapper", "Root device has no WAN connection device");
            DiagnosticLog.d("UPNP", () -> "Gateway has no WAN connection device");
            return null;
        }
        UPnPDeviceDescription.Service serviceIP =
                wanDevice.getServiceByType(UPnPTypes.UPNP_WAN_IP_CONNECTION_V2);
        if (serviceIP != null)
            return serviceIP;
        serviceIP = wanDevice.getServiceByType(UPnPTypes.UPNP_WAN_IP_CONNECTION_V1);
        UPnPDeviceDescription.Service servicePPP =
                wanDevice.getServiceByType(UPnPTypes.UPNP_WAN_PPP_CONNECTION_V1);
        if (serviceIP != null || servicePPP != null)
            return (servicePPP != null ? servicePPP : serviceIP);
        Log.d("PortMapper", "Device has no WAN IP or PPP connection service");
        DiagnosticLog.d("UPNP", () -> "Gateway has no supported WAN IP/PPP service");
        return null;
    }

    private static String resolveLocalIP(URL targetUrl) throws IOException {
        DatagramSocket socket = null;
        try {
            socket = new DatagramSocket();
            socket.connect(new InetSocketAddress(
                    UPnPHttpClient.resolveLocalAddress(targetUrl),
                    UPnPHttpClient.getEffectivePort(targetUrl)));
            return socket.getLocalAddress().getHostAddress();
        } finally {
            if (socket != null)
                socket.close();
        }
    }

    public static class PortMappingRequest {

        private int mInternalPort;
        private int mPreferredExternalPort;
        private String mDescription;
        private String mProtocol;

        public PortMappingRequest(String protocol, int internalPort, int preferredExternalPort,
                                  String description) {
            mProtocol = protocol;
            mInternalPort = internalPort;
            mPreferredExternalPort = preferredExternalPort;
            mDescription = description;
        }

    }

    public static class PortMappingResult {

        private PortMappingRequest mRequest;
        private int mExternalPort;
        private String mExternalIP;
        private String mServiceType;
        private URL mServiceURL;

        public PortMappingResult(PortMappingRequest request, String externalIP, int externalPort,
                                 String serviceType, URL serviceURL) {
            mRequest = request;
            mExternalPort = externalPort;
            mExternalIP = externalIP;
            mServiceType = serviceType;
            mServiceURL = serviceURL;
        }

        public PortMappingRequest getRequest() {
            return mRequest;
        }

        public String getExternalIP() {
            return mExternalIP;
        }

        public int getExternalPort() {
            return mExternalPort;
        }

    }

}
