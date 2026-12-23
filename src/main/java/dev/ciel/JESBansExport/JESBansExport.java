package dev.ciel.JESBansExport;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import org.bukkit.command.*;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

import java.io.File;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;

public final class JESBansExport extends JavaPlugin {

    private Exporter exporter;
    private BukkitTask timer;
    private int minutes;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        exporter = new Exporter(getLogger());
        applyCfg();
    }

    @Override
    public void onDisable() {
        // litebans closes its pool on shutdown too, that would look like a failed export
        if (exporter != null) exporter.stopping = true;
    }

    private void applyCfg() {
        minutes = Math.max(1, getConfig().getInt("interval-minutes", 5));
        String file = getConfig().getString("file", "");
        if (file.isBlank()) file = "plugins/dynmap/web/bans/bans.json";
        exporter.out = Path.of(file.trim()).toAbsolutePath();
        exporter.rules = new ReasonRules(getConfig(), getLogger());

        if (timer != null) timer.cancel();
        timer = getServer().getScheduler().runTaskTimerAsynchronously(this, () -> exporter.export(), 200L, minutes * 1200L);
    }

    private boolean reload() {
        try {
            // reloadConfig() swallows yaml errors and quietly goes back to the defaults
            new YamlConfiguration().load(new File(getDataFolder(), "config.yml"));
        } catch (IOException | InvalidConfigurationException err) {
            getLogger().warning("config.yml: " + err.getMessage());
            return false;
        }
        reloadConfig();
        applyCfg();
        return true;
    }

    private Component lang(String key, TagResolver... tags) {
        String msg = getConfig().getString("messages.prefix", "") + getConfig().getString("messages." + key, key);
        return MiniMessage.miniMessage().deserialize(msg, tags);
    }

    @Override
    public boolean onCommand(CommandSender s, Command cmd, String label, String[] args) {
        switch (args.length == 0 ? "" : args[0].toLowerCase(Locale.ROOT)) {
            case "now":
                getServer().getScheduler().runTaskAsynchronously(this, () -> {
                    Exporter.Result res = exporter.export();
                    s.sendMessage(lang(res.msg(),
                            Placeholder.unparsed("rows", "" + res.rows()),
                            Placeholder.unparsed("players", "" + res.players()),
                            Placeholder.unparsed("error", res.error())));
                });
                break;
            case "reload":
                s.sendMessage(reload() ? lang("reloaded", Placeholder.unparsed("minutes", "" + minutes)) : lang("reload-failed"));
                break;
            default:
                s.sendMessage(lang("usage"));
        }
        return true;
    }

    @Override
    public List<String> onTabComplete(CommandSender s, Command cmd, String label, String[] args) {
        if (args.length != 1) return List.of();
        return Stream.of("now", "reload").filter(a -> a.startsWith(args[0].toLowerCase(Locale.ROOT))).toList();
    }
}
