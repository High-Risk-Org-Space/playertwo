import dev.playertwo.core.brain.CommandParser;
import dev.playertwo.core.llm.BundledModel;
import java.io.*;
import java.util.*;
import java.util.zip.GZIPOutputStream;

/**
 * Trains the model bundled in the jar from phrasing templates, on the CPU, in about a minute:
 *   java -cp <core classes> tools/microllm/TrainBundled.java core/src/main/resources/playertwo/intent.bin.gz
 * Seeded, so the same templates give the same weights. Accuracy is judged by BundledModelTest on lines written apart from these.
 */
public class TrainBundled {
    static final Map<String, String[]> T = new LinkedHashMap<>();
    static void t(String label, String lines) { T.put(label, lines.split("\\|")); }
    static {
        t("obtain", "get {q} {i}|grab {q} {i}|fetch {q} {i}|i need {q} {i}|can you get me {q} {i}|could you please gather {q} {i}|go find {q} {i}|make {q} {i}|craft {q} {i}|collect {q} {i}|mine {q} {i}|im going to need {q} {i}|would you mind getting {q} {i}|rustle up {q} {i}|hey {q} {i} when you can|im building a house and need {q} {i}|were running low on {i} get {q}|pls get {q} {i}|{i} x{n}|{n} {i} please|yo get {q} {i}|can u grab {q} {i} for me|i want {q} {i}|go get me {q} {i} would you|round up {q} {i}|go chop {q} {i}|go dig {q} {i}|smelt {q} {i}|cook {q} {i}|we need more {i}|we could use {q} {i}|any chance of {q} {i}|id love {q} {i}|stock up on {i}|obtain {q} {i}|find us {q} {i}|build me {q} {i}|pick up {q} {i} from somewhere|dig up some {i}|go and get {q} {i}|could you make {q} {i}|im out of {i} make some");
        t("bring", "bring me {q} {i}|bring {q} {i} over to me|hand me {q} {i}|deliver {q} {i} to me|pass me {q} {i}|give me {q} {i}|toss me {q} {i}|can i have {q} {i}|bring {q} {i} here|take {q} {i} to me|drop {q} {i} by me|fetch {q} {i} and give it to me|let me have {q} {i}|share {q} {i} with me|i want you to bring me {q} {i}");
        t("follow", "follow me|come here|come with me|stick with me|walk with me|keep up|tag along|follow|over here come on|lets go follow me|come on were leaving|dont fall behind|to me|come to me|heel|stay close|stay by my side|come along|get over here|join me|were heading out|on me|right behind me please|accompany me|move with me");
        t("stay", "stay|wait here|stay here|hold on|stop|stand still|stay put|hang on a sec|wait for me|dont move|stop what youre doing|cancel that and wait|never mind just stay|halt|freeze|remain here|park yourself there|dont go anywhere|take a break|sit tight|pause|enough stop|quit that|hold position|wait up here");
        t("farm", "farm|harvest the crops|tend the farm|tend the wheat|take care of the crops|harvest and replant|go farm for me|work the fields|please harvest everything thats ripe|do some farming|look after the garden|the wheat is ready deal with it|reap the harvest|bring in the carrots|handle the potatoes field|get farming|crops need picking|mind the allotment");
        t("unload", "unload|unload your inventory|drop off your stuff|empty your backpack|put your stuff away|stash your items|unload into the chest|store your items|drop it off|empty your inventory please|dump your loot in the chest|clear out your pockets|put everything away|deposit your haul|go put that in storage|your bag is full sort it into a chest|offload your things|stow your gear");
        t("refuel", "refuel|fuel the generator|top up the generators|feed the machines coal|keep the engines running with fuel|the generator is out of fuel|put coal in the generator|fill up the burner|stoke the furnace engine|the machines stopped add fuel|power is out feed the generator|load fuel into the dynamo");
        t("flatten", "flatten|flatten the area|level the ground|make this flat|clear the bumps here|level out this land|smooth out the terrain|i want a flat patch here|get rid of this hill|even out the floor outside|grade this area|prepare flat ground for building");
        t("duty", "work|get to work|start working|on duty|do your job|do your duties|follow your orders|back to work|time to work|carry out your orders|begin your shift|go about your tasks|do your chores|resume your assignments|clock in");
        t("scan", "scan|check the chests|look in the containers|go through the storage|see whats in the chests|take stock of our storage|inventory the chests|have a look inside those boxes|find out what we have stored|audit the storeroom|peek in the barrels|learn what is in each chest");
        t("guard", "guard here|guard this area|patrol the base|keep watch over this place|defend the house|stand guard here|kill monsters around here|keep this area safe|protect the village|watch the perimeter|dont let anything hostile in|sentry duty here|clear out the monsters nearby");
        t("trees", "chop trees|cut down the trees|go lumberjacking|fell the forest nearby|do some woodcutting|clear these trees|harvest the trees and replant|take down those trees|log this area|tree duty|get chopping the woods around here|manage the tree farm");
        t("fish", "fish|go fishing|catch some fish|cast a line|do some angling|try your luck with the rod|fish in the pond|get us seafood from the lake|put that fishing rod to use|go catch dinner in the river");
        t("collect", "collect the drops|pick up items|pick everything up off the floor|gather the loose items|clean up the ground|hoover up the drops|grab whatever is lying around|tidy the items on the floor|pick up the litter|sweep up the dropped loot");
        t("shear", "shear the sheep|go shearing|collect wool from the sheep|give the sheep a haircut|trim the flock|get the fleece off them|the sheep need shearing|clip the sheep");
        t("milk", "milk the cows|go milking|fill buckets with milk from the cows|get milk from the herd|the cows need milking|tap the goats for milk|milk time");
        t("breed", "breed the animals|make more cows|multiply the chickens|feed the animals so they have babies|grow the herd|mate the pigs|we need more livestock breed them|increase the flock");
        t("torch", "place torches|light up the area|put torches around|its too dark light this place|spawn proof with torches|illuminate the cave|add some lighting here|torch up the tunnel");
        t("extinguish", "put out the fire|extinguish the flames|something is burning put it out|stop the fire spreading|douse the blaze|the roof is on fire handle it|firefighting duty|get those flames out");
        t("none", "nice weather today|lol|whats the time|where is the nearest village|hey steve want to trade|anyone seen my pickaxe|brb|gg|that creeper was huge|who wants to go to the nether|i love this texture pack|why is my game lagging|good morning|thanks|ok|haha nice|how many diamonds do you have|should i build here or there|i think the server is restarting|can someone give me op|lets play bedwars later|whats your name|are you a bot|i died again|the sun is setting|help me decide stone or deepslate bricks|is it raining|hello|good job|you are great|what are you doing|this base looks amazing|i found a stronghold|my sword broke|see you tomorrow|that was close|the farm looks nice|i like your skin|did you see that|where did i put the map|no way|yes|maybe later|im going to sleep|how was your day|that tree is tall|these cows are cute|we have a lot of wood already|i flattened it yesterday|the chests are a mess lol|fishing is boring|fire is pretty|dont you love torches|sheep are funny|i used to follow that server");
    }
    static final String[] ITEMS = {"oak log", "cobblestone", "iron ingot", "diamond", "stick", "coal", "torch", "bread", "oak planks", "glass", "sand", "gravel", "wool", "arrow", "bucket", "ladder", "chest", "furnace", "wheat", "apple", "string", "leather", "brick", "paper", "book", "gold ingot", "redstone", "obsidian", "dirt", "stone", "iron pickaxe", "stone axe"};
    static final String[] Q = {"a", "an", "one", "a couple of", "a pair of", "two", "a few", "three", "some", "four", "five", "several", "six", "eight", "ten", "a dozen", "twenty", "half a stack of", "a stack of", "two stacks of", "16", "32", "64", "7", "12", "3", "", "more", "some more", "the"};
    static final String[] PRE = {"", "", "", "", "hey ", "ok ", "please ", "can you ", "could you ", "p2 ", "buddy ", "alright ", "now ", "would you ", "i want you to ", "when you get a chance "};
    static final String[] POST = {"", "", "", "", " please", " pls", " thanks", " thx", " now", " for me", " ok", " would you", " when you can", " quickly", " buddy"};

