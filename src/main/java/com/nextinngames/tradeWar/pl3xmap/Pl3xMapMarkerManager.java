package com.nextinngames.tradeWar.pl3xmap;

import com.nextinngames.tradeWar.TradeDataManager;
import com.nextinngames.tradeWar.TradeWar;
import com.nextinngames.tradeWar.bluemap.TradeMarkerFormatter;
import com.nextinngames.tradeWar.bluemap.TradeRestriction;
import com.nextinngames.tradeWar.bluemap.TradeStatus;
import com.nextinngames.tradeWar.bluemap.TradeStatusAggregator;
import com.nextinngames.tradeWar.bluemap.TradeStatusAggregator.AgreementEntry;
import com.palmergames.bukkit.towny.TownyAPI;
import com.palmergames.bukkit.towny.object.Nation;
import com.palmergames.bukkit.towny.object.Town;
import net.pl3x.map.core.Pl3xMap;
import net.pl3x.map.core.event.EventHandler;
import net.pl3x.map.core.event.EventListener;
import net.pl3x.map.core.event.server.Pl3xMapDisabledEvent;
import net.pl3x.map.core.event.server.Pl3xMapEnabledEvent;
import net.pl3x.map.core.event.world.WorldLoadedEvent;
import net.pl3x.map.core.image.IconImage;
import net.pl3x.map.core.markers.Vector;
import net.pl3x.map.core.markers.layer.Layer;
import net.pl3x.map.core.markers.layer.SimpleLayer;
import net.pl3x.map.core.markers.marker.Marker;
import net.pl3x.map.core.markers.option.Options;
import net.pl3x.map.core.world.World;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.scheduler.BukkitTask;

import javax.imageio.ImageIO;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.awt.Polygon;
import java.awt.RenderingHints;
import java.awt.geom.Ellipse2D;
import java.awt.geom.Line2D;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BufferedImage;
import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Draws the Trade Wars layer on Pl3xMap: per town, a warning icon (colored by its worst restriction) and/or a green
 * handshake icon when its nation or town has an active trade agreement. When a town has both, the handshake sits
 * just to the right of the warning icon.
 */
public final class Pl3xMapMarkerManager implements EventListener {

    private static final String LAYER_KEY = "tradewar";
    /**
     * Our own Leaflet pane, so the icons can be drawn above other plugins' icons (Leaflet's marker pane is 600).
     * The name must not contain a hyphen: Pl3xMap reads it back from the pane's CSS class.
     */
    private static final String PANE = "tradewar";
    /** Above Leaflet's marker pane (600), below its tooltip (650) and popup (700) panes. */
    private static final int DEFAULT_Z_INDEX = 640;
    private static final String ICON_KEY_PREFIX = "tradewar_alert_";
    private static final String AGREEMENT_ICON_KEY = "tradewar_agreement";
    private static final String AGREEMENT_ICON_OVERRIDE = "icons/agreement.png";
    private static final int ICON_IMAGE_SIZE = 64;
    private static final double ICON_DISPLAY_SIZE = 28.0;

    private final TradeWar plugin;
    private final TradeStatusAggregator aggregator = new TradeStatusAggregator();

    private volatile boolean ready = false;
    private final Map<String, String> markerWorldByTown = new HashMap<>();
    private final Set<String> knownMarkerTowns = new HashSet<>();
    private final Map<String, String> agreementWorldByTown = new HashMap<>();
    private final Set<String> knownAgreementTowns = new HashSet<>();
    private BukkitTask pendingExpirySweep;
    private boolean loggedInitialCount = false;

    public Pl3xMapMarkerManager(TradeWar plugin) {
        this.plugin = plugin;
    }

    @EventHandler
    public void onPl3xMapEnabled(Pl3xMapEnabledEvent event) {
        onPl3xMapReady();
    }

    @EventHandler
    public void onPl3xMapDisabled(Pl3xMapDisabledEvent event) {
        this.ready = false;
    }

    @EventHandler
    public void onWorldLoaded(WorldLoadedEvent event) {
        // Pl3xMap rebuilds its worlds (and their layer registries) on reload, so re-add our layer.
        fullRefresh();
    }

    public void onPl3xMapReady() {
        registerIcons();
        this.ready = true;
        fullRefresh();
    }

    public void fullRefresh() {
        if (!ready) {
            return;
        }
        Bukkit.getScheduler().runTask(plugin, this::doFullRefresh);
    }

