package com.stufy.juker;

import org.bukkit.*;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Marker;
import org.bukkit.entity.Player;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.scheduler.BukkitTask;

import java.io.File;
import java.io.IOException;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

public class SpeakerManager {

    // ── PDC keys ───────────────────────────────────────────────────────
    public static final NamespacedKey ITEM_CHANNEL_KEY  = new NamespacedKey("juker", "channel");
    public static final NamespacedKey MARKER_SPEAKER_ID = new NamespacedKey("juker", "speaker_id");
    public static final NamespacedKey MARKER_CHANNEL    = new NamespacedKey("juker", "channel");

    // ── Core data ──────────────────────────────────────────────────────
    private final JukerPlugin plugin;

    /** speakerId → Speaker */
    private final Map<UUID, Speaker> speakers = new ConcurrentHashMap<>();
    /** channel → speakerIds */
    private final Map<Integer, Set<UUID>> channelMap = new ConcurrentHashMap<>();
    /** "world:x:y:z" → speakerId  — O(1) block-location lookup */
    private final Map<String, UUID> locationIndex = new ConcurrentHashMap<>();
    /** jukeboxKey → channel */
    private final Map<String, Integer> jukeboxChannelMap = new ConcurrentHashMap<>();

    // ── Active sound tracking ──────────────────────────────────────────
    /**
     * speakerId → set of playerUUIDs who have been sent sound from this speaker.
     * Kept so we can do a targeted stopSound() without iterating every sound enum.
     */
    private final Map<UUID, Set<UUID>> speakerHearers = new ConcurrentHashMap<>();
    /**
     * speakerId → the last Sound played on it.
     * Used so stopSpeakerSoundsInternal can stop exactly the right sound.
     */
    private final Map<UUID, Sound> speakerActiveSound = new ConcurrentHashMap<>();

    // ── Loop sessions ──────────────────────────────────────────────────
    /** channel → active LoopSession */
    private final Map<Integer, LoopSession> loopSessions = new ConcurrentHashMap<>();

    // ── Persistence ────────────────────────────────────────────────────
    private final File dataFile;
    private volatile boolean savePending = false;

    public SpeakerManager(JukerPlugin plugin) {
        this.plugin = plugin;
        dataFile = new File(plugin.getDataFolder(), "speakers.yml");
        plugin.getDataFolder().mkdirs();
        loadData();

        // Async save — flushes at most every 5 s, avoiding per-operation I/O
        plugin.getServer().getScheduler().runTaskTimerAsynchronously(plugin, () -> {
            if (savePending) {
                savePending = false;
                saveDataNow();
            }
        }, 100L, 100L);
    }

    // ══════════════════════════════════════════════════════════════════
    // Item giving
    // ══════════════════════════════════════════════════════════════════

    public void giveSpeaker(Player player, int channel) {
        var item = new org.bukkit.inventory.ItemStack(Material.NOTE_BLOCK);
        var meta = item.getItemMeta();
        meta.displayName(net.kyori.adventure.text.Component.text(
                "§6[Juker] §aSpeaker §7(Channel " + channel + ")",
                net.kyori.adventure.text.format.Style.empty()));
        meta.lore(List.of(net.kyori.adventure.text.Component.text(
                "§7Place to create a speaker on channel §e" + channel)));
        meta.getPersistentDataContainer().set(ITEM_CHANNEL_KEY, PersistentDataType.INTEGER, channel);
        item.setItemMeta(meta);
        player.getInventory().addItem(item);
        player.sendMessage("§6[Juker] §aGave you a speaker for channel §e" + channel + "§a.");
    }

    // ══════════════════════════════════════════════════════════════════
    // Speaker lifecycle
    // ══════════════════════════════════════════════════════════════════

    public Speaker registerSpeaker(Location blockLoc, int channel) {
        UUID id = UUID.randomUUID();

        Location markerLoc = blockLoc.clone().add(0.5, 0.5, 0.5);
        Marker marker = blockLoc.getWorld().spawn(markerLoc, Marker.class, m -> {
            m.getPersistentDataContainer().set(MARKER_SPEAKER_ID, PersistentDataType.STRING, id.toString());
            m.getPersistentDataContainer().set(MARKER_CHANNEL, PersistentDataType.INTEGER, channel);
        });

        Speaker speaker = new Speaker(id, blockLoc, channel, marker.getUniqueId());
        speakers.put(id, speaker);
        channelMap.computeIfAbsent(channel, k -> ConcurrentHashMap.newKeySet()).add(id);
        locationIndex.put(Speaker.locationKey(blockLoc), id);

        scheduleSave();
        return speaker;
    }

    public boolean removeSpeakerAt(Location location) {
        UUID id = locationIndex.get(Speaker.locationKey(location));
        if (id == null) return false;
        removeSpeaker(id);
        return true;
    }

