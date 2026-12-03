package dev.playertwo.core.brain;

import java.util.Locale;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Who a chat line is for: "p3 farm", "player two follow", "everyone stay", or "companion ..." (the nearest). */
public record Address(Kind kind, int number, String command) {
    public enum Kind { NEAREST, NUMBER, EVERYONE }

    private static final Pattern PREFIX = Pattern.compile(
            "(?i)^(?:(companion)|(everyone)|p([0-9]{1,3})|player (two|[0-9]{1,3}))(?:\\s*[,:]\\s*|\\s+)(\\S.*)$");

    public static Optional<Address> parse(String line) {
        Matcher m = PREFIX.matcher(line.trim());
        if (!m.matches()) return Optional.empty();
        String command = m.group(5).trim();
        if (m.group(1) != null) return Optional.of(new Address(Kind.NEAREST, 0, command));
        if (m.group(2) != null) return Optional.of(new Address(Kind.EVERYONE, 0, command));
        String n = m.group(3) != null ? m.group(3) : m.group(4).toLowerCase(Locale.ROOT);
        return Optional.of(new Address(Kind.NUMBER, n.equals("two") ? 2 : Integer.parseInt(n), command));
    }

    /** "where", "where are you?": answered from the roster, so it works however far away they are. */
    public boolean asksWhere() { return command.toLowerCase(Locale.ROOT).matches("where( are (you|u))?\\s*\\??"); }
}
