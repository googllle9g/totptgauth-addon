package net.millyland.authtotp;

import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.inventory.meta.MapMeta;
import org.bukkit.map.MapCanvas;
import org.bukkit.map.MapPalette;
import org.bukkit.map.MapRenderer;
import org.bukkit.map.MapView;
import org.bukkit.persistence.PersistentDataType;

import java.awt.Color;
import java.util.ArrayList;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Shows the otpauth QR code on a map item. One map view is shared by every player: it is "contextual", so each
 * viewer gets their own picture drawn from {@link #codes}. The item is only ever put into an EMPTY slot (nothing of
 * the player is replaced), is tagged so it can be recognised, and is removed again when linking ends, when the
 * player joins or leaves, and when the plugin stops.
 */
final class QrMap {

    private static final int MAP_SIZE = 128;

    private final TotpTgAuthPlugin plugin;
    private final NamespacedKey key;
    private final Map<UUID, QrCode> codes = new ConcurrentHashMap<>();
    private final byte white = MapPalette.matchColor(Color.WHITE);
    private final byte black = MapPalette.matchColor(Color.BLACK);
    private MapView view; // main thread only

    QrMap(TotpTgAuthPlugin plugin) {
        this.plugin = plugin;
        this.key = new NamespacedKey(plugin, "qr");
    }

    boolean isQrItem(ItemStack item) {
        if (item == null || item.getType() != Material.FILLED_MAP || !item.hasItemMeta()) return false;
        return item.getItemMeta().getPersistentDataContainer().has(key, PersistentDataType.BYTE);
    }

    /**
     * Puts a map with the QR code of {@code text} into an empty hotbar slot (or the empty off hand) and selects it.
     * Main thread.
     *
     * @return false if QR maps are off, the text does not fit, or the player has no free slot
     */
    boolean give(Player player, String text) {
        if (!plugin.getConfig().getBoolean("qr.enabled", true)) return false;
        QrCode code;
        try {
            code = QrCode.encode(text);
        } catch (IllegalArgumentException e) {
            plugin.getLogger().warning("Could not make a QR code: " + e.getMessage());
            return false;
        }
        MapView mapView = view();
        if (mapView == null) return false;

        PlayerInventory inventory = player.getInventory();
        int slot = -1;
        for (int i = 0; i < 9; i++) {
            if (inventory.getItem(i) == null) {
                slot = i;
                break;
            }
        }
        boolean offHand = slot < 0 && inventory.getItemInOffHand().getType().isAir();
        if (slot < 0 && !offHand) return false;

        strip(player); // never two of them
        codes.put(player.getUniqueId(), code);

        ItemStack item = new ItemStack(Material.FILLED_MAP);
        MapMeta meta = (MapMeta) item.getItemMeta();
        meta.setMapView(mapView);
        meta.displayName(plugin.msg().comp("qr.item-name"));
        meta.getPersistentDataContainer().set(key, PersistentDataType.BYTE, (byte) 1);
        item.setItemMeta(meta);

        if (offHand) {
            inventory.setItemInOffHand(item);
        } else {
            inventory.setItem(slot, item);
            inventory.setHeldItemSlot(slot);
        }
        player.sendMap(mapView);
        return true;
    }

    /** Takes the map away and forgets the code. Safe to call from any thread. */
    void remove(Player player) {
        if (player == null) return;
        codes.remove(player.getUniqueId());
        if (Bukkit.isPrimaryThread()) {
            strip(player);
        } else if (plugin.isEnabled()) {
            Bukkit.getScheduler().runTask(plugin, () -> strip(player));
        }
    }

    /** Removes every QR map from the inventory of the player. Main thread. */
    void strip(Player player) {
        PlayerInventory inventory = player.getInventory();
        for (int i = 0; i < inventory.getSize(); i++) {
            if (isQrItem(inventory.getItem(i))) inventory.setItem(i, null);
        }
    }

    void shutdown() {
        codes.clear();
        for (Player player : Bukkit.getOnlinePlayers()) strip(player);
    }

    // ------------------------------------------------------------------ the shared map view

    private MapView view() {
        if (view != null) return view;
        int id = plugin.getConfig().getInt("qr.map-id", -1);
        MapView found = id >= 0 ? Bukkit.getMap(id) : null;
        if (found == null) {
            if (Bukkit.getWorlds().isEmpty()) return null;
            World world = Bukkit.getWorlds().get(0);
            found = Bukkit.createMap(world);
            plugin.getConfig().set("qr.map-id", found.getId());
            plugin.saveConfig();
        }
        for (MapRenderer renderer : new ArrayList<>(found.getRenderers())) found.removeRenderer(renderer);
        found.addRenderer(new Renderer());
        found.setTrackingPosition(false);
        found.setUnlimitedTracking(false);
        found.setLocked(true);
        this.view = found;
        return found;
    }

    private final class Renderer extends MapRenderer {

        Renderer() {
            super(true); // contextual: every viewer has their own picture
        }

        @Override
        public void render(MapView map, MapCanvas canvas, Player player) {
            QrCode code = codes.get(player.getUniqueId());
            // The biggest whole number of pixels per module; a 2-4 module quiet zone around the code.
            int quiet = 4;
            int scale = 1;
            if (code != null) {
                for (int q = 4; q >= 2; q--) {
                    quiet = q;
                    scale = MAP_SIZE / (code.size + 2 * q);
                    if (scale >= 3) break;
                }
                scale = Math.max(1, scale);
            }
            int dim = code == null ? 0 : (code.size + 2 * quiet) * scale;
            int offset = (MAP_SIZE - dim) / 2;
            for (int y = 0; y < MAP_SIZE; y++) {
                for (int x = 0; x < MAP_SIZE; x++) {
                    boolean dark = false;
                    if (code != null && x >= offset && y >= offset && x < offset + dim && y < offset + dim) {
                        int mx = (x - offset) / scale - quiet;
                        int my = (y - offset) / scale - quiet;
                        dark = code.get(mx, my);
                    }
                    canvas.setPixel(x, y, dark ? black : white);
                }
            }
        }
    }
}