    public static void main(String[] args) throws Exception {
        Random r = new Random(7);
        Set<String> ids = new LinkedHashSet<>();
        for (String i : ITEMS) ids.add("minecraft:" + i.replace(' ', '_'));
        CommandParser parser = new CommandParser(ids);
        String[] labels = BundledModel.LABELS;
        List<int[]> xs = new ArrayList<>();
        List<Integer> ys = new ArrayList<>();
        for (int k = 0; k < labels.length; k++) {
            String[] lines = T.get(labels[k]);
            int n = labels[k].equals("none") || labels[k].equals("obtain") ? 6000 : 2000;
            for (int s = 0; s < n; s++) {
                String line = lines[r.nextInt(lines.length)].replace("{q}", Q[r.nextInt(Q.length)]).replace("{n}", "" + (1 + r.nextInt(64))).replace("{i}", ITEMS[r.nextInt(ITEMS.length)] + (r.nextInt(3) == 0 ? "s" : ""));
                if (!labels[k].equals("none")) line = PRE[r.nextInt(PRE.length)] + line + POST[r.nextInt(POST.length)];
                if (r.nextInt(10) == 0 && line.length() > 6) { int at = 1 + r.nextInt(line.length() - 2); line = line.substring(0, at) + line.substring(at + 1); } // typo
                var m = BundledModel.mention(Arrays.stream(line.toLowerCase().replace("'", "").split("[^a-z0-9_:]+")).filter(w -> !w.isEmpty()).toList(), parser);
                Set<Integer> marked = new HashSet<>();
                m.ifPresent(x -> { for (int i = x.from(); i < x.to(); i++) marked.add(i); });
                xs.add(BundledModel.features(line, marked));
                ys.add(k);
            }
        }
        int B = BundledModel.BUCKETS, H = BundledModel.HIDDEN, K = labels.length;
        float[][] in = new float[B][H], out = new float[H][K];
        float[] ib = new float[H], ob = new float[K];
        for (float[] row : in) for (int j = 0; j < H; j++) row[j] = (float) (r.nextGaussian() * 0.05);
        for (float[] row : out) for (int j = 0; j < K; j++) row[j] = (float) (r.nextGaussian() * 0.15);
        Arrays.fill(ib, 0.1f);
        List<Integer> order = new ArrayList<>();
        for (int i = 0; i < xs.size(); i++) order.add(i);
        for (int epoch = 0; epoch < 8; epoch++) {
            Collections.shuffle(order, r);
            float lr = 0.15f * (1 - epoch / 9f);
            double loss = 0;
            for (int i : order) {
                int[] x = xs.get(i);
                float norm = (float) (1 / Math.sqrt(Math.max(1, x.length)));
                float[] h = ib.clone();
                for (int b : x) for (int j = 0; j < H; j++) h[j] += in[b][j] * norm;
                double[] p = new double[K];
                for (int k = 0; k < K; k++) { p[k] = ob[k]; for (int j = 0; j < H; j++) if (h[j] > 0) p[k] += h[j] * out[j][k]; }
                double max = Arrays.stream(p).max().getAsDouble(), sum = 0;
                for (int k = 0; k < K; k++) { p[k] = Math.exp(p[k] - max); sum += p[k]; }
                for (int k = 0; k < K; k++) p[k] /= sum;
                loss -= Math.log(Math.max(1e-9, p[ys.get(i)]));
                p[ys.get(i)] -= 1;
                float[] gh = new float[H];
                for (int j = 0; j < H; j++) {
                    if (h[j] <= 0) continue;
                    for (int k = 0; k < K; k++) { gh[j] += (float) (p[k] * out[j][k]); out[j][k] -= (float) (lr * p[k] * h[j]); }
                }
                for (int k = 0; k < K; k++) ob[k] -= (float) (lr * p[k]);
                for (int j = 0; j < H; j++) ib[j] -= lr * gh[j] * 0.1f;
                for (int b : x) for (int j = 0; j < H; j++) in[b][j] -= lr * gh[j] * norm;
            }
            System.out.printf("epoch %d loss %.4f%n", epoch, loss / order.size());
        }
        try (DataOutputStream d = new DataOutputStream(new BufferedOutputStream(new GZIPOutputStream(new FileOutputStream(args[0]))))) {
            d.writeInt(B); d.writeInt(H); d.writeInt(K);
            write(d, in); write(d, new float[][] {ib}); write(d, out); write(d, new float[][] {ob});
        }
        System.out.println("wrote " + args[0] + " (" + new File(args[0]).length() / 1024 + " KiB, " + xs.size() + " lines)");
    }

    static void write(DataOutputStream d, float[][] m) throws IOException {
        float max = 1e-6f;
        for (float[] row : m) for (float v : row) max = Math.max(max, Math.abs(v));
        float scale = max / 127;
        d.writeFloat(scale);
        for (float[] row : m) for (float v : row) d.writeByte(Math.round(v / scale));
    }
}
