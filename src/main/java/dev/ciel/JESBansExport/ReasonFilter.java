package dev.ciel.JESBansExport;

import java.net.Inet6Address;
import java.util.*;
import java.util.regex.Pattern;

class ReasonFilter {

    private static final String HIDDEN = "[hidden]";

    private static final Pattern COLORS = Pattern.compile("[§&]#[0-9a-f]{6}|[§&][0-9a-fk-orx]", Pattern.CASE_INSENSITIVE);
    private static final Pattern TAGS = Pattern.compile("</?[a-z_#][^<>]*>", Pattern.CASE_INSENSITIVE);
    private static final Pattern INVISIBLE = Pattern.compile("[\\x00-\\x1f\\u200b-\\u200f\\u2060\\ufeff]+");
    private static final Pattern IPV4 = Pattern.compile("(?<!\\d)\\d{1,3}\\.\\d{1,3}(?:\\.(?:\\d{1,3}|\\*|x)){2}(?!\\d)", Pattern.CASE_INSENSITIVE);
    private static final Pattern MAYBE_V6 = Pattern.compile("[0-9a-f:]*:[0-9a-f:.]+", Pattern.CASE_INSENSITIVE);
    private static final Pattern SPACES = Pattern.compile("\\s+", Pattern.UNICODE_CHARACTER_CLASS);

    private final Pattern staff;

    ReasonFilter(Collection<String> staffNames) {
        List<String> names = new ArrayList<>();
        for (String n : staffNames) {
            // bedrock staff get typed with and without the dot
            n = plain(n).trim().replaceFirst("^\\.", "");
            if (n.length() < 2 || n.startsWith("#") || n.equalsIgnoreCase("console")) continue;
            names.add(n);
        }
        names.sort(Comparator.comparingInt(String::length).reversed());

        StringJoiner any = new StringJoiner("|");
        for (String n : names) any.add(Pattern.quote(n));
        staff = names.isEmpty() ? null : Pattern.compile("(?<![a-z0-9_])\\.?(?:" + any + ")(?:'?s)?(?![a-z0-9_])",
                Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    }

    private static String plain(String s) {
        if (s == null) return "";
        s = COLORS.matcher(s).replaceAll("");
        s = TAGS.matcher(s).replaceAll("");
        return INVISIBLE.matcher(s).replaceAll(" ");
    }

    String clean(String reason) {
        String s = IPV4.matcher(plain(reason)).replaceAll(HIDDEN);
        s = MAYBE_V6.matcher(s).replaceAll(m -> isV6(m.group()) || isV6(m.group().replaceFirst("[.:]$", "")) ? HIDDEN : m.group());
        if (staff != null) s = staff.matcher(s).replaceAll(HIDDEN);
        s = SPACES.matcher(s).replaceAll(" ").trim();
        if (s.length() <= 300) return s;
        // dont cut an emoji in half
        return s.substring(0, Character.isHighSurrogate(s.charAt(299)) ? 299 : 300);
    }

    private static boolean isV6(String s) {
        try {
            Inet6Address.ofLiteral(s);
            return true;
        } catch (IllegalArgumentException no) {
            return false;
        }
    }
}
