package com.stufy.juker;

import org.bukkit.Material;
import org.bukkit.Sound;
import org.bukkit.block.Block;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.NotNull;

import java.util.*;
import java.util.stream.Collectors;

public class JukerCommand implements CommandExecutor, TabCompleter {

    private static final int HIGHLIGHT_TICKS = 5 * 20; // 5 seconds

    private final JukerPlugin plugin;
    private final SpeakerManager speakerManager;

    /** Lower-cased, sorted sound names — built once at class-load. */
    private static final List<String> SOUND_NAMES;
    static {
        SOUND_NAMES = Arrays.stream(Sound.values())
                .map(s -> s.name().toLowerCase(Locale.ROOT))
                .sorted()
                .collect(Collectors.toUnmodifiableList());
    }

    public JukerCommand(JukerPlugin plugin, SpeakerManager speakerManager) {
        this.plugin = plugin;
        this.speakerManager = speakerManager;
    }

    // ══════════════════════════════════════════════════════════════════
    // Dispatch
    // ══════════════════════════════════════════════════════════════════

    @Override
    public boolean onCommand(@NotNull CommandSender sender,
                             @NotNull Command command,
                             @NotNull String label,
                             @NotNull String[] args) {
        if (args.length == 0) { sendHelp(sender); return true; }

        switch (args[0].toLowerCase(Locale.ROOT)) {
            case "get"       -> handleGet(sender, args);
            case "play"      -> handlePlay(sender, args);
            case "stop"      -> handleStop(sender, args);
            case "stopall"   -> handleStopAll(sender, args);
            case "loop"      -> handleLoop(sender, args);
            case "unloop"    -> handleUnloop(sender, args);
            case "link"      -> handleLink(sender, args);
            case "unlink"    -> handleUnlink(sender, args);
            case "highlight" -> handleHighlight(sender, args);
            case "list"      -> handleList(sender, args);
            default          -> sendHelp(sender);
        }
        return true;
    }

    // ── /juker get <channel> ───────────────────────────────────────────

    private void handleGet(CommandSender sender, String[] args) {
        Player player = requirePlayer(sender); if (player == null) return;
        if (!checkPerm(sender)) return;
        if (args.length < 2) { player.sendMessage("§cUsage: /juker get <channel>"); return; }
        int ch = parseChannel(player, args[1]); if (ch < 0) return;
        speakerManager.giveSpeaker(player, ch);
    }

    // ── /juker play <sound> <channel> [volume] [pitch] ────────────────

    private void handlePlay(CommandSender sender, String[] args) {
        if (!checkPerm(sender)) return;
        if (args.length < 3) {
            sender.sendMessage("§cUsage: /juker play <sound> <channel> [volume] [pitch]");
            return;
        }
        Sound sound = parseSound(sender, args[1]); if (sound == null) return;
        int ch      = parseChannel(sender, args[2]); if (ch < 0) return;

        float volume = args.length >= 4 ? parseFloat(sender, args[3], 0.01f, 4.0f, "volume") : 4.0f;
        float pitch  = args.length >= 5 ? parseFloat(sender, args[4], 0.5f,  2.0f, "pitch")  : 1.0f;
        if (volume < 0 || pitch < 0) return;

        int played = speakerManager.playOnChannel(ch, sound, volume, pitch);
        if (played == 0) {
            sender.sendMessage("§6[Juker] §cNo speakers on channel §e" + ch + "§c.");
        } else {
            sender.sendMessage("§6[Juker] §aPlaying §e" + sn(sound)
                    + " §aon §e" + played + " §aspeaker(s) · ch §e" + ch
                    + " §7(vol §f" + volume + " §7pitch §f" + pitch + "§7)");
        }
    }

    // ── /juker stop <sound|*> <channel> ──────────────────────────────

    private void handleStop(CommandSender sender, String[] args) {
        if (!checkPerm(sender)) return;
        if (args.length < 3) {
            sender.sendMessage("§cUsage: /juker stop <sound|*> <channel>  §7(use * to stop all sounds)");
            return;
        }
        int ch = parseChannel(sender, args[2]); if (ch < 0) return;

        if (args[1].equals("*")) {
            doStopAll(sender, ch);
            return;
        }

        Sound sound = parseSound(sender, args[1]); if (sound == null) return;
        int stopped = speakerManager.stopOnChannel(ch, sound);
        sender.sendMessage("§6[Juker] §cStopped §e" + sn(sound)
                + " §con §e" + stopped + " §cspeaker(s) · ch §e" + ch);
    }

