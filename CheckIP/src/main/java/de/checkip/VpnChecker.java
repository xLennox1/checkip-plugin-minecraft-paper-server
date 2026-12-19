package de.checkip;

import org.bukkit.Bukkit;

import java.io.File;
import java.io.IOException;
import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.Duration;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Erkennt VPN/Proxy/Hosting-IPs über einen Reputations-Dienst (IP_API oder PROXYCHECK).
 * Ergebnisse werden pro IP zwischengespeichert, damit jede IP nur selten angefragt wird. Die Anfragen laufen in
 * einem eigenen Thread mit Mindestabstand (Rate-Limit der Anbieter) - der Server wird nie blockiert.
 */
final class VpnChecker {
    record Result(boolean proxy, boolean hosting, boolean mobile, long checkedAt, String info) {
    }

    enum State { FLAGGED, CLEAN, UNKNOWN }

    private static final Pattern PROXY_BOOL = Pattern.compile("\"proxy\"\\s*:\\s*(true|false)");
    private static final Pattern HOSTING_BOOL = Pattern.compile("\"hosting\"\\s*:\\s*(true|false)");
    private static final Pattern MOBILE_BOOL = Pattern.compile("\"mobile\"\\s*:\\s*(true|false)");
    private static final Pattern ISP = Pattern.compile("\"isp\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"");
    private static final Pattern PC_PROXY = Pattern.compile("\"proxy\"\\s*:\\s*\"(yes|no)\"");
    private static final Pattern PC_TYPE = Pattern.compile("\"type\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"");
    private static final Pattern PC_STATUS = Pattern.compile("\"status\"\\s*:\\s*\"(ok|warning)\"");
    private static final Pattern SUCCESS = Pattern.compile("\"status\"\\s*:\\s*\"success\"");

    private final CheckIpPlugin plugin;
    private final File file;
    private final Map<String, Result> cache = new ConcurrentHashMap<>();
    private final Set<String> queued = ConcurrentHashMap.newKeySet();
    private final Map<String, Set<UUID>> waiters = new ConcurrentHashMap<>();
    private final LinkedBlockingQueue<String> queue = new LinkedBlockingQueue<>(1000);
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    private volatile boolean running = true;
    private volatile boolean dirty;
    private volatile long pausedUntil;
    private Thread worker;

    VpnChecker(CheckIpPlugin plugin) {
        this.plugin = plugin;
        this.file = new File(plugin.getDataFolder(), "vpn-cache.tsv");
    }

    // ------------------------------------------------------------------ Lebenszyklus

    void start() {
        load();
        worker = new Thread(this::loop, "CheckIP-VPN");
        worker.setDaemon(true);
        worker.start();
    }

    void shutdown() {
        running = false;
        if (worker != null) {
            worker.interrupt();
        }
        saveNow();
    }

    boolean enabled() {
        return plugin.getConfig().getBoolean("vpn.enabled", true);
    }

    // ------------------------------------------------------------------ Abfrage

    boolean isFlagged(String ip) {
        return state(ip) == State.FLAGGED;
    }

    State state(String ip) {
        Result r = cache.get(ip);
        if (r == null) {
            return State.UNKNOWN;
        }
        boolean flagged = r.proxy()
                || (plugin.getConfig().getBoolean("vpn.flag-hosting", true) && r.hosting())
                || (plugin.getConfig().getBoolean("vpn.flag-mobile", false) && r.mobile());
        return flagged ? State.FLAGGED : State.CLEAN;
    }

    String info(String ip) {
        Result r = cache.get(ip);
        if (r == null) {
            return "";
        }
        String kind = r.proxy() ? "Proxy/VPN" : (r.hosting() ? "Hosting" : (r.mobile() ? "Mobilfunk" : ""));
        String isp = r.info() == null ? "" : r.info();
        if (kind.isEmpty()) {
            return isp;
        }
        return isp.isEmpty() ? kind : kind + ", " + isp;
    }

    /** Öffentliche IP? Private/lokale Adressen werden nie angefragt. */
    static boolean isPublic(String ip) {
        if (ip == null) {
            return false;
        }
        try {
            InetAddress a = InetAddress.getByName(ip);
            if (a.isAnyLocalAddress() || a.isLoopbackAddress() || a.isLinkLocalAddress() || a.isSiteLocalAddress()
                    || a.isMulticastAddress()) {
                return false;
            }
            String s = ip.toLowerCase(Locale.ROOT);
            return !(s.startsWith("fc") || s.startsWith("fd"));
        } catch (UnknownHostException ex) {
            return false;
        }
    }

    /**
     * Prüft die IP (falls unbekannt oder veraltet) im Hintergrund. waiter = Spieler, der informiert werden soll,
     * wenn die IP als VPN/Proxy erkannt wird (null = niemand).
     */
    void request(String ip, UUID waiter) {
        if (!enabled() || !isPublic(ip)) {
            return;
        }
        Result known = cache.get(ip);
        long maxAge = Math.max(1L, plugin.getConfig().getLong("vpn.cache-days", 14L)) * 86_400_000L;
        boolean fresh = known != null && System.currentTimeMillis() - known.checkedAt() < maxAge;
        if (fresh) {
            if (waiter != null && isFlagged(ip)) {
                plugin.notifyVpn(waiter, info(ip));
            }
            return;
        }
        if (waiter != null) {
            waiters.computeIfAbsent(ip, k -> ConcurrentHashMap.newKeySet()).add(waiter);
        }
        if (queued.add(ip) && !queue.offer(ip)) {
            queued.remove(ip);
        }
    }

    /** true, solange für die IP noch keine (frische) Antwort vorliegt. */
    boolean pending(String ip) {
        return enabled() && isPublic(ip) && (queued.contains(ip) || !cache.containsKey(ip));
    }

    // ------------------------------------------------------------------ Worker

    private void loop() {
        while (running) {
            String ip;
            try {
                ip = queue.poll(1, TimeUnit.SECONDS);
                if (ip == null) {
                    continue;
                }
                long wait = pausedUntil - System.currentTimeMillis();
                if (wait > 0) {
                    Thread.sleep(wait);
                }
            } catch (InterruptedException ex) {
                return;
            }
            Result result = null;
            try {
                result = fetch(ip);
            } catch (Exception ex) {
                plugin.getLogger().fine("VPN-Abfrage fehlgeschlagen für " + ip + ": " + ex);
            }
            if (result != null) {
                cache.put(ip, result);
                dirty = true;
            }
            queued.remove(ip);
            Set<UUID> interested = waiters.remove(ip);
            if (result != null && interested != null && plugin.isEnabled()) {
                Result r = result;
                Bukkit.getScheduler().runTask(plugin, () -> {
                    if (isFlagged(ip)) {
                        for (UUID id : interested) {
                            plugin.notifyVpn(id, info(ip));
                        }
                    }
                });
            }
            try {
                Thread.sleep(Math.max(200L, plugin.getConfig().getLong("vpn.request-delay-ms", 1500L)));
            } catch (InterruptedException ex) {
                return;
            }
        }
    }

    private Result fetch(String ip) throws IOException, InterruptedException {
        String provider = plugin.getConfig().getString("vpn.provider", "IP_API").toUpperCase(Locale.ROOT);
        String key = plugin.getConfig().getString("vpn.api-key", "");
        String url;
        if (provider.equals("PROXYCHECK")) {
            url = "https://proxycheck.io/v2/" + ip + "?vpn=1&risk=1" + (key.isBlank() ? "" : "&key=" + key);
        } else if (key.isBlank()) {
            url = "http://ip-api.com/json/" + ip + "?fields=status,message,proxy,hosting,mobile,isp";
        } else {
            url = "https://pro.ip-api.com/json/" + ip + "?key=" + key + "&fields=status,message,proxy,hosting,mobile,isp";
        }
        HttpRequest req = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(8))
                .header("User-Agent", "CheckIP-Plugin")
                .GET().build();
        HttpResponse<String> resp = http.send(req, HttpResponse.BodyHandlers.ofString());
        if (resp.statusCode() == 429) {
            pausedUntil = System.currentTimeMillis() + 60_000L; // Rate-Limit erreicht: eine Minute Pause
            return null;
        }
        if (resp.statusCode() != 200) {
            return null;
        }
        String body = resp.body();
        long now = System.currentTimeMillis();
        if (provider.equals("PROXYCHECK")) {
            if (!PC_STATUS.matcher(body).find()) {
                return null;
            }
            Matcher proxy = PC_PROXY.matcher(body);
            if (!proxy.find()) {
                return null;
            }
            Matcher type = PC_TYPE.matcher(body);
            return new Result(proxy.group(1).equals("yes"), false, false, now, type.find() ? type.group(1) : "");
        }
        if (!SUCCESS.matcher(body).find()) {
            return null;
        }
        Matcher isp = ISP.matcher(body);
        return new Result(bool(PROXY_BOOL, body), bool(HOSTING_BOOL, body), bool(MOBILE_BOOL, body), now,
                isp.find() ? isp.group(1) : "");
    }

    private static boolean bool(Pattern p, String body) {
        Matcher m = p.matcher(body);
        return m.find() && m.group(1).equals("true");
    }

    // ------------------------------------------------------------------ Persistenz

    private void load() {
        if (!file.exists()) {
            return;
        }
        try {
            for (String line : Files.readAllLines(file.toPath(), StandardCharsets.UTF_8)) {
                String[] p = line.split("\t", -1);
                if (p.length < 6) {
                    continue;
                }
                try {
                    cache.put(p[0], new Result(p[1].equals("1"), p[2].equals("1"), p[3].equals("1"),
                            Long.parseLong(p[4]), p[5]));
                } catch (NumberFormatException ignored) {
                    // kaputte Zeile
                }
            }
        } catch (IOException ex) {
            plugin.getLogger().warning("vpn-cache.tsv konnte nicht gelesen werden: " + ex.getMessage());
        }
    }

    private String serialize() {
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, Result> e : cache.entrySet()) {
            Result r = e.getValue();
            String info = r.info() == null ? "" : r.info().replace('\t', ' ').replace('\n', ' ');
            sb.append(e.getKey()).append('\t').append(r.proxy() ? 1 : 0).append('\t').append(r.hosting() ? 1 : 0)
                    .append('\t').append(r.mobile() ? 1 : 0).append('\t').append(r.checkedAt()).append('\t')
                    .append(info).append('\n');
        }
        return sb.toString();
    }

    void saveAsync() {
        if (!dirty) {
            return;
        }
        dirty = false;
        String data = serialize();
        if (plugin.isEnabled()) {
            Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> FileUtil.writeAtomic(file, data, plugin.getLogger()));
        } else {
            FileUtil.writeAtomic(file, data, plugin.getLogger());
        }
    }

    private void saveNow() {
        if (dirty) {
            dirty = false;
            FileUtil.writeAtomic(file, serialize(), plugin.getLogger());
        }
    }
}