    public void removeSpeaker(UUID speakerId) {
        Speaker speaker = speakers.remove(speakerId);
        if (speaker == null) return;

        channelMap.getOrDefault(speaker.getChannel(), Collections.emptySet()).remove(speakerId);
        locationIndex.remove(Speaker.locationKey(speaker.getLocation()));

        if (speaker.hasJukeboxLink()) {
            jukeboxChannelMap.remove(speaker.getLinkedJukeboxKey());
        }

        Entity marker = Bukkit.getEntity(speaker.getMarkerUUID());
        if (marker != null) marker.remove();

        stopSpeakerSoundsInternal(speakerId);
        scheduleSave();
    }

    // ══════════════════════════════════════════════════════════════════
    // Play  ← THE CRITICAL FIX IS HERE
    // ══════════════════════════════════════════════════════════════════

    /**
     * Play a sound at every speaker on the channel.
     *
     * ROOT CAUSE OF "not playing on all speakers": world.playSound() submits a
     * location-based sound packet. Minecraft's client enforces that only ONE
     * RECORDS-category sound can play at a time — so the second speaker's packet
     * is silently dropped for any player already hearing the first one.
     *
     * FIX: call player.playSound(loc, sound, …) per-player, per-speaker.
     * This sends each sound as a named direct sound to the player, bypassing the
     * single-record-at-a-time client limitation. Every speaker is then heard
     * independently and simultaneously.
     *
     * @param volume 0.01–4.0  (1.0 = normal)
     * @param pitch  0.5–2.0   (1.0 = normal)
     * @return number of speakers that played
     */
    public int playOnChannel(int channel, Sound sound, float volume, float pitch) {
        Set<UUID> ids = channelMap.get(channel);
        if (ids == null || ids.isEmpty()) return 0;

        int count = 0;
        for (UUID id : ids) {
            Speaker speaker = speakers.get(id);
            if (speaker == null) continue;
            Location loc = speaker.getLocation();
            World world = loc.getWorld();
            if (world == null) continue;

            // Audible radius: Minecraft uses volume * 16 blocks for RECORDS category.
            double radiusSq = (volume * 16.0) * (volume * 16.0);

            Set<UUID> hearers = speakerHearers.computeIfAbsent(id, k -> ConcurrentHashMap.newKeySet());

            for (Player p : world.getPlayers()) {
                // Use distanceSquared — avoids a sqrt per player
                if (p.getLocation().distanceSquared(loc) <= radiusSq) {
                    // Per-player playSound bypasses the one-record-at-a-time client cap
                    p.playSound(loc, sound, SoundCategory.RECORDS, volume, pitch);
                    hearers.add(p.getUniqueId());
                }
            }

            speakerActiveSound.put(id, sound);
            count++;
        }
        return count;
    }

    /** Convenience overload — full volume, normal pitch. */
    public int playOnChannel(int channel, Sound sound) {
        return playOnChannel(channel, sound, 4.0f, 1.0f);
    }

    // ══════════════════════════════════════════════════════════════════
    // Stop
    // ══════════════════════════════════════════════════════════════════

    /** Stop a specific sound on every speaker on the channel. */
    public int stopOnChannel(int channel, Sound sound) {
        Set<UUID> ids = channelMap.get(channel);
        if (ids == null || ids.isEmpty()) return 0;
        int count = 0;
        for (UUID id : ids) {
            stopSpeakerSound(id, sound);
            speakerActiveSound.remove(id, sound);
            count++;
        }
        return count;
    }

    /** Stop ALL sounds on every speaker on the channel (also cancels any loop). */
    public int stopAllOnChannel(int channel) {
        // Cancel the loop task only — stopSpeakerSoundsInternal handles hearers below
        LoopSession session = loopSessions.remove(channel);
        if (session != null) session.cancel();

        Set<UUID> ids = channelMap.get(channel);
        if (ids == null || ids.isEmpty()) return 0;
        int count = 0;
        for (UUID id : ids) {
            stopSpeakerSoundsInternal(id);
            count++;
        }
        return count;
    }

    // ══════════════════════════════════════════════════════════════════
    // Highlight
    // ══════════════════════════════════════════════════════════════════