    // ── /juker stopall <channel> ──────────────────────────────────────

    private void handleStopAll(CommandSender sender, String[] args) {
        if (!checkPerm(sender)) return;
        if (args.length < 2) {
            sender.sendMessage("§cUsage: /juker stopall <channel>");
            return;
        }
        int ch = parseChannel(sender, args[1]); if (ch < 0) return;
        doStopAll(sender, ch);
    }

    private void doStopAll(CommandSender sender, int ch) {
        int stopped = speakerManager.stopAllOnChannel(ch);
        sender.sendMessage("§6[Juker] §cStopped all sounds on §e" + stopped
                + " §cspeaker(s) · ch §e" + ch);
    }

    // ── /juker loop <sound> <channel> <duration_secs> [volume] [pitch] ──

    private void handleLoop(CommandSender sender, String[] args) {
        if (!checkPerm(sender)) return;
        if (args.length < 4) {
            sender.sendMessage("§cUsage: /juker loop <sound> <channel> <duration_seconds> [volume] [pitch]");
            return;
        }
        Sound sound = parseSound(sender, args[1]); if (sound == null) return;
        int ch      = parseChannel(sender, args[2]); if (ch < 0) return;

        double secs = parseDouble(sender, args[3], 0.5, 3600.0, "duration");
        if (secs < 0) return;
        long ticks = Math.max(1L, Math.round(secs * 20.0));

        float volume = args.length >= 5 ? parseFloat(sender, args[4], 0.01f, 4.0f, "volume") : 4.0f;
        float pitch  = args.length >= 6 ? parseFloat(sender, args[5], 0.5f,  2.0f, "pitch")  : 1.0f;
        if (volume < 0 || pitch < 0) return;

        speakerManager.startLoop(ch, sound, volume, pitch, ticks);
        sender.sendMessage("§6[Juker] §aLooping §e" + sn(sound) + " §aevery §e" + secs
                + "s §aon ch §e" + ch + " §7(vol §f" + volume + " §7pitch §f" + pitch + "§7)");
    }

    // ── /juker unloop <channel> ───────────────────────────────────────

    private void handleUnloop(CommandSender sender, String[] args) {
        if (!checkPerm(sender)) return;
        if (args.length < 2) { sender.sendMessage("§cUsage: /juker unloop <channel>"); return; }
        int ch = parseChannel(sender, args[1]); if (ch < 0) return;
        if (speakerManager.cancelLoop(ch)) {
            sender.sendMessage("§6[Juker] §cLoop cancelled on ch §e" + ch + "§c.");
        } else {
            sender.sendMessage("§6[Juker] §7No active loop on ch §e" + ch + "§7.");
        }
    }

    // ── /juker highlight <channel> ────────────────────────────────────

    private void handleHighlight(CommandSender sender, String[] args) {
        if (!checkPerm(sender)) return;
        if (args.length < 2) { sender.sendMessage("§cUsage: /juker highlight <channel>"); return; }
        int ch = parseChannel(sender, args[1]); if (ch < 0) return;

        Player viewer = (sender instanceof Player p) ? p : null;
        int count = speakerManager.highlightChannel(ch, viewer, HIGHLIGHT_TICKS);

        if (count == 0) {
            sender.sendMessage("§6[Juker] §7No speakers on channel §e" + ch + "§7.");
        } else {
            sender.sendMessage("§6[Juker] §aHighlighting §e" + count
                    + " §aspeaker(s) on ch §e" + ch + " §7for 5 seconds.");
        }
    }

    // ── /juker link <channel>  (look at a jukebox) ────────────────────

    private void handleLink(CommandSender sender, String[] args) {
        Player player = requirePlayer(sender); if (player == null) return;
        if (!checkPerm(sender)) return;
        if (args.length < 2) { player.sendMessage("§cUsage: /juker link <channel>"); return; }
        int ch = parseChannel(player, args[1]); if (ch < 0) return;

        Block target = player.getTargetBlockExact(6);
        if (target == null || target.getType() != Material.JUKEBOX) {
            player.sendMessage("§cLook at a jukebox (within 6 blocks) before running /juker link <channel>.");
            return;
        }
        speakerManager.linkJukebox(target.getLocation(), ch);
        player.sendMessage("§6[Juker] §aJukebox linked to ch §e" + ch
                + " §7@ §f" + target.getX() + "§7, §f" + target.getY() + "§7, §f" + target.getZ());
    }