    public void refreshTowns(Set<String> townNames) {
        if (!ready || townNames.isEmpty()) {
            return;
        }
        Set<String> copy = Set.copyOf(townNames);
        Bukkit.getScheduler().runTask(plugin, () -> doTargetedRefresh(copy));
    }

    public void shutdown() {
        BukkitTask task = pendingExpirySweep;
        if (task != null) {
            task.cancel();
            pendingExpirySweep = null;
        }
        if (!ready) {
            return;
        }
        try {
            Pl3xMap.api().getWorldRegistry().values().forEach(world -> world.getLayerRegistry().unregister(LAYER_KEY));
        } catch (Throwable t) {
            plugin.getLogger().warning("[Pl3xMap] Failed to clear markers on shutdown: " + t.getMessage());
        }
        knownMarkerTowns.clear();
        markerWorldByTown.clear();
        knownAgreementTowns.clear();
        agreementWorldByTown.clear();
    }

    private void doFullRefresh() {
        if (!ready) {
            return;
        }
        Snapshot snapshot = snapshot();
        Map<String, TradeStatus> statuses = computeAllStatuses(snapshot);
        Map<String, List<AgreementEntry>> agreements = computeAllAgreements(snapshot);
        long now = System.currentTimeMillis();

        Set<String> newKnown = new HashSet<>();
        for (Map.Entry<String, TradeStatus> entry : statuses.entrySet()) {
            if (applyMarker(entry.getKey(), entry.getValue(), now)) {
                newKnown.add(entry.getKey());
            }
        }
        for (String previous : knownMarkerTowns) {
            if (!newKnown.contains(previous)) {
                removeMarker(TradeMarkerFormatter.markerId(previous), markerWorldByTown.remove(previous));
            }
        }
        knownMarkerTowns.clear();
        knownMarkerTowns.addAll(newKnown);

        Set<String> newAgreementKnown = new HashSet<>();
        for (Map.Entry<String, List<AgreementEntry>> entry : agreements.entrySet()) {
            if (applyAgreementMarker(entry.getKey(), entry.getValue(), statuses.containsKey(entry.getKey()), now)) {
                newAgreementKnown.add(entry.getKey());
            }
        }
        for (String previous : knownAgreementTowns) {
            if (!newAgreementKnown.contains(previous)) {
                removeMarker(TradeMarkerFormatter.agreementMarkerId(previous), agreementWorldByTown.remove(previous));
            }
        }
        knownAgreementTowns.clear();
        knownAgreementTowns.addAll(newAgreementKnown);

        scheduleNextExpirySweep(statuses, agreements);

        String counts = statuses.size() + " restricted town(s), " + agreements.size() + " town(s) with trade agreements.";
        if (!loggedInitialCount) {
            plugin.getLogger().info("Pl3xMap Trade Wars layer active: " + counts);
            loggedInitialCount = true;
        } else {
            plugin.getLogger().fine("Pl3xMap Trade Wars full refresh: " + counts);
        }
    }

    private void doTargetedRefresh(Set<String> townNames) {
        if (!ready) {
            return;
        }
        Snapshot snapshot = snapshot();
        Map<String, TradeStatus> statuses = computeAllStatuses(snapshot);
        Map<String, List<AgreementEntry>> agreements = computeAllAgreements(snapshot);
        long now = System.currentTimeMillis();

        for (String townName : townNames) {
            TradeStatus status = statuses.get(townName);
            if (status == null) {
                if (knownMarkerTowns.remove(townName)) {
                    removeMarker(TradeMarkerFormatter.markerId(townName), markerWorldByTown.remove(townName));
                }
            } else if (applyMarker(townName, status, now)) {
                knownMarkerTowns.add(townName);
            }

            // The handshake's position depends on whether a warning icon is there, so it is redrawn too.
            List<AgreementEntry> entries = agreements.get(townName);
            if (entries == null) {
                if (knownAgreementTowns.remove(townName)) {
                    removeMarker(TradeMarkerFormatter.agreementMarkerId(townName), agreementWorldByTown.remove(townName));
                }
            } else if (applyAgreementMarker(townName, entries, status != null, now)) {
                knownAgreementTowns.add(townName);
            }
        }

        scheduleNextExpirySweep(statuses, agreements);
        plugin.getLogger().fine("Pl3xMap Trade Wars targeted refresh: " + townNames.size() + " town(s) touched.");
    }

