package com.github.serezhka.airplay.server.discovery;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import javax.jmdns.JmDNS;
import javax.jmdns.ServiceInfo;
import java.io.IOException;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.SocketException;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;

/**
 * Registers airplay/airtunes service mdns
 */
@Slf4j
@RequiredArgsConstructor
public class MdnsAdvertiser {

    private static final String AIRPLAY_SERVICE_TYPE = "._airplay._tcp.local";
    private static final String AIRTUNES_SERVICE_TYPE = "._raop._tcp.local";
    private static final long WATCH_INTERVAL_SECONDS = 5;
    private static final long SUSPEND_JUMP_MILLIS = 30_000;

    private final String serverName;
    private final boolean hlsEnabled;
    private final String pairingPublicKey;
    private final boolean mdnsLoopback;

    private final Map<InetAddress, JmDNS> active = new LinkedHashMap<>();
    private ScheduledExecutorService watcher;
    private int advertisedPort;
    private volatile boolean running;
    private long lastTickWallMillis;
    private long lastTickMonoNanos;

    public synchronized void start(int airTunesPort) throws Exception {
        advertisedPort = airTunesPort;
        running = true;
        lastTickWallMillis = System.currentTimeMillis();
        lastTickMonoNanos = System.nanoTime();
        log.info("HLS {} features {} pk {}", hlsEnabled ? "enabled" : "disabled",
                AdvertisedReceiver.featuresTxt(hlsEnabled), pairingPublicKey);
        reconcile(false);
        watcher = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "airplay-mdns-watch");
            t.setDaemon(true);
            return t;
        });
        watcher.scheduleWithFixedDelay(this::watchNetworkAndResume,
                WATCH_INTERVAL_SECONDS, WATCH_INTERVAL_SECONDS, TimeUnit.SECONDS);
    }

    public synchronized void stop() {
        running = false;
        if (watcher != null) {
            watcher.shutdownNow();
            watcher = null;
        }
        closeAll();
    }

    private synchronized void watchNetworkAndResume() {
        if (!running) {
            return;
        }
        long nowWall = System.currentTimeMillis();
        long nowMono = System.nanoTime();
        long wallDelta = nowWall - lastTickWallMillis;
        long monoDelta = TimeUnit.NANOSECONDS.toMillis(nowMono - lastTickMonoNanos);
        lastTickWallMillis = nowWall;
        lastTickMonoNanos = nowMono;
        boolean resumed = detectSleepResume(wallDelta, monoDelta);
        if (resumed) {
            log.info("System resume or long pause detected (wall {} ms, mono {} ms); refreshing mDNS",
                    wallDelta, monoDelta);
        }
        try {
            reconcile(resumed);
        } catch (Exception e) {
            log.debug("mDNS refresh failed: {}", e.toString());
        }
    }

    static boolean detectSleepResume(long wallDeltaMillis, long monoDeltaMillis) {
        return Math.abs(wallDeltaMillis - monoDeltaMillis) >= SUSPEND_JUMP_MILLIS
                || wallDeltaMillis >= SUSPEND_JUMP_MILLIS;
    }

    private void reconcile(boolean forceRefresh) throws SocketException {
        Map<InetAddress, String> desired = collectAddresses();
        if (forceRefresh) {
            closeAll();
        } else {
            Set<InetAddress> stale = new LinkedHashSet<>();
            for (InetAddress addr : active.keySet()) {
                if (!desired.containsKey(addr)) {
                    stale.add(addr);
                }
            }
            for (InetAddress addr : stale) {
                closeOne(addr, active.remove(addr));
            }
        }
        for (Map.Entry<InetAddress, String> entry : desired.entrySet()) {
            InetAddress addr = entry.getKey();
            if (active.containsKey(addr)) {
                continue;
            }
            registerOn(addr, entry.getValue(), advertisedPort);
        }
    }

    private Map<InetAddress, String> collectAddresses() throws SocketException {
        Map<InetAddress, String> addresses = new LinkedHashMap<>();
        NetworkInterface.networkInterfaces()
                .filter(networkInterfaceFilter())
                .forEach(ni -> {
                    byte[] hw;
                    try {
                        hw = ni.getHardwareAddress();
                    } catch (SocketException e) {
                        hw = null;
                    }
                    String mac = hardwareAddressBytesToString(hw);
                    ni.inetAddresses()
                            .filter(inetAddressFilter())
                            .forEach(addr -> addresses.putIfAbsent(addr, mac));
                });
        return addresses;
    }

    private void registerOn(InetAddress inetAddress, String mac, int airTunesPort) {
        try {
            JmDNS jmDNS = JmDNS.create(inetAddress);
            jmDNS.registerService(ServiceInfo.create(serverName + AIRPLAY_SERVICE_TYPE,
                    serverName, airTunesPort, 0, 0, airPlayMDNSProps(mac)));
            String airTunesServerName = mac.replaceAll(":", "") + "@" + serverName;
            jmDNS.registerService(ServiceInfo.create(airTunesServerName + AIRTUNES_SERVICE_TYPE,
                    airTunesServerName, airTunesPort, 0, 0, airTunesMDNSProps()));
            // Loopback registrations are noise at INFO; LAN address is the discovery path.
            if (inetAddress.isLoopbackAddress()) {
                log.debug("{} / {} registered on {}, port {}",
                        serverName + AIRPLAY_SERVICE_TYPE,
                        airTunesServerName + AIRTUNES_SERVICE_TYPE,
                        inetAddress.getHostAddress(), airTunesPort);
            } else {
                log.info("{} registered on {}, port {}",
                        serverName + AIRPLAY_SERVICE_TYPE,
                        inetAddress.getHostAddress(), airTunesPort);
            }
            active.put(inetAddress, jmDNS);
        } catch (IOException e) {
            log.error("Failed to register mDNS on {}: {}", inetAddress.getHostAddress(), e.getMessage());
        }
    }

    private void closeAll() {
        for (Map.Entry<InetAddress, JmDNS> entry : active.entrySet()) {
            closeOne(entry.getKey(), entry.getValue());
        }
        active.clear();
    }

    private void closeOne(InetAddress addr, JmDNS jmDNS) {
        if (jmDNS == null) {
            return;
        }
        try {
            jmDNS.unregisterAllServices();
        } catch (Exception e) {
            log.debug("mDNS unregister on {} failed: {}", addr.getHostAddress(), e.toString());
        }
        try {
            jmDNS.close();
        } catch (IOException e) {
            log.debug("mDNS close on {} failed: {}", addr.getHostAddress(), e.toString());
        }
    }

    private Map<String, String> airPlayMDNSProps(String deviceId) {
        HashMap<String, String> airPlayMDNSProps = new HashMap<>();
        airPlayMDNSProps.put("deviceid", deviceId);
        airPlayMDNSProps.put("features", AdvertisedReceiver.featuresTxt(hlsEnabled));
        airPlayMDNSProps.put("srcvers", AdvertisedReceiver.SOURCE_VERSION);
        airPlayMDNSProps.put("flags", AdvertisedReceiver.MDNS_FLAGS);
        airPlayMDNSProps.put("vv", Integer.toString(AdvertisedReceiver.VV));
        airPlayMDNSProps.put("model", AdvertisedReceiver.MODEL);
        airPlayMDNSProps.put("rhd", "5.6.0.0");
        airPlayMDNSProps.put("pw", "false");
        airPlayMDNSProps.put("pk", pairingPublicKey);
        return airPlayMDNSProps;
    }

    private Map<String, String> airTunesMDNSProps() {
        HashMap<String, String> airTunesMDNSProps = new HashMap<>();
        airTunesMDNSProps.put("ch", "2");
        airTunesMDNSProps.put("cn", "1,3");
        airTunesMDNSProps.put("da", "true");
        airTunesMDNSProps.put("et", "0,3,5");
        airTunesMDNSProps.put("ek", "1");
        airTunesMDNSProps.put("ft", AdvertisedReceiver.featuresTxt(hlsEnabled));
        airTunesMDNSProps.put("am", AdvertisedReceiver.MODEL);
        airTunesMDNSProps.put("md", "0,1,2");
        airTunesMDNSProps.put("sr", "44100");
        airTunesMDNSProps.put("ss", "16");
        airTunesMDNSProps.put("sv", "false");
        airTunesMDNSProps.put("sm", "false");
        airTunesMDNSProps.put("tp", "UDP");
        airTunesMDNSProps.put("txtvers", "1");
        airTunesMDNSProps.put("sf", AdvertisedReceiver.MDNS_FLAGS);
        airTunesMDNSProps.put("vs", AdvertisedReceiver.SOURCE_VERSION);
        airTunesMDNSProps.put("vn", "65537");
        airTunesMDNSProps.put("pk", pairingPublicKey);
        return airTunesMDNSProps;
    }

    private Predicate<NetworkInterface> networkInterfaceFilter() {
        return networkInterface -> {
            try {
                if (!networkInterface.isUp() || networkInterface.isPointToPoint()) {
                    return false;
                }
                if (networkInterface.isLoopback()) {
                    return mdnsLoopback;
                }
                return true;
            } catch (SocketException e) {
                return false;
            }
        };
    }

    private Predicate<InetAddress> inetAddressFilter() {
        return inetAddress -> inetAddress instanceof Inet4Address /*|| inetAddress instanceof Inet6Address*/;
    }

    private String hardwareAddressBytesToString(byte[] mac) {
        if (mac == null) {
            return "00:00:00:00:00:00"; // loopback
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < mac.length; i++) {
            sb.append(String.format("%02X%s", mac[i], (i < mac.length - 1) ? ":" : ""));
        }
        return sb.toString().toUpperCase();
    }
}
