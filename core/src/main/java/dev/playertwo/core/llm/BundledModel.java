package dev.playertwo.core.llm;

import dev.playertwo.core.brain.CommandParser;
import dev.playertwo.core.brain.Goal;
import java.io.*;
import java.util.*;
import java.util.zip.GZIPInputStream;

/**
 * The small chat model that ships in the jar, for phrasings the rule parser doesn't know. A network of one hidden layer
 * over hashed words and letter groups says what is being asked for; the item and amount are then picked out of the line.
 * It runs in microseconds, needs no download or server, and only ever picks a goal. Trained by tools/microllm/TrainBundled.
 */
public final class BundledModel implements LlmClient {
    public static final int BUCKETS = 1 << 13, HIDDEN = 48;
    public static final String[] LABELS = {"none", "obtain", "bring", "follow", "stay", "farm", "unload", "refuel", "flatten", "duty", "scan",
            "guard", "trees", "fish", "collect", "shear", "milk", "breed", "torch", "extinguish"};
    private static final double SURE = 0.6;
    private static final String RESOURCE = "/playertwo/intent.bin.gz";

    private final float[][] in;   // BUCKETS x HIDDEN
    private final float[] inBias, outBias;
    private final float[][] out;  // HIDDEN x LABELS
    private final CommandParser items;

    private BundledModel(float[][] in, float[] inBias, float[][] out, float[] outBias, CommandParser items) {
        this.in = in; this.inBias = inBias; this.out = out; this.outBias = outBias; this.items = items;
    }

    /** The shipped model, or empty if this build has none. */
    public static Optional<BundledModel> load(CommandParser items) {
        try (InputStream raw = BundledModel.class.getResourceAsStream(RESOURCE)) {
            if (raw == null) return Optional.empty();
            DataInputStream d = new DataInputStream(new BufferedInputStream(new GZIPInputStream(raw)));
            if (d.readInt() != BUCKETS || d.readInt() != HIDDEN || d.readInt() != LABELS.length) return Optional.empty();
            float[][] in = matrix(d, BUCKETS, HIDDEN);
            float[] inBias = matrix(d, 1, HIDDEN)[0];
            float[][] out = matrix(d, HIDDEN, LABELS.length);
            float[] outBias = matrix(d, 1, LABELS.length)[0];
            return Optional.of(new BundledModel(in, inBias, out, outBias, items));
        } catch (IOException e) {
            return Optional.empty();
        }
    }

    /** Weights are stored one byte each with a scale per matrix. */
    private static float[][] matrix(DataInputStream d, int rows, int cols) throws IOException {
        float scale = d.readFloat();
        float[][] m = new float[rows][cols];
        byte[] row = new byte[cols];
        for (int r = 0; r < rows; r++) {
            d.readFully(row);
            for (int c = 0; c < cols; c++) m[r][c] = row[c] * scale;
        }
        return m;
    }

    private static final Set<String> NUMBERS_AS_WORDS = Set.of("one", "two", "three", "four", "five", "six", "eight", "ten", "dozen", "stack", "few", "some", "couple", "several");

    static List<String> tokens(String line) {
        List<String> out = new ArrayList<>();
        for (String w : line.toLowerCase(Locale.ROOT).replace("'", "").split("[^a-z0-9_:]+")) if (!w.isEmpty()) out.add(w);
        return out;
    }

    /** Which buckets a line lights up. Item names are replaced by a marker, so that new items read like known ones. */
    public static int[] features(String line, Set<Integer> itemTokens) {
        List<String> words = tokens(line);
        for (int i = 0; i < words.size(); i++) {
            if (itemTokens.contains(i)) words.set(i, "_item");
            else if (words.get(i).matches("\\d+") || NUMBERS_AS_WORDS.contains(words.get(i))) words.set(i, "_num");
        }
        Set<Integer> hit = new LinkedHashSet<>();
        String before = "^";
        for (String w : words) {
            hit.add(bucket("w " + w));
            hit.add(bucket("b " + before + " " + w));
            if (!w.startsWith("_")) {
                String padded = "<" + w + ">";
                for (int i = 0; i + 3 <= padded.length(); i++) hit.add(bucket("c " + padded.substring(i, i + 3)));
            }
            before = w;
        }
        hit.add(bucket("b " + before + " $"));
        if (!words.isEmpty()) hit.add(bucket("first " + words.get(0)));
        return hit.stream().mapToInt(Integer::intValue).toArray();
    }

    private static int bucket(String s) { return Math.floorMod(s.hashCode() * 0x9E3779B9, BUCKETS); }

    private static final Map<String, String> ALIASES = Map.ofEntries(
            Map.entry("wood", "oak_log"), Map.entry("logs", "oak_log"), Map.entry("timber", "oak_log"), Map.entry("lumber", "oak_log"),
            Map.entry("cobble", "cobblestone"), Map.entry("iron", "iron_ingot"), Map.entry("gold", "gold_ingot"), Map.entry("copper", "copper_ingot"),
            Map.entry("diamonds", "diamond"), Map.entry("torches", "torch"), Map.entry("planks", "oak_planks"), Map.entry("food", "bread"));