    private record Snapshot(Set<String> townNames, Set<String> nationNames, Map<String, List<String>> townsByNation) {
    }

    private Snapshot snapshot() {
        Set<String> townNames = new HashSet<>();
        for (Town town : TownyAPI.getInstance().getTowns()) {
            townNames.add(town.getName());
        }
        Set<String> nationNames = new HashSet<>();
        Map<String, List<String>> townsByNation = new HashMap<>();
        for (Nation nation : TownyAPI.getInstance().getNations()) {
            nationNames.add(nation.getName());
            List<String> memberTowns = new ArrayList<>();
            for (Town town : nation.getTowns()) {
                memberTowns.add(town.getName());
            }
            townsByNation.put(nation.getName(), memberTowns);
        }
        return new Snapshot(townNames, nationNames, townsByNation);
    }

    private Map<String, TradeStatus> computeAllStatuses(Snapshot snapshot) {
        TradeDataManager data = plugin.getData();
        boolean showTariffs = plugin.getConfig().getBoolean("pl3xmap.show-tariffs", true);
        boolean showSanctions = plugin.getConfig().getBoolean("pl3xmap.show-sanctions", true);
        boolean showEmbargoes = plugin.getConfig().getBoolean("pl3xmap.show-embargoes", true);

        return aggregator.aggregate(
                snapshot.townNames(),
                snapshot.nationNames(),
                snapshot.townsByNation(),
                data.nationPolicies,
                data.townPolicies,
                new TradeStatusAggregator.Filter(showTariffs, showSanctions, showEmbargoes),
                System.currentTimeMillis(),
                msg -> plugin.getLogger().warning("[Pl3xMap] " + msg)
        );
    }

    private Map<String, List<AgreementEntry>> computeAllAgreements(Snapshot snapshot) {
        if (!plugin.getConfig().getBoolean("pl3xmap.show-agreements", true)) {
            return Map.of();
        }
        TradeDataManager data = plugin.getData();
        return aggregator.aggregateAgreements(
                snapshot.townNames(),
                snapshot.nationNames(),
                snapshot.townsByNation(),
                data.nationPolicies,
                data.townPolicies,
                System.currentTimeMillis()
        );
    }

    private boolean applyMarker(String townName, TradeStatus status, long now) {
        Placement placement = place(townName, TradeMarkerFormatter.markerId(townName), markerWorldByTown);
        if (placement == null) {
            return false;
        }
        Marker<?> marker = Marker.icon(TradeMarkerFormatter.markerId(townName), placement.x(), placement.z(),
                        iconKey(status.severity()), ICON_DISPLAY_SIZE)
                .setAnchor(Vector.of(ICON_DISPLAY_SIZE / 2.0, ICON_DISPLAY_SIZE / 2.0))
                .setPane(PANE)
                .setOptions(Options.builder()
                        .tooltipContent(TradeMarkerFormatter.label(status))
                        .popupContent(TradeMarkerFormatter.detailHtml(status, now))
                        .build());

        getOrCreateLayer(placement.world()).addMarker(marker);
        markerWorldByTown.put(townName, placement.world().getName());
        return true;
    }

    private boolean applyAgreementMarker(String townName, List<AgreementEntry> entries, boolean besideWarning, long now) {
        String markerId = TradeMarkerFormatter.agreementMarkerId(townName);
        Placement placement = place(townName, markerId, agreementWorldByTown);
        if (placement == null) {
            return false;
        }
        // Anchor x is the point inside the icon that sits on the spawn: a negative value moves the icon right.
        double anchorX = besideWarning ? -(ICON_DISPLAY_SIZE / 2.0 + 2.0) : ICON_DISPLAY_SIZE / 2.0;
        Marker<?> marker = Marker.icon(markerId, placement.x(), placement.z(), AGREEMENT_ICON_KEY, ICON_DISPLAY_SIZE)
                .setAnchor(Vector.of(anchorX, ICON_DISPLAY_SIZE / 2.0))
                .setPane(PANE)
                .setOptions(Options.builder()
                        .tooltipContent(TradeMarkerFormatter.agreementLabel(townName))
                        .popupContent(TradeMarkerFormatter.agreementHtml(townName, entries, now))
                        .build());

        getOrCreateLayer(placement.world()).addMarker(marker);
        agreementWorldByTown.put(townName, placement.world().getName());
        return true;
    }

