package com.stufy.juker;

import org.bukkit.Sound;
import org.bukkit.scheduler.BukkitTask;

/**
 * Holds the state for a looping sound on a channel.
 * One LoopSession per channel (replacing any previous one on that channel).
 */
public class LoopSession {

    private final int channel;
    private final Sound sound;
    private final float volume;
    private final float pitch;
    /** Duration in ticks between each play (20 ticks = 1 second). */
    private final long periodTicks;

    private BukkitTask task;

    public LoopSession(int channel, Sound sound, float volume, float pitch, long periodTicks) {
        this.channel  = channel;
        this.sound    = sound;
        this.volume   = volume;
        this.pitch    = pitch;
        this.periodTicks = periodTicks;
    }

    public int    getChannel()     { return channel; }
    public Sound  getSound()       { return sound; }
    public float  getVolume()      { return volume; }
    public float  getPitch()       { return pitch; }
    public long   getPeriodTicks() { return periodTicks; }

    public void setTask(BukkitTask task) { this.task = task; }

    /** Cancel the repeating scheduler task, stopping the loop. */
    public void cancel() {
        if (task != null && !task.isCancelled()) {
            task.cancel();
        }
    }
}
