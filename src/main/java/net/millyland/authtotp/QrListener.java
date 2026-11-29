package net.millyland.authtotp;

import org.bukkit.entity.ItemFrame;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;

/** Keeps the QR map where it belongs: in the hotbar of the player who is linking, and nowhere else. */
final class QrListener implements Listener {

    private final QrMap qr;

    QrListener(QrMap qr) {
        this.qr = qr;
    }

    /** A map left over after a crash is removed when its owner comes back (and when they leave). */
    @EventHandler(priority = EventPriority.LOWEST)
    public void onJoin(PlayerJoinEvent event) {
        qr.strip(event.getPlayer());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        qr.remove(event.getPlayer());
    }

    @EventHandler(ignoreCancelled = true)
    public void onDrop(PlayerDropItemEvent event) {
        if (qr.isQrItem(event.getItemDrop().getItemStack())) event.setCancelled(true);
    }

    @EventHandler(ignoreCancelled = true)
    public void onFrame(PlayerInteractEntityEvent event) {
        if (event.getRightClicked() instanceof ItemFrame
                && (qr.isQrItem(event.getPlayer().getInventory().getItemInMainHand())
                || qr.isQrItem(event.getPlayer().getInventory().getItemInOffHand()))) {
            event.setCancelled(true);
        }
    }

    /** No moving the map into a chest or another inventory. */
    @EventHandler(ignoreCancelled = true)
    public void onClick(InventoryClickEvent event) {
        if (event.getView().getTopInventory().getType() == InventoryType.CRAFTING) return;
        if (qr.isQrItem(event.getCurrentItem()) || qr.isQrItem(event.getCursor())
                || (event.getHotbarButton() >= 0
                && qr.isQrItem(event.getWhoClicked().getInventory().getItem(event.getHotbarButton())))) {
            event.setCancelled(true);
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void onDrag(InventoryDragEvent event) {
        if (event.getView().getTopInventory().getType() != InventoryType.CRAFTING
                && qr.isQrItem(event.getOldCursor())) {
            event.setCancelled(true);
        }
    }
}