    private record Placement(World world, double x, double z) {
    }

    /**
     * Where a town's marker goes (its spawn, in a world Pl3xMap renders), or null with the reason logged.
     * Removes the marker from its previous world if the town's spawn moved to another world.
     */
    private Placement place(String townName, String markerId, Map<String, String> worldByTown) {
        Town town = TownyAPI.getInstance().getTown(townName);
        if (town == null) {
            plugin.getLogger().warning("[Pl3xMap] Town no longer exists, marker skipped: " + townName);
            return null;
        }
        Location spawn = town.getSpawnOrNull();
        if (spawn == null || spawn.getWorld() == null) {
            plugin.getLogger().warning("[Pl3xMap] Town has no spawn set, marker skipped: " + townName);
            return null;
        }

        String worldName = spawn.getWorld().getName();
        World world = Pl3xMap.api().getWorldRegistry().get(worldName);
        if (world == null || !world.isEnabled()) {
            plugin.getLogger().warning("[Pl3xMap] World not rendered by Pl3xMap, marker skipped for town: " + townName);
            return null;
        }

        String previousWorld = worldByTown.get(townName);
        if (previousWorld != null && !previousWorld.equals(worldName)) {
            removeMarker(markerId, worldByTown.remove(townName));
        }
        return new Placement(world, spawn.getX(), spawn.getZ());
    }

    private SimpleLayer getOrCreateLayer(World world) {
        Layer existing = world.getLayerRegistry().get(LAYER_KEY);
        if (existing instanceof SimpleLayer simpleLayer) {
            return simpleLayer;
        }
        String label = plugin.getConfig().getString("pl3xmap.layer-label", "Trade Wars");
        SimpleLayer layer = new SimpleLayer(LAYER_KEY, () -> label);
        layer.setShowControls(true);
        layer.setDefaultHidden(false);
        layer.setPane(PANE);
        layer.setZIndex(plugin.getConfig().getInt("pl3xmap.z-index", DEFAULT_Z_INDEX));
        world.getLayerRegistry().register(layer);
        return layer;
    }

    private void removeMarker(String markerId, String worldName) {
        if (worldName == null) {
            return;
        }
        World world = Pl3xMap.api().getWorldRegistry().get(worldName);
        if (world == null) {
            return;
        }
        Layer layer = world.getLayerRegistry().get(LAYER_KEY);
        if (layer instanceof SimpleLayer simpleLayer) {
            simpleLayer.removeMarker(markerId);
        }
    }

    // ---------------------------------------------------------------- icons

    private static String iconKey(TradeStatus.Severity severity) {
        return ICON_KEY_PREFIX + severity.name().toLowerCase(Locale.ROOT);
    }

    /**
     * Draws the icons and registers them with Pl3xMap, so no image assets have to be shipped; Pl3xMap saves them into
     * its web icons folder. A server can use its own handshake by placing {@code plugins/TradeWar/icons/agreement.png}.
     */
    private void registerIcons() {
        for (TradeStatus.Severity severity : TradeStatus.Severity.values()) {
            register(iconKey(severity), drawAlertIcon(severityColor(severity)));
        }
        register(AGREEMENT_ICON_KEY, loadAgreementIcon());
    }

    private void register(String key, BufferedImage image) {
        try {
            Pl3xMap.api().getIconRegistry().register(key, new IconImage(key, image, "png"));
        } catch (Throwable t) {
            plugin.getLogger().warning("[Pl3xMap] Failed to register icon " + key + ": " + t.getMessage());
        }
    }

    private BufferedImage loadAgreementIcon() {
        File override = new File(plugin.getDataFolder(), AGREEMENT_ICON_OVERRIDE);
        if (override.isFile()) {
            try {
                BufferedImage custom = ImageIO.read(override);
                if (custom != null) {
                    plugin.getLogger().info("[Pl3xMap] Using custom trade agreement icon: " + override.getPath());
                    return custom;
                }
            } catch (Exception e) {
                plugin.getLogger().warning("[Pl3xMap] Could not read " + override.getPath() + ", using the built-in icon: " + e.getMessage());
            }
        }
        return drawHandshakeIcon();
    }