    // ── /juker unlink  (look at a jukebox) ───────────────────────────

    private void handleUnlink(CommandSender sender, String[] args) {
        Player player = requirePlayer(sender); if (player == null) return;
        if (!checkPerm(sender)) return;

        Block target = player.getTargetBlockExact(6);
        if (target == null || target.getType() != Material.JUKEBOX) {
            player.sendMessage("§cLook at a jukebox (within 6 blocks) before running /juker unlink.");
            return;
        }
        int ch = speakerManager.getJukeboxChannel(target.getLocation());
        if (ch < 0) { player.sendMessage("§cThat jukebox is not linked to any channel."); return; }
        speakerManager.onJukeboxStop(target.getLocation());
        speakerManager.unlinkJukebox(target.getLocation());
        player.sendMessage("§6[Juker] §cJukebox unlinked from ch §e" + ch + "§c.");
    }

    // ── /juker list [channel] ─────────────────────────────────────────

    private void handleList(CommandSender sender, String[] args) {
        if (!checkPerm(sender)) return;
        var channelMap = speakerManager.getChannelMap();
        if (channelMap.isEmpty()) { sender.sendMessage("§6[Juker] §7No speakers registered."); return; }

        if (args.length >= 2) {
            int ch = parseChannel(sender, args[1]); if (ch < 0) return;
            Set<UUID> ids = channelMap.get(ch);
            if (ids == null || ids.isEmpty()) {
                sender.sendMessage("§6[Juker] §7No speakers on ch §e" + ch); return;
            }
            LoopSession loop = speakerManager.getLoop(ch);
            sender.sendMessage("§6[Juker] §7Ch §e" + ch + " §7— "
                    + (loop != null ? "§a[LOOPING: " + sn(loop.getSound()) + "] " : "§7[idle] ")
                    + "§f" + ids.size() + " §7speaker(s):");
            for (UUID id : ids) {
                Speaker s = speakerManager.getAllSpeakers().stream()
                        .filter(sp -> sp.getId().equals(id)).findFirst().orElse(null);
                if (s == null) continue;
                var loc = s.getLocation();
                sender.sendMessage("  §8» §f" + id.toString().substring(0, 8)
                        + " §7@ §e" + loc.getBlockX() + "§7," + loc.getBlockY() + "§7," + loc.getBlockZ()
                        + " §7(§f" + (loc.getWorld() != null ? loc.getWorld().getName() : "?") + "§7)"
                        + (s.hasJukeboxLink() ? " §b[jukebox]" : ""));
            }
        } else {
            sender.sendMessage("§6[Juker] §7All channels:");
            channelMap.forEach((ch, ids) -> {
                LoopSession loop = speakerManager.getLoop(ch);
                String loopStr = loop != null ? " §a[LOOP: " + sn(loop.getSound()) + "]" : "";
                sender.sendMessage("  §6Ch §e" + ch + " §7— §f" + ids.size() + " §7speaker(s)" + loopStr);
            });
        }
    }

    // ══════════════════════════════════════════════════════════════════
    // Tab completion
    // ══════════════════════════════════════════════════════════════════

    @Override
    public List<String> onTabComplete(@NotNull CommandSender sender,
                                      @NotNull Command command,
                                      @NotNull String alias,
                                      @NotNull String[] args) {
        if (args.length == 1) {
            return filter(List.of("get","play","stop","stopall","loop","unloop",
                                  "link","unlink","highlight","list"), args[0]);
        }

        return switch (args[0].toLowerCase(Locale.ROOT)) {
            case "get"       -> args.length == 2 ? List.of("<channel>") : List.of();
            case "play"      -> switch (args.length) {
                case 2 -> soundFilter(args[1]);
                case 3 -> channels(args[2]);
                case 4 -> List.of("1.0","2.0","4.0");
                case 5 -> List.of("0.5","1.0","2.0");
                default -> List.of();
            };
            case "stop"      -> switch (args.length) {
                case 2 -> { var l = new ArrayList<String>(); l.add("*"); l.addAll(soundFilter(args[1])); yield l; }
                case 3 -> channels(args[2]);
                default -> List.of();
            };
            case "stopall","unloop","highlight","list" ->
                    args.length == 2 ? channels(args[1]) : List.of();
            case "loop"      -> switch (args.length) {
                case 2 -> soundFilter(args[1]);
                case 3 -> channels(args[2]);
                case 4 -> List.of("60","120","180","300");
                case 5 -> List.of("1.0","2.0","4.0");
                case 6 -> List.of("0.5","1.0","2.0");
                default -> List.of();
            };
            case "link"      -> args.length == 2 ? channels(args[1]) : List.of();
            default -> List.of();
        };
    }

