package com.stufy.juker;

import org.bukkit.Location;

import java.util.UUID;

/**
 * Represents a placed Juker speaker noteblock.
 */
public class Speaker {

    private final UUID id;
    private final Location location;      // block location (immutable after placement)
    private final int channel;
    private final UUID markerUUID;        // Marker entity UUID

    // Optional: the location key of a jukebox this speaker is linked to
    // Stored as "world:x:y:z" string; null = not linked
    private String linkedJukeboxKey;

    public Speaker(UUID id, Location location, int channel, UUID markerUUID) {
        this.id = id;
        this.location = location.clone();
        this.channel = channel;
        this.markerUUID = markerUUID;
    }

    public UUID getId()            { return id; }
    public Location getLocation()  { return location.clone(); }
    public int getChannel()        { return channel; }
    public UUID getMarkerUUID()    { return markerUUID; }

    public String getLinkedJukeboxKey()         { return linkedJukeboxKey; }
    public void setLinkedJukeboxKey(String key) { this.linkedJukeboxKey = key; }
    public boolean hasJukeboxLink()             { return linkedJukeboxKey != null; }

    /** Build a compact location key used for spatial lookups. */
    public static String locationKey(Location loc) {
        if (loc.getWorld() == null) return "null:0:0:0";
        return loc.getWorld().getName() + ":"
                + loc.getBlockX() + ":"
                + loc.getBlockY() + ":"
                + loc.getBlockZ();
    }
}
