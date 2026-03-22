package com.stufy.juker;

import org.bukkit.Material;
import org.bukkit.Sound;
import org.bukkit.block.Block;
import org.bukkit.block.Jukebox;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.persistence.PersistentDataType;

import java.util.EnumMap;
import java.util.Map;

public class SpeakerListener implements Listener {

    /**
     * Disc material → duration in ticks. Values are the track length in seconds × 20,
     * minus a small buffer so the loop re-fires cleanly before silence sets in.
     *
     * Durations sourced from the Minecraft Wiki. Discs added after 1.21.0 are wrapped
     * safely so the map still compiles on earlier patch versions.
     */
    private static final Map<Material, Long> DISC_TICKS = buildDiscMap();

    private static Map<Material, Long> buildDiscMap() {
        var m = new EnumMap<Material, Long>(Material.class);
        // C418 classics
        putSafe(m, "MUSIC_DISC_13",         178);
        putSafe(m, "MUSIC_DISC_CAT",        185);
        putSafe(m, "MUSIC_DISC_BLOCKS",     345);
        putSafe(m, "MUSIC_DISC_CHIRP",      185);
        putSafe(m, "MUSIC_DISC_FAR",        174);
        putSafe(m, "MUSIC_DISC_MALL",       197);
        putSafe(m, "MUSIC_DISC_MELLOHI",     96);
        putSafe(m, "MUSIC_DISC_STAL",       150);
        putSafe(m, "MUSIC_DISC_STRAD",      188);
        putSafe(m, "MUSIC_DISC_WARD",       251);
        putSafe(m, "MUSIC_DISC_11",          71);
        putSafe(m, "MUSIC_DISC_WAIT",       238);
        // Lena Raine
        putSafe(m, "MUSIC_DISC_OTHERSIDE",  195);
        putSafe(m, "MUSIC_DISC_RELIC",      214);
        putSafe(m, "MUSIC_DISC_CREATOR",    176);
        putSafe(m, "MUSIC_DISC_CREATOR_MUSIC_BOX", 73);
        // Samuel Åberg
        putSafe(m, "MUSIC_DISC_5",          178);
        // Aaron Cherof
        putSafe(m, "MUSIC_DISC_PIGSTEP",    149);
        putSafe(m, "MUSIC_DISC_PRECIPICE",  299);
        // 1.21.2+ discs — safe-wrapped
        putSafe(m, "MUSIC_DISC_TEARS",      312); // approximate
        putSafe(m, "MUSIC_DISC_LAVA_CHICKEN", 117); // approximate
        return java.util.Collections.unmodifiableMap(m);
    }

    /** Silently skips the entry if the Material name doesn't exist in this version. */
    private static void putSafe(Map<Material, Long> map, String materialName, int seconds) {
        try {
            Material mat = Material.valueOf(materialName);
            map.put(mat, (long) seconds * 20L);
        } catch (IllegalArgumentException ignored) {
            // Disc not present in this server version — skip
        }
    }

    private static final long DEFAULT_DISC_TICKS = 200L * 20L;

    private final JukerPlugin plugin;
    private final SpeakerManager speakerManager;

    public SpeakerListener(JukerPlugin plugin, SpeakerManager speakerManager) {
        this.plugin = plugin;
        this.speakerManager = speakerManager;
    }

    // ── Speaker noteblock place ────────────────────────────────────────

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBlockPlace(BlockPlaceEvent event) {
        var item = event.getItemInHand();
        if (item.getType() != Material.NOTE_BLOCK) return;

        var meta = item.getItemMeta();
        if (meta == null) return;

        var pdc = meta.getPersistentDataContainer();
        if (!pdc.has(SpeakerManager.ITEM_CHANNEL_KEY, PersistentDataType.INTEGER)) return;

        int channel = pdc.get(SpeakerManager.ITEM_CHANNEL_KEY, PersistentDataType.INTEGER);
        Block placed = event.getBlockPlaced();

        Speaker speaker = speakerManager.registerSpeaker(placed.getLocation(), channel);
        event.getPlayer().sendMessage("§6[Juker] §aSpeaker placed! §7Channel §e" + channel
                + " §8(id: " + speaker.getId().toString().substring(0, 8) + ")");
    }

    // ── Speaker noteblock break ────────────────────────────────────────

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBlockBreak(BlockBreakEvent event) {
        Block block = event.getBlock();

        if (block.getType() == Material.NOTE_BLOCK) {
            if (speakerManager.isSpeaker(block.getLocation())) {
                if (speakerManager.removeSpeakerAt(block.getLocation())) {
                    event.getPlayer().sendMessage("§6[Juker] §cSpeaker removed and sounds stopped.");
                }
            }
            return;
        }

        if (block.getType() == Material.JUKEBOX) {
            int ch = speakerManager.getJukeboxChannel(block.getLocation());
            if (ch >= 0) {
                speakerManager.onJukeboxStop(block.getLocation());
                speakerManager.unlinkJukebox(block.getLocation());
                event.getPlayer().sendMessage(
                        "§6[Juker] §cLinked jukebox broken — channel §e" + ch + " §cstopped and unlinked.");
            }
        }
    }

    // ── Jukebox interaction — player inserts or removes a disc ─────────

    /**
     * Fires on MAIN_HAND right-click to avoid double-processing.
     * We schedule a 1-tick delay so Bukkit has updated the jukebox BlockState
     * before we read it — the interaction itself sets the new state.
     */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPlayerInteract(PlayerInteractEvent event) {
        if (event.getAction() != Action.RIGHT_CLICK_BLOCK) return;
        if (event.getHand() != EquipmentSlot.HAND) return;

        Block block = event.getClickedBlock();
        if (block == null || block.getType() != Material.JUKEBOX) return;

        int channel = speakerManager.getJukeboxChannel(block.getLocation());
        if (channel < 0) return;

        plugin.getServer().getScheduler().runTask(plugin,
                () -> handleJukeboxStateChange(block, channel));
    }

    private void handleJukeboxStateChange(Block block, int channel) {
        if (block.getType() != Material.JUKEBOX) return;

        Jukebox jukebox = (Jukebox) block.getState();

        if (jukebox.isPlaying()) {
            Material disc = jukebox.getPlaying();
            Sound sound = discToSound(disc);
            if (sound == null) return; // unknown/modded disc

            long ticks = DISC_TICKS.getOrDefault(disc, DEFAULT_DISC_TICKS);
            speakerManager.onJukeboxPlay(block.getLocation(), sound, ticks, /* loop= */ true);
        } else {
            speakerManager.onJukeboxStop(block.getLocation());
        }
    }

    // ── Material → Sound mapping ───────────────────────────────────────

    /**
     * Maps every vanilla music disc Material to its Sound constant.
     * Built lazily so unknown materials on older patch versions cause no issues at load time.
     */
    private static Sound discToSound(Material mat) {
        if (mat == null) return null;
        try {
            // Sound name mirrors the Material name exactly for vanilla discs
            return Sound.valueOf(mat.name());
        } catch (IllegalArgumentException e) {
            return null; // custom / unknown disc
        }
    }
}