    private static BufferedImage drawAlertIcon(int argb) {
        int s = ICON_IMAGE_SIZE;
        BufferedImage img = new BufferedImage(s, s, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = img.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);

            Polygon triangle = new Polygon(new int[]{s / 2, s - 4, 4}, new int[]{4, s - 6, s - 6}, 3);
            g.setColor(new Color(argb, true));
            g.fillPolygon(triangle);
            g.setColor(Color.WHITE);
            g.setStroke(new BasicStroke(4f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            g.drawPolygon(triangle);

            g.setFont(new Font(Font.SANS_SERIF, Font.BOLD, (int) (s * 0.55)));
            FontMetrics fm = g.getFontMetrics();
            g.drawString("!", (s - fm.stringWidth("!")) / 2, (int) (s * 0.85));
        } finally {
            g.dispose();
        }
        return img;
    }

    /** A white handshake (two forearms with cuffs meeting in a clasp) on a green disc. Drawn on a 64-unit grid. */
    private static BufferedImage drawHandshakeIcon() {
        int s = ICON_IMAGE_SIZE;
        BufferedImage img = new BufferedImage(s, s, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = img.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
            g.scale(s / 64.0, s / 64.0);
            Color green = new Color(0x2E7D32);
            Color cuff = new Color(0xA5D6A7);

            g.setColor(green);
            g.fill(new Ellipse2D.Double(3, 3, 58, 58));
            g.setColor(Color.WHITE);
            g.setStroke(new BasicStroke(3.5f));
            g.draw(new Ellipse2D.Double(3, 3, 58, 58));

            // Forearms from the lower corners, with cuffs.
            BasicStroke arm = new BasicStroke(10f, BasicStroke.CAP_BUTT, BasicStroke.JOIN_ROUND);
            g.fill(arm.createStrokedShape(new Line2D.Double(13, 47, 25, 35)));
            g.fill(arm.createStrokedShape(new Line2D.Double(51, 47, 39, 35)));
            g.setColor(cuff);
            g.fill(arm.createStrokedShape(new Line2D.Double(11, 49, 15.5, 44.5)));
            g.fill(arm.createStrokedShape(new Line2D.Double(53, 49, 48.5, 44.5)));

            // Clasped hands: palm, knuckles wrapping over, thumb on top.
            g.setColor(Color.WHITE);
            g.fill(new RoundRectangle2D.Double(20, 25, 24, 14, 8, 8));
            for (int i = 0; i < 4; i++) {
                g.fill(new Ellipse2D.Double(24 + i * 5, 35, 6, 7));
            }
            g.fill(new RoundRectangle2D.Double(29, 20, 12, 7, 7, 7));

            g.setColor(green);
            g.setStroke(new BasicStroke(1.4f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            for (int i = 1; i < 4; i++) {
                double x = 24 + i * 5;
                g.draw(new Line2D.Double(x, 33, x, 40));
            }
            g.draw(new Line2D.Double(28, 27, 40, 27));
        } finally {
            g.dispose();
        }
        return img;
    }

    private static int severityColor(TradeStatus.Severity severity) {
        return switch (severity) {
            case EMBARGO -> 0xFF7A0000;
            case SANCTION -> 0xFFE53935;
            case TARIFF -> 0xFFFB8C00;
            case NONE -> 0xFF9E9E9E;
        };
    }

    // ---------------------------------------------------------------- expiry

    private void scheduleNextExpirySweep(Map<String, TradeStatus> statuses, Map<String, List<AgreementEntry>> agreements) {
        long now = System.currentTimeMillis();
        long soonest = Long.MAX_VALUE;
        for (TradeStatus status : statuses.values()) {
            for (TradeRestriction r : status.restrictions()) {
                if (r.type() == TradeRestriction.Type.TARIFF && r.expiresAt() > 0 && r.expiresAt() < soonest) {
                    soonest = r.expiresAt();
                }
            }
        }
        for (List<AgreementEntry> entries : agreements.values()) {
            for (AgreementEntry entry : entries) {
                if (entry.expiresAt() > 0 && entry.expiresAt() < soonest) {
                    soonest = entry.expiresAt();
                }
            }
        }

        if (pendingExpirySweep != null) {
            pendingExpirySweep.cancel();
            pendingExpirySweep = null;
        }
        if (soonest == Long.MAX_VALUE) {
            return;
        }

        long delayMillis = Math.max(0, soonest - now) + 1000L;
        long delayTicks = Math.max(1L, delayMillis / 50L);
        pendingExpirySweep = Bukkit.getScheduler().runTaskLater(plugin, this::doFullRefresh, delayTicks);
    }
}