    /** The item named in a line and the words that name it. */
    public record Mention(String item, int from, int to) {}

    /** Longest run of words that names an item. */
    public static Optional<Mention> mention(List<String> words, CommandParser items) {
        for (int len = Math.min(5, words.size()); len > 0; len--) {
            for (int from = 0; from + len <= words.size(); from++) {
                String name = String.join(" ", words.subList(from, from + len));
                Optional<String> id = Optional.ofNullable(ALIASES.get(name)).flatMap(items::resolve).or(() -> items.resolve(name));
                if (id.isPresent()) return Optional.of(new Mention(id.get(), from, from + len));
            }
        }
        return Optional.empty();
    }

    private static final Map<String, Integer> AMOUNTS = Map.ofEntries(Map.entry("a", 1), Map.entry("an", 1), Map.entry("one", 1), Map.entry("couple", 2),
            Map.entry("pair", 2), Map.entry("two", 2), Map.entry("few", 3), Map.entry("three", 3), Map.entry("some", 4), Map.entry("four", 4),
            Map.entry("five", 5), Map.entry("several", 5), Map.entry("six", 6), Map.entry("eight", 8), Map.entry("ten", 10), Map.entry("dozen", 12),
            Map.entry("twenty", 20), Map.entry("stack", 64));

    static int amount(List<String> words, Mention m) {
        for (String w : words) if (w.matches("x?\\d{1,4}x?")) return Math.max(1, Integer.parseInt(w.replace("x", "")));
        int n = 1;
        for (int i = Math.max(0, m.from() - 4); i < m.from(); i++) {
            Integer v = AMOUNTS.get(words.get(i));
            if (v == null) continue;
            n = words.get(i).equals("stack") ? 64 * Math.max(1, n) : v;
        }
        if (words.contains("half") && n >= 64) n = 32;
        return n;
    }

    /** What the line asks for, with how sure the network is. */
    public record Guess(String label, double probability, Optional<Mention> mention) {}

    public Guess guess(String line) {
        List<String> words = tokens(line);
        Optional<Mention> m = mention(words, items);
        Set<Integer> marked = new HashSet<>();
        m.ifPresent(x -> { for (int i = x.from(); i < x.to(); i++) marked.add(i); });
        float[] h = inBias.clone();
        int[] f = features(line, marked);
        float norm = (float) (1 / Math.sqrt(Math.max(1, f.length)));
        for (int b : f) for (int j = 0; j < HIDDEN; j++) h[j] += in[b][j] * norm;
        double[] score = new double[LABELS.length];
        for (int k = 0; k < LABELS.length; k++) score[k] = outBias[k];
        for (int j = 0; j < HIDDEN; j++) {
            if (h[j] <= 0) continue;
            for (int k = 0; k < LABELS.length; k++) score[k] += h[j] * out[j][k];
        }
        double max = Arrays.stream(score).max().getAsDouble(), sum = 0;
        for (int k = 0; k < score.length; k++) { score[k] = Math.exp(score[k] - max); sum += score[k]; }
        int best = 0;
        for (int k = 1; k < score.length; k++) if (score[k] > score[best]) best = k;
        return new Guess(LABELS[best], score[best] / sum, m);
    }

    @Override
    public Optional<Goal> interpret(String message, String context) {
        List<Goal> goals = goals(message);
        return goals.isEmpty() ? Optional.empty() : Optional.of(goals.get(0));
    }

    /** The goals a line asks for, in order; empty if it isn't clearly a request. */
    public List<Goal> goals(String message) {
        Guess g = guess(message);
        if (g.probability() < SURE) return List.of();
        List<String> words = tokens(message);
        return switch (g.label()) {
            case "obtain" -> g.mention().<List<Goal>>map(m -> List.of(new Goal.Obtain(m.item(), amount(words, m)))).orElse(List.of());
            case "bring" -> g.mention().<List<Goal>>map(m -> List.of(new Goal.Obtain(m.item(), amount(words, m)), new Goal.Deliver(m.item(), amount(words, m), "owner"))).orElse(List.of());
            case "follow" -> List.of(new Goal.Follow());
            case "stay" -> List.of(new Goal.Stay());
            case "farm" -> List.of(new Goal.Farm());
            case "unload" -> List.of(new Goal.Unload());
            case "refuel" -> List.of(new Goal.Refuel());
            case "flatten" -> List.of(new Goal.Flatten());
            case "duty" -> List.of(new Goal.Duty());
            case "scan" -> List.of(new Goal.Scan());
            case "guard", "trees", "fish", "collect", "shear", "milk", "breed", "torch", "extinguish" -> List.of(new Goal.Job(g.label(), CommandParser.DEFAULT_RADIUS));
            default -> List.of();
        };
    }
}