    /**
     * Make all Marker entities for speakers on this channel glow for {@code durationTicks}.
     * The glow is visible to {@code viewer} (or all online players if null).
     *
     * @return number of speakers highlighted
     */
    public int highlightChannel(int channel, Player viewer, int durationTicks) {
        Set<UUID> ids = channelMap.get(channel);
        if (ids == null || ids.isEmpty()) return 0;

        int count = 0;
        for (UUID id : ids) {
            Speaker speaker = speakers.get(id);
            if (speaker == null) continue;

            // Glow the Marker entity
            Entity marker = Bukkit.getEntity(speaker.getMarkerUUID());
            if (marker != null) {
                marker.setGlowing(true);
                plugin.getServer().getScheduler().runTaskLater(plugin,
                        () -> { if (marker.isValid()) marker.setGlowing(false); },
                        durationTicks);
            }

            // Also spawn a temporary glowing armor stand at the block so it is
            // clearly visible even without the Marker entity being shown client-side.
            Location loc = speaker.getLocation().clone().add(0.5, 0.0, 0.5);
            World world = loc.getWorld();
            if (world == null) continue;

            org.bukkit.entity.ArmorStand stand = world.spawn(loc, org.bukkit.entity.ArmorStand.class, as -> {
                as.setInvisible(true);
                as.setInvulnerable(true);
                as.setGravity(false);
                as.setSmall(true);
                as.setGlowing(true);
                as.customName(net.kyori.adventure.text.Component.text(
                        "[Juker] Ch " + channel,
                        net.kyori.adventure.text.format.NamedTextColor.GOLD));
                as.setCustomNameVisible(true);
                // Prevent players from interacting with it
                as.getPersistentDataContainer().set(
                        new NamespacedKey("juker", "highlight"),
                        PersistentDataType.BYTE, (byte) 1);
            });

            // Remove after duration
            plugin.getServer().getScheduler().runTaskLater(plugin, stand::remove, durationTicks);
            count++;
        }
        return count;
    }

    // ══════════════════════════════════════════════════════════════════
    // Loop sessions
    // ══════════════════════════════════════════════════════════════════

    public LoopSession startLoop(int channel, Sound sound, float volume, float pitch, long periodTicks) {
        cancelLoop(channel); // replace any existing loop

        LoopSession session = new LoopSession(channel, sound, volume, pitch, periodTicks);

        BukkitTask task = plugin.getServer().getScheduler().runTaskTimer(plugin, () -> {
            Set<UUID> ids = channelMap.get(channel);
            if (ids == null || ids.isEmpty()) {
                cancelLoop(channel);
                return;
            }
            playOnChannel(channel, sound, volume, pitch);
        }, 1L, periodTicks);

        session.setTask(task);
        loopSessions.put(channel, session);
        return session;
    }

    public boolean cancelLoop(int channel) {
        LoopSession session = loopSessions.remove(channel);
        if (session == null) return false;
        session.cancel();
        // Stop the sound that the loop was playing for all hearers on this channel
        Set<UUID> ids = channelMap.get(channel);
        if (ids != null) {
            for (UUID id : ids) stopSpeakerSound(id, session.getSound());
        }
        return true;
    }

    public boolean hasLoop(int channel)         { return loopSessions.containsKey(channel); }
    public LoopSession getLoop(int channel)      { return loopSessions.get(channel); }
    public Map<Integer, LoopSession> getAllLoops(){ return Collections.unmodifiableMap(loopSessions); }

    // ══════════════════════════════════════════════════════════════════
    // Jukebox linking
    // ══════════════════════════════════════════════════════════════════

    public void linkJukebox(Location jukeboxLoc, int channel) {
        String key = Speaker.locationKey(jukeboxLoc);
        jukeboxChannelMap.put(key, channel);

        Set<UUID> ids = channelMap.get(channel);
        if (ids != null) {
            for (UUID id : ids) {
                Speaker s = speakers.get(id);
                if (s != null) s.setLinkedJukeboxKey(key);
            }
        }
        scheduleSave();
    }

    public void unlinkJukebox(Location jukeboxLoc) {
        String key = Speaker.locationKey(jukeboxLoc);
        Integer channel = jukeboxChannelMap.remove(key);
        if (channel != null) {
            Set<UUID> ids = channelMap.get(channel);
            if (ids != null) {
                for (UUID id : ids) {
                    Speaker s = speakers.get(id);
                    if (s != null && key.equals(s.getLinkedJukeboxKey())) {
                        s.setLinkedJukeboxKey(null);
                    }
                }
            }
        }
        scheduleSave();
    }

    public void onJukeboxPlay(Location jukeboxLoc, Sound sound, long durationTicks, boolean loop) {
        Integer channel = jukeboxChannelMap.get(Speaker.locationKey(jukeboxLoc));
        if (channel == null) return;
        if (loop) {
            startLoop(channel, sound, 4.0f, 1.0f, durationTicks);
        } else {
            cancelLoop(channel);
            playOnChannel(channel, sound, 4.0f, 1.0f);
        }
    }

    public void onJukeboxStop(Location jukeboxLoc) {
        Integer channel = jukeboxChannelMap.get(Speaker.locationKey(jukeboxLoc));
        if (channel == null) return;
        stopAllOnChannel(channel);
    }

    public int getJukeboxChannel(Location loc) {
        return jukeboxChannelMap.getOrDefault(Speaker.locationKey(loc), -1);
    }

