package dev.playertwo.core.report;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** A problem report: what gets taken out of it, how it is packed, and sending it to a private GitHub repository. */
public final class Report {
    private Report() {}

    private static final Pattern SECRET = Pattern.compile("(github_pat_|ghp_|gho_|ghs_|sk-|Bearer )[A-Za-z0-9_\\-.]{8,}");
    private static final Pattern URL = Pattern.compile("https?://\\S+");
    private static final Pattern EMAIL = Pattern.compile("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}");
    private static final Pattern IPV4 = Pattern.compile("(?<![\\d.])(\\d{1,3}\\.){3}\\d{1,3}(?![\\d.])");
    private static final Pattern IPV6 = Pattern.compile("(?<![\\w:])([0-9a-fA-F]{0,4}:){4,7}[0-9a-fA-F]{0,4}(?![\\w:])");
    private static final Pattern UUIDS = Pattern.compile("[0-9a-fA-F]{8}-([0-9a-fA-F]{4}-){3}[0-9a-fA-F]{12}");
    private static final Pattern HOME = Pattern.compile("([A-Za-z]:[\\\\/]Users[\\\\/]|/home/|/Users/)[^\\\\/\\r\\n:\"']+");

    /** Take out what identifies people or machines. Player names become player1, player2... in the order given. */
    public static String scrub(String text, List<String> players) {
        String out = SECRET.matcher(text).replaceAll("<secret>");
        out = URL.matcher(out).replaceAll("<url>");
        out = EMAIL.matcher(out).replaceAll("<email>");
        out = HOME.matcher(out).replaceAll("$1user");
        out = IPV6.matcher(out).replaceAll("<ip>");
        out = IPV4.matcher(out).replaceAll("<ip>");
        out = UUIDS.matcher(out).replaceAll("<id>");
        for (int i = 0; i < players.size(); i++)
            out = out.replaceAll("(?<![A-Za-z0-9_])" + Pattern.quote(players.get(i)) + "(?![A-Za-z0-9_])", "player" + (i + 1));
        return out;
    }

    /** The mod's own lines from a game log, with the stack traces that follow them. */
    public static String ownLines(List<String> log, int keep) {
        List<String> out = new ArrayList<>();
        boolean trace = false;
        for (String line : log) {
            boolean ours = line.toLowerCase(Locale.ROOT).contains("playertwo") && !line.contains("/]: debug "); // already in the debug log
            boolean more = trace && (line.startsWith("\tat ") || line.startsWith("Caused by") || line.startsWith("\t...") || line.matches("^[\\w.$]+(Exception|Error).*"));
            if (ours || more) out.add(line);
            trace = ours || more;
        }
        return String.join("\n", out.subList(Math.max(0, out.size() - keep), out.size()));
    }

    public static byte[] zip(Map<String, String> files) {
        try (ByteArrayOutputStream bytes = new ByteArrayOutputStream()) {
            try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
                for (var f : files.entrySet()) {
                    zip.putNextEntry(new ZipEntry(f.getKey()));
                    zip.write(f.getValue().getBytes(StandardCharsets.UTF_8));
                    zip.closeEntry();
                }
            }
            return bytes.toByteArray();
        } catch (IOException e) { throw new java.io.UncheckedIOException(e); }
    }

    /**
     * Add the file to the repository, which has to be private.
     *
     * @return null when it is there, otherwise why not (never containing the token)
     */
    public static String upload(String api, String repo, String token, String path, byte[] content) {
        if (!repo.matches("[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+")) return "repo should look like owner/name";
        try {
            HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15)).build();
            HttpResponse<String> about = http.send(request(api + "/repos/" + repo, token).GET().build(), HttpResponse.BodyHandlers.ofString());
            if (about.statusCode() != 200) return "GitHub answered " + about.statusCode() + " for " + repo + " (check the token and the repo name)";
            var visibility = JsonParser.parseString(about.body()).getAsJsonObject().get("private");
            if (visibility == null || !visibility.getAsBoolean()) return repo + " is not private, so nothing was sent";
            JsonObject body = new JsonObject();
            body.addProperty("message", "report");
            body.addProperty("content", Base64.getEncoder().encodeToString(content));
            HttpResponse<String> put = http.send(request(api + "/repos/" + repo + "/contents/" + path, token)
                    .PUT(HttpRequest.BodyPublishers.ofString(body.toString())).build(), HttpResponse.BodyHandlers.ofString());
            return put.statusCode() == 201 || put.statusCode() == 200 ? null : "GitHub answered " + put.statusCode() + " to the upload (does the token allow writing contents?)";
        } catch (IOException e) { return "couldn't reach GitHub: " + e.getClass().getSimpleName(); }
        catch (InterruptedException e) { Thread.currentThread().interrupt(); return "interrupted"; }
        catch (RuntimeException e) { return "upload failed: " + e.getClass().getSimpleName(); }
    }

    private static HttpRequest.Builder request(String url, String token) {
        return HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(60))
                .header("Authorization", "Bearer " + token).header("Accept", "application/vnd.github+json").header("User-Agent", "playertwo-mod");
    }
}