    // ══════════════════════════════════════════════════════════════════
    // Helpers
    // ══════════════════════════════════════════════════════════════════

    private boolean checkPerm(CommandSender sender) {
        if (!sender.hasPermission("juker.use")) {
            sender.sendMessage("§cYou don't have permission for that.");
            return false;
        }
        return true;
    }

    private Player requirePlayer(CommandSender sender) {
        if (sender instanceof Player p) return p;
        sender.sendMessage("§cOnly players can use this command.");
        return null;
    }

    private int parseChannel(CommandSender sender, String raw) {
        try {
            int ch = Integer.parseInt(raw);
            if (ch < 0) { sender.sendMessage("§cChannel must be ≥ 0."); return -1; }
            return ch;
        } catch (NumberFormatException e) {
            sender.sendMessage("§c\"" + raw + "\" is not a valid channel number.");
            return -1;
        }
    }

    private Sound parseSound(CommandSender sender, String raw) {
        try {
            return Sound.valueOf(raw.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            sender.sendMessage("§cUnknown sound: §e" + raw + "§c. Use tab-complete for valid names.");
            return null;
        }
    }

    /** Returns -1 on error (already messaged sender). */
    private float parseFloat(CommandSender sender, String raw, float min, float max, String name) {
        try {
            float v = Float.parseFloat(raw);
            if (v < min || v > max) {
                sender.sendMessage("§c" + name + " must be " + min + "–" + max + ".");
                return -1;
            }
            return v;
        } catch (NumberFormatException e) {
            sender.sendMessage("§c\"" + raw + "\" is not a valid " + name + ".");
            return -1;
        }
    }

    private double parseDouble(CommandSender sender, String raw, double min, double max, String name) {
        try {
            double v = Double.parseDouble(raw);
            if (v < min || v > max) {
                sender.sendMessage("§c" + name + " must be " + min + "–" + max + ".");
                return -1;
            }
            return v;
        } catch (NumberFormatException e) {
            sender.sendMessage("§c\"" + raw + "\" is not a valid " + name + ".");
            return -1;
        }
    }

    private List<String> filter(List<String> opts, String partial) {
        String lp = partial.toLowerCase(Locale.ROOT);
        return opts.stream().filter(o -> o.startsWith(lp)).collect(Collectors.toList());
    }

    private List<String> soundFilter(String partial) {
        String lp = partial.toLowerCase(Locale.ROOT);
        return SOUND_NAMES.stream().filter(s -> s.startsWith(lp)).limit(50).collect(Collectors.toList());
    }

    private List<String> channels(String partial) {
        return speakerManager.getChannelMap().keySet().stream()
                .map(String::valueOf).filter(s -> s.startsWith(partial))
                .collect(Collectors.toList());
    }

    private static String sn(Sound s) { return s.name().toLowerCase(Locale.ROOT); }

    private void sendHelp(CommandSender s) {
        s.sendMessage("§6§l[Juker] §r§7Commands:");
        s.sendMessage("  §e/juker get §f<ch>                           §7— Get a speaker noteblock");
        s.sendMessage("  §e/juker play §f<sound> <ch> [vol] [pitch]    §7— Play sound on channel");
        s.sendMessage("  §e/juker stop §f<sound|*> <ch>                §7— Stop a sound (* = all)");
        s.sendMessage("  §e/juker stopall §f<ch>                       §7— Stop all sounds + loop");
        s.sendMessage("  §e/juker loop §f<sound> <ch> <secs> [v] [p]   §7— Loop sound on channel");
        s.sendMessage("  §e/juker unloop §f<ch>                        §7— Stop looping on channel");
        s.sendMessage("  §e/juker highlight §f<ch>                     §7— Glow speakers for 5s");
        s.sendMessage("  §e/juker link §f<ch>                          §7— Link looked-at jukebox");
        s.sendMessage("  §e/juker unlink                               §7— Unlink looked-at jukebox");
        s.sendMessage("  §e/juker list §f[ch]                          §7— List speakers/channels");
    }
}
