package dev.ciel.JESBansExport;

import org.bukkit.configuration.ConfigurationSection;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.logging.Logger;

class ReasonRules {

    private final List<String> hide, exact;
    private final Map<String, String> swaps = new LinkedHashMap<>();

    ReasonRules(ConfigurationSection cfg, Logger log) {
        hide = words(cfg, "hide-reasons", log);
        exact = words(cfg, "hide-exact", log);
        for (Map<?, ?> m : cfg.getMapList("replace-reasons")) {
            Object from = m.get("from"), to = m.get("to");
            if (from == null || to == null || from.toString().isBlank()) {
                log.warning("replace-reasons: skipped an entry, it needs a from and a to");
                continue;
            }
            swaps.putIfAbsent(low(from), to.toString().trim());
        }
    }

    private static List<String> words(ConfigurationSection cfg, String key, Logger log) {
        List<String> res = new ArrayList<>();
        List<?> raw = cfg.getList(key);
        if (raw == null) return res;
        for (Object o : raw) {
            // [Something] without quotes is a list in yaml, it would just never match anything
            if (o instanceof List || o instanceof Map) log.warning(key + ": put quotes around " + o);
            // an empty one is "in" every reason and would hide the whole list
            else if (o != null && !o.toString().isBlank()) res.add(low(o));
        }
        return res;
    }

    private static String low(Object o) {
        return o.toString().trim().toLowerCase(Locale.ROOT);
    }

    String apply(String reason) {
        String r = low(reason);
        if (exact.contains(r) || hide.stream().anyMatch(r::contains)) return null;
        for (var e : swaps.entrySet())
            if (r.contains(e.getKey())) return e.getValue();
        return reason;
    }
}