    // ══════════════════════════════════════════════════════════════════
    // Internal sound stop helpers
    // ══════════════════════════════════════════════════════════════════

    /** Stop a specific sound for all hearers of one speaker. */
    private void stopSpeakerSound(UUID speakerId, Sound sound) {
        Set<UUID> hearers = speakerHearers.get(speakerId);
        if (hearers == null) return;
        for (UUID uid : hearers) {
            Player p = Bukkit.getPlayer(uid);
            if (p != null) p.stopSound(sound, SoundCategory.RECORDS);
        }
    }

    /** Stop the tracked active sound for a speaker, then clear hearer records. */
    private void stopSpeakerSoundsInternal(UUID speakerId) {
        Sound active = speakerActiveSound.remove(speakerId);
        Set<UUID> hearers = speakerHearers.remove(speakerId);
        if (hearers == null) return;
        for (UUID uid : hearers) {
            Player p = Bukkit.getPlayer(uid);
            if (p == null) continue;
            if (active != null) {
                p.stopSound(active, SoundCategory.RECORDS);
            } else {
                p.stopSound(SoundCategory.RECORDS);
            }
        }
    }

    // ══════════════════════════════════════════════════════════════════
    // Lookups
    // ══════════════════════════════════════════════════════════════════

    public Speaker getSpeakerAt(Location location) {
        UUID id = locationIndex.get(Speaker.locationKey(location));
        return id != null ? speakers.get(id) : null;
    }

    public boolean isSpeaker(Location location) {
        return locationIndex.containsKey(Speaker.locationKey(location));
    }

    public Map<Integer, Set<UUID>> getChannelMap()  { return Collections.unmodifiableMap(channelMap); }
    public Collection<Speaker> getAllSpeakers()      { return Collections.unmodifiableCollection(speakers.values()); }

    // ══════════════════════════════════════════════════════════════════
    // Persistence
    // ══════════════════════════════════════════════════════════════════

    private void scheduleSave() { savePending = true; }

    private void loadData() {
        if (!dataFile.exists()) return;
        YamlConfiguration cfg = YamlConfiguration.loadConfiguration(dataFile);
        var section = cfg.getConfigurationSection("speakers");
        if (section == null) return;

        for (String key : section.getKeys(false)) {
            try {
                UUID id          = UUID.fromString(key);
                String worldName = cfg.getString("speakers." + key + ".world", "world");
                double x         = cfg.getDouble("speakers." + key + ".x");
                double y         = cfg.getDouble("speakers." + key + ".y");
                double z         = cfg.getDouble("speakers." + key + ".z");
                int ch           = cfg.getInt("speakers." + key + ".channel");
                String markerStr = cfg.getString("speakers." + key + ".marker");
                UUID markerUUID  = markerStr != null ? UUID.fromString(markerStr) : UUID.randomUUID();
                String jbKey     = cfg.getString("speakers." + key + ".jukebox_key", null);

                World world = Bukkit.getWorld(worldName);
                if (world == null) continue;

                Location loc = new Location(world, x, y, z);
                Speaker speaker = new Speaker(id, loc, ch, markerUUID);
                speaker.setLinkedJukeboxKey(jbKey);

                speakers.put(id, speaker);
                channelMap.computeIfAbsent(ch, k -> ConcurrentHashMap.newKeySet()).add(id);
                locationIndex.put(Speaker.locationKey(loc), id);
                if (jbKey != null) jukeboxChannelMap.put(jbKey, ch);

            } catch (Exception e) {
                plugin.getLogger().warning("Failed to load speaker '" + key + "': " + e.getMessage());
            }
        }
        plugin.getLogger().info("Loaded " + speakers.size() + " speaker(s).");
    }

    /** Saves synchronously — safe to call from any thread. */
    private void saveDataNow() {
        YamlConfiguration cfg = new YamlConfiguration();
        for (Speaker s : List.copyOf(speakers.values())) {
            String base = "speakers." + s.getId();
            Location loc = s.getLocation();
            cfg.set(base + ".world",   loc.getWorld() != null ? loc.getWorld().getName() : "world");
            cfg.set(base + ".x",       loc.getX());
            cfg.set(base + ".y",       loc.getY());
            cfg.set(base + ".z",       loc.getZ());
            cfg.set(base + ".channel", s.getChannel());
            cfg.set(base + ".marker",  s.getMarkerUUID().toString());
            if (s.hasJukeboxLink())
                cfg.set(base + ".jukebox_key", s.getLinkedJukeboxKey());
        }
        try {
            cfg.save(dataFile);
        } catch (IOException e) {
            plugin.getLogger().severe("Could not save speakers.yml: " + e.getMessage());
        }
    }

    public void shutdown() {
        for (LoopSession s : loopSessions.values()) s.cancel();
        loopSessions.clear();
        saveDataNow();
    }
}
