package com.stufy.juker;

import org.bukkit.plugin.java.JavaPlugin;

public class JukerPlugin extends JavaPlugin {

    private SpeakerManager speakerManager;

    @Override
    public void onEnable() {
        speakerManager = new SpeakerManager(this);

        // Register command + tab completer
        JukerCommand commandHandler = new JukerCommand(this, speakerManager);
        var cmd = getCommand("juker");
        if (cmd != null) {
            cmd.setExecutor(commandHandler);
            cmd.setTabCompleter(commandHandler);
        }

        // Register listener
        getServer().getPluginManager().registerEvents(new SpeakerListener(this, speakerManager), this);

        getLogger().info("Juker enabled!");
    }

    @Override
    public void onDisable() {
        if (speakerManager != null) {
            speakerManager.shutdown();
        }
        getLogger().info("Juker disabled.");
    }

    public SpeakerManager getSpeakerManager() {
        return speakerManager;
    }
}
