package dev.playertwo.core.machine;

import dev.playertwo.core.brain.Goal;
import java.util.*;

/**
 * The six-side machine connection model. A machine's connections are not tied to whichever
 * face its default configuration happens to use: each kind of connection owns one side of
 * the six, the same side on every machine, and the machine's own side configuration is set
 * to match when the layout is built (see EntityBody's side-config fitting). Which way the
 * machine block faces therefore does not decide where power, liquid or gas may enter.
 *
 * <pre>
 *   SOUTH  power            (a cable cell directly south, the source behind the network)
 *   UP     liquid in/out    (a mechanical pipe over the machine; a poured bucket finds it first)
 *   WEST   gas/slurry in, first gas out of a separator
 *   EAST   second gas in, second gas out of a separator, slurry out
 *   NORTH  gas out of a single-output machine (oxidizer, chemical infuser, condensentrator)
 *   DOWN   items            (declared for completeness; the companion hand-feeds items, so
 *                            no conduit is routed and the item configuration is left alone)
 * </pre>
 *
 * A layout is declared as machines with their needed connections, links between one
 * machine's connection and another's, and power sources. Generation assigns each need its
 * kind's side, then routes the conduit (universal cable, mechanical pipe, pressurized tube)
 * between the cells directly beside the two machines on their assigned sides. Pressurized
 * tube networks carrying different chemicals never touch: touching tubes merge into one
 * network, so a route keeps one cell clear of every other tube network and of every other
 * connection's endpoint cell. One machine working at a time is the assumption throughout:
 * a need has one side, a side carries one connection, and sources sit beside the machine
 * or on its cable network rather than in a shared plant.
 */
public final class MachineConnections {
    private MachineConnections() {}

    /** One of the six sides of a machine block, as an offset from its cell. */
    public enum Side {
        NORTH(0, 0, -1), EAST(1, 0, 0), SOUTH(0, 0, 1), WEST(-1, 0, 0), UP(0, 1, 0), DOWN(0, -1, 0);

        public final int dx, dy, dz;

        Side(int dx, int dy, int dz) { this.dx = dx; this.dy = dy; this.dz = dz; }

        public Side opposite() {
            return switch (this) {
                case NORTH -> SOUTH;
                case SOUTH -> NORTH;
                case EAST -> WEST;
                case WEST -> EAST;
                case UP -> DOWN;
                case DOWN -> UP;
            };
        }

        /** Lowercase name, as blockstate facing values and debug lines spell it. */
        public String label() { return name().toLowerCase(Locale.ROOT); }
    }

    /**
     * A kind of connection a machine can need. {@code transmission} and {@code dataType} are
     * the names the machine's side configuration uses for it (Mekanism's TransmissionType and
     * DataType); {@code conduit} is the block routed between two linked connections, null for
     * hand-fed items; {@code side} is the side this kind always takes.
     */
    public enum Kind {
        POWER("energy", "INPUT", "mekanism:basic_universal_cable", Side.SOUTH),
        FLUID_IN("fluid", "INPUT", "mekanism:basic_mechanical_pipe", Side.UP),
        FLUID_OUT("fluid", "OUTPUT", "mekanism:basic_mechanical_pipe", Side.UP),
        GAS_IN("gas", "INPUT", "mekanism:basic_pressurized_tube", Side.WEST),
        GAS_IN_1("gas", "INPUT_1", "mekanism:basic_pressurized_tube", Side.WEST),
        GAS_IN_2("gas", "INPUT_2", "mekanism:basic_pressurized_tube", Side.EAST),
        GAS_OUT("gas", "OUTPUT", "mekanism:basic_pressurized_tube", Side.NORTH),
        GAS_OUT_1("gas", "OUTPUT_1", "mekanism:basic_pressurized_tube", Side.WEST),
        GAS_OUT_2("gas", "OUTPUT_2", "mekanism:basic_pressurized_tube", Side.EAST),
        SLURRY_IN("slurry", "INPUT", "mekanism:basic_pressurized_tube", Side.WEST),
        SLURRY_OUT("slurry", "OUTPUT", "mekanism:basic_pressurized_tube", Side.EAST),
        ITEM_IN("item", "INPUT", null, Side.DOWN),
        ITEM_OUT("item", "OUTPUT", null, Side.DOWN);

        public final String transmission;
        public final String dataType;
        public final String conduit;
        public final Side side;

        Kind(String transmission, String dataType, String conduit, Side side) {
            this.transmission = transmission;
            this.dataType = dataType;
            this.conduit = conduit;
            this.side = side;
        }

        /** Routing priority: liquid first, then gas, then slurry; power cables route last. */
        int priority() {
            return switch (transmission) {
                case "fluid" -> 1;
                case "gas" -> 2;
                case "slurry" -> 3;
                default -> 0;
            };
        }

        /** The kind an adapter pack names ("power", "gas_in_1", ...), or null if unknown. */
        public static Kind parse(String name) {
            try {
                return valueOf(name.trim().toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException e) {
                return null;
            }
        }
    }

    /** A cell in a layout, as an offset from where the build is anchored. */
    public record Cell(int x, int y, int z) {
        public Cell plus(Side side) { return new Cell(x + side.dx, y + side.dy, z + side.dz); }

        List<Cell> neighbours() {
            List<Cell> out = new ArrayList<>(6);
            for (Side s : Side.values()) out.add(plus(s));
            return out;
        }
    }

    /**
     * One connection a machine needs, named within the machine ("gas_out_2"). An inactive
     * need is declared so its side is known and kept clear, but its configuration is set to
     * NONE: a separator's byproduct gas has nowhere to go in the layout, and ejecting it
     * into a neighbouring tube would contaminate that tube's chemical.
     */
    public record Need(String id, Kind kind, boolean active) {
        public Need(String id, Kind kind) { this(id, kind, true); }

        public static Need inactive(String id, Kind kind) { return new Need(id, kind, false); }
    }

    /**
     * A machine in a layout: its block, its cell, the connections it needs, and any further
     * transmissions its configuration carries that the layout does not use (a dissolution
     * chamber's infusion and pigment outputs), which are configured NONE on every side so a
     * routed tube beside the machine cannot connect to them.
     */
    public record Machine(String id, String block, Cell at, List<Need> needs, List<String> disableTransmissions) {
        public Machine(String id, String block, Cell at, List<Need> needs) {
            this(id, block, at, needs, List.of());
        }

        Need need(String needId) {
            for (Need n : needs) if (n.id().equals(needId)) return n;
            throw new IllegalArgumentException(id + " has no need " + needId);
        }
    }

    /** A conduit link between two machines' connections. Links sharing a need are one network.
     *  {@code network} names what the conduit carries ("oxygen", "power", ...), so an existing
     *  pipeline can be reused only by a link carrying the same thing. */
    public record Link(String fromMachine, String fromNeed, String toMachine, String toNeed, String network) {
        public Link(String fromMachine, String fromNeed, String toMachine, String toNeed) {
            this(fromMachine, fromNeed, toMachine, toNeed, null);
        }
    }

    /** A conduit pipeline already standing where a layout is built: its conduit block, what it
     *  carries, and its cells. A link carrying the same thing may join it instead of laying a
     *  parallel run; every other conduit keeps clear of it. */
    public record ExistingPipeline(String conduit, String network, Set<Cell> cells) {}

    /** A power source on the cable network; the cable touches its north face. */
    public record Source(Cell at, String item, String state) {}

    /** A need with its assigned side and the conduit cell directly beside the machine. */
    public record Assignment(Machine machine, Need need, Side side, Cell endpoint) {}

    /**
     * The side configuration to apply to one placed machine: for one transmission, the data
     * type name for each of the six sides (NONE where the layout connects nothing).
     */
    public record SideConfig(Cell at, String block, String transmission, Map<Side, String> dataBySide) {}

    /** A generated layout: placements to build, assignments made, configurations to apply. */
    /** One routed conduit network: its conduit block and the cells it occupies. */
    public record Network(String conduit, Set<Cell> cells) {}

    public record Layout(List<Goal.Placement> placements, List<Assignment> assignments,
                         List<SideConfig> sideConfigs, List<Link> links,
                         List<Network> conduitNetworks) {}

    /**
     * Generate a layout from its declaration. Machines face north (the facing is then
     * irrelevant to connections, which the side configuration decides); sources keep their
     * declared state. Throws IllegalStateException if the declaration cannot be routed, so
     * a layout that cannot work fails in tests rather than in the world.
     */
    public static Layout generate(List<Machine> machines, List<Link> links, List<Source> sources) {
        return generate(machines, links, sources, List.of());
    }

    public static Layout generate(List<Machine> machines, List<Link> links, List<Source> sources,
                                  List<ExistingPipeline> existing) {
        return generate(machines, links, sources, existing, 500);
    }

    /** Generate with a bounded routing search, for placement search inside a server tick. */
    public static Layout generate(List<Machine> machines, List<Link> links, List<Source> sources,
                                  List<ExistingPipeline> existing, int maxRouteAttempts) {
        Map<String, Machine> byId = new LinkedHashMap<>();
        for (Machine m : machines) byId.put(m.id(), m);
        Map<Cell, String> nodeCells = new HashMap<>();
        for (Machine m : machines) nodeCells.put(m.at(), m.id());
        for (Source s : sources) nodeCells.put(s.at(), "source");

        // Links sharing a need (two oxidizers into one condensentrator input) are one
        // network: union them so routing joins the existing tubes instead of avoiding them.
        int[] parent = new int[links.size()];
        for (int i = 0; i < parent.length; i++) parent[i] = i;
        Map<String, Integer> seenNeed = new HashMap<>();
        for (int i = 0; i < links.size(); i++) {
            Link l = links.get(i);
            for (String key : List.of(l.fromMachine() + "." + l.fromNeed(), l.toMachine() + "." + l.toNeed())) {
                Integer prev = seenNeed.put(key, i);
                if (prev != null) union(parent, prev, i);
            }
        }
        Map<String, Integer> networkOf = new HashMap<>();
        Map<String, Set<String>> peers = new HashMap<>();
        for (int i = 0; i < links.size(); i++) {
            Link l = links.get(i);
            networkOf.put(l.fromMachine() + "." + l.fromNeed(), find(parent, i));
            networkOf.put(l.toMachine() + "." + l.toNeed(), find(parent, i));
            peers.computeIfAbsent(l.fromMachine() + "." + l.fromNeed(), k -> new HashSet<>()).add(l.toMachine());
            peers.computeIfAbsent(l.toMachine() + "." + l.toNeed(), k -> new HashSet<>()).add(l.fromMachine());
        }

        Map<String, String> networkName = new HashMap<>();
        for (Link l : links) if (l.network() != null) {
            networkName.put(l.fromMachine() + "." + l.fromNeed(), l.network());
            networkName.put(l.toMachine() + "." + l.toNeed(), l.network());
        }
        Map<Cell, ExistingPipeline> existingCells = new HashMap<>();
        for (ExistingPipeline e : existing) for (Cell c : e.cells()) existingCells.put(c, e);
        for (Cell c : nodeCells.keySet())
            if (existingCells.containsKey(c))
                throw new IllegalStateException("machine/source cell " + c + " is an existing conduit");

        // Assign each need its kind's side. The endpoint cell beside the machine must be
        // free, clear of other machines (a tube there would touch their faces), and claimed
        // by no other connection unless it is the same network or the shared cable network.
        List<Assignment> assignments = new ArrayList<>();
        Map<String, Assignment> assigned = new HashMap<>();
        Map<Cell, String> claims = new HashMap<>(); // endpoint -> conduit + network key
        for (Machine m : machines) {
            Set<Side> used = EnumSet.noneOf(Side.class);
            for (Need need : m.needs()) {
                if (need.kind().conduit == null) continue; // hand-fed items take no side
                Side side = need.kind().side;
                if (!used.add(side))
                    throw new IllegalStateException(m.id() + ": two needs on side " + side);
                Cell endpoint = m.at().plus(side);
                if (nodeCells.containsKey(endpoint))
                    throw new IllegalStateException(m.id() + "." + need.id() + " endpoint " + endpoint + " is occupied");
                ExistingPipeline standing = existingCells.get(endpoint);
                if (standing != null && !(standing.conduit().equals(need.kind().conduit)
                        && (need.kind() == Kind.POWER
                            || standing.network().equals(networkName.get(m.id() + "." + need.id())))))
                    throw new IllegalStateException(m.id() + "." + need.id() + " endpoint " + endpoint
                            + " is an existing " + standing.network() + " pipeline");
                for (Cell n : endpoint.neighbours()) {
                    String other = nodeCells.get(n);
                    if (other != null && !n.equals(m.at()) && !other.equals("source")
                            && !peers.getOrDefault(m.id() + "." + need.id(), Set.of()).contains(other))
                        throw new IllegalStateException(m.id() + "." + need.id() + " endpoint " + endpoint
                                + " touches " + other);
                }
                Integer net = networkOf.get(m.id() + "." + need.id());
                String claim = need.kind().conduit + "@" + (net != null ? net
                        : need.kind() == Kind.POWER ? "power" : "unlinked:" + m.id() + "." + need.id());
                String priorClaim = claims.putIfAbsent(endpoint, claim);
                if (priorClaim != null && !priorClaim.equals(claim)
                        && !(need.kind() == Kind.POWER && priorClaim.startsWith("mekanism:basic_universal_cable@")))
                    throw new IllegalStateException(m.id() + "." + need.id() + " endpoint " + endpoint
                            + " already claimed by " + priorClaim);
                Assignment a = new Assignment(m, need, side, endpoint);
                assignments.add(a);
                assigned.put(m.id() + "." + need.id(), a);
            }
        }

        // Endpoint cells of different tube/pipe networks must not touch either: the tubes
        // standing there would merge the networks before any routing begins.
        for (var a : claims.entrySet()) for (var b : claims.entrySet()) {
            if (a.getKey().equals(b.getKey()) || a.getValue().equals(b.getValue())) continue;
            if (a.getValue().contains("@unlinked:") || b.getValue().contains("@unlinked:")) continue;
            String conduit = a.getValue().substring(0, a.getValue().indexOf('@'));
            if (!conduit.equals(b.getValue().substring(0, b.getValue().indexOf('@')))) continue;
            if (conduit.equals(Kind.POWER.conduit)) continue;
            if (manhattan(a.getKey(), b.getKey()) == 1)
                throw new IllegalStateException("conduit endpoints " + a.getKey() + " (" + a.getValue()
                        + ") and " + b.getKey() + " (" + b.getValue() + ") touch: their networks would merge");
        }

        // Route the non-power links. Order matters (a tube routed early can enclose a later
        // endpoint), so try the natural order first, then deterministic shuffles, until
        // every link routes. The declaration is fixed, so the result is fixed.
        List<Link> routable = links.stream()
                .filter(l -> byId.get(l.fromMachine()).need(l.fromNeed()).kind() != Kind.POWER).toList();
        List<Link> base = new ArrayList<>(routable);
        base.sort(Comparator
                .comparingInt((Link l) -> byId.get(l.fromMachine()).need(l.fromNeed()).kind().priority())
                .thenComparingInt(l -> -manhattan(assigned.get(l.fromMachine() + "." + l.fromNeed()).endpoint(),
                        assigned.get(l.toMachine() + "." + l.toNeed()).endpoint())));
        Set<Cell> boundCells = new HashSet<>(nodeCells.keySet());
        boundCells.addAll(existingCells.keySet());
        Bounds bounds = Bounds.around(boundCells);
        Map<Cell, String> occupied = null;
        List<Goal.Placement> conduits = null;
        List<Network> conduitNetworks = List.of();
        Random rng = new Random(42);
        for (int attempt = 0; attempt <= maxRouteAttempts && conduits == null; attempt++) {
            List<Link> order = new ArrayList<>(base);
            if (attempt > 0) Collections.shuffle(order, rng);
            Map<Cell, String> occ = new HashMap<>(nodeCells);
            existingCells.forEach((c, e) -> occ.put(c, e.conduit()));
            Map<Integer, Set<Cell>> networks = new HashMap<>();
            Map<Integer, String> networkConduit = new HashMap<>();
            int existingId = -1;
            for (ExistingPipeline e : existing) {
                if (e.conduit().equals(Kind.POWER.conduit)) continue;
                Integer joinNet = null;
                for (Link l : links)
                    if (e.network().equals(l.network())) { joinNet = networkOf.get(l.fromMachine() + "." + l.fromNeed()); break; }
                int id = joinNet != null ? joinNet : existingId--;
                networks.computeIfAbsent(id, k -> new HashSet<>()).addAll(e.cells());
                networkConduit.put(id, e.conduit());
            }
            List<Goal.Placement> placed = new ArrayList<>();
            boolean ok = true;
            for (Link l : order) {
                Assignment from = assigned.get(l.fromMachine() + "." + l.fromNeed());
                Assignment to = assigned.get(l.toMachine() + "." + l.toNeed());
                int net = networkOf.get(l.fromMachine() + "." + l.fromNeed());
                Set<Cell> join = networks.getOrDefault(net, Set.of());
                List<Cell> path = route(from.endpoint(), to.endpoint(), from.need().kind(), net, join,
                        Set.of(l.fromMachine(), l.toMachine()), occ, networks, claims, nodeCells, bounds);
                if (path == null) { ok = false; break; }
                Set<Cell> cells = new HashSet<>(join);
                cells.addAll(path);
                networks.put(net, cells);
                networkConduit.put(net, from.need().kind().conduit);
                for (Cell c : path)
                    if (!occ.containsKey(c)) {
                        occ.put(c, from.need().kind().conduit);
                        placed.add(new Goal.Placement(c.x(), c.y(), c.z(), from.need().kind().conduit, true));
                    }
            }
            if (ok) {
                occupied = occ;
                conduits = placed;
                conduitNetworks = networks.entrySet().stream()
                        .map(e -> new Network(networkConduit.get(e.getKey()), Set.copyOf(e.getValue()))).toList();
            }
        }
        if (conduits == null) throw new IllegalStateException("no routing order connects every link");

        // Power last: each machine's cable cell routes to a source's north cell, reusing
        // cable already laid, so the network is one run of cable rather than a run per machine.
        Set<Cell> cableCells = new HashSet<>();
        for (ExistingPipeline e : existing)
            if (e.conduit().equals(Kind.POWER.conduit)) cableCells.addAll(e.cells());
        for (Machine m : machines) {
            Assignment power = assigned.get(m.id() + ".power");
            if (power == null) continue;
            Set<Cell> goals = new HashSet<>();
            for (Source s : sources) goals.add(s.at().plus(Side.NORTH));
            List<Cell> path = routePower(power.endpoint(), goals, cableCells, occupied, nodeCells, bounds);
            if (path == null) throw new IllegalStateException(m.id() + " power cannot reach a source");
            for (Cell c : path)
                if (cableCells.add(c) && !occupied.containsKey(c)) {
                    occupied.put(c, Kind.POWER.conduit);
                    conduits.add(new Goal.Placement(c.x(), c.y(), c.z(), Kind.POWER.conduit, true));
                }
        }

        List<Goal.Placement> placements = new ArrayList<>();
        for (Machine m : machines)
            placements.add(new Goal.Placement(m.at().x(), m.at().y(), m.at().z(), m.block(), true, "facing=north"));
        for (Source s : sources)
            placements.add(new Goal.Placement(s.at().x(), s.at().y(), s.at().z(), s.item(), true, s.state()));
        conduits.sort(Comparator.comparingInt(Goal.Placement::y)
                .thenComparingInt(Goal.Placement::z).thenComparingInt(Goal.Placement::x));
        placements.addAll(conduits);

        return new Layout(List.copyOf(placements), List.copyOf(assignments), sideConfigs(machines, assigned), List.copyOf(links), conduitNetworks);
    }

    /** The configuration to apply per machine and transmission, NONE on unconnected sides. */
    private static List<SideConfig> sideConfigs(List<Machine> machines, Map<String, Assignment> assigned) {
        List<SideConfig> out = new ArrayList<>();
        for (Machine m : machines) {
            Map<String, Map<Side, String>> byTransmission = new LinkedHashMap<>();
            for (Need need : m.needs()) {
                if (need.kind().conduit == null) continue;
                Map<Side, String> sides = byTransmission.computeIfAbsent(need.kind().transmission, k -> {
                    Map<Side, String> all = new EnumMap<>(Side.class);
                    for (Side s : Side.values()) all.put(s, "NONE");
                    return all;
                });
                if (need.active()) sides.put(need.kind().side, need.kind().dataType);
            }
            for (String transmission : m.disableTransmissions()) {
                Map<Side, String> all = new EnumMap<>(Side.class);
                for (Side s : Side.values()) all.put(s, "NONE");
                byTransmission.putIfAbsent(transmission, all);
            }
            byTransmission.forEach((transmission, sides) ->
                    out.add(new SideConfig(m.at(), m.block(), transmission, Map.copyOf(sides))));
        }
        return List.copyOf(out);
    }

    private record Bounds(int minX, int maxX, int minZ, int maxZ) {
        static Bounds around(Set<Cell> cells) {
            int minX = Integer.MAX_VALUE, maxX = Integer.MIN_VALUE, minZ = Integer.MAX_VALUE, maxZ = Integer.MIN_VALUE;
            for (Cell c : cells) {
                minX = Math.min(minX, c.x()); maxX = Math.max(maxX, c.x());
                minZ = Math.min(minZ, c.z()); maxZ = Math.max(maxZ, c.z());
            }
            return new Bounds(minX - 8, maxX + 9, minZ - 4, maxZ + 8);
        }

        boolean contains(Cell c) {
            return c.x() >= minX && c.x() <= maxX && c.y() >= 0 && c.y() <= 3 && c.z() >= minZ && c.z() <= maxZ;
        }
    }

    private static int manhattan(Cell a, Cell b) {
        return Math.abs(a.x() - b.x()) + Math.abs(a.y() - b.y()) + Math.abs(a.z() - b.z());
    }

    private static int find(int[] parent, int i) {
        while (parent[i] != i) { parent[i] = parent[parent[i]]; i = parent[i]; }
        return i;
    }

    private static void union(int[] parent, int a, int b) {
        int ra = find(parent, a), rb = find(parent, b);
        if (ra != rb) parent[ra] = rb;
    }

    private record Step(int cost, Cell cell) {}

    private static final Comparator<Step> STEP_ORDER = Comparator.comparingInt(Step::cost)
            .thenComparingInt(s -> s.cell().x()).thenComparingInt(s -> s.cell().y()).thenComparingInt(s -> s.cell().z());

    /**
     * One conduit run between two endpoint cells (or into the cells its network already
     * occupies). Pressurized tubes keep clear of other tube networks and their endpoints,
     * because touching tubes merge; every conduit keeps clear of machines it does not serve,
     * because a tube against a machine face is a connection the layout did not declare.
     */
    private static List<Cell> route(Cell start, Cell goal, Kind kind, int net, Set<Cell> join,
                                    Set<String> peers, Map<Cell, String> occupied,
                                    Map<Integer, Set<Cell>> networks, Map<Cell, String> claims,
                                    Map<Cell, String> nodeCells, Bounds bounds) {
        boolean tube = kind.conduit.equals("mekanism:basic_pressurized_tube");
        Set<Cell> forbidden = new HashSet<>();
        Set<Cell> claimObstacles = new HashSet<>();
        String ownClaim = kind.conduit + "@" + net;
        for (var e : claims.entrySet()) {
            if (e.getValue().equals(ownClaim)) continue;
            claimObstacles.add(e.getKey());
            if (tube && e.getValue().startsWith("mekanism:basic_pressurized_tube@"))
                forbidden.addAll(e.getKey().neighbours());
        }
        if (tube) for (var e : networks.entrySet()) {
            if (e.getKey() == net) continue;
            for (Cell c : e.getValue()) forbidden.addAll(c.neighbours());
        }
        Map<Cell, Integer> dist = new HashMap<>();
        Map<Cell, Cell> prev = new HashMap<>();
        PriorityQueue<Step> pq = new PriorityQueue<>(STEP_ORDER);
        dist.put(start, 0);
        pq.add(new Step(0, start));
        Cell end = null;
        while (!pq.isEmpty()) {
            Step step = pq.poll();
            if (step.cost() != dist.getOrDefault(step.cell(), -1)) continue;
            Cell c = step.cell();
            if (c.equals(goal) || join.contains(c)) { end = c; break; }
            for (Side side : Side.values()) {
                Cell n = c.plus(side);
                if (!bounds.contains(n)) continue;
                boolean endpoint = n.equals(start) || n.equals(goal) || join.contains(n);
                if (!endpoint && (occupied.containsKey(n) || claimObstacles.contains(n) || forbidden.contains(n)))
                    continue;
                if (!endpoint) {
                    boolean touchesOther = false;
                    for (Cell nn : n.neighbours()) {
                        String other = nodeCells.get(nn);
                        if (other != null && !other.equals("source") && !peers.contains(other)) touchesOther = true;
                    }
                    if (touchesOther) continue;
                }
                int cost = step.cost() + 10 + (n.y() > 0 ? 1 : 0);
                // Keep clear of other connections' endpoint cells where possible: a tube
                // hugging an endpoint encloses it and strands that link's own route.
                for (Cell nn : n.neighbours()) {
                    String claim = claims.get(nn);
                    if (claim != null && !claim.equals(ownClaim)) cost += 8;
                }
                if (cost < dist.getOrDefault(n, Integer.MAX_VALUE)) {
                    dist.put(n, cost);
                    prev.put(n, c);
                    pq.add(new Step(cost, n));
                }
            }
        }
        if (end == null) return null;
        List<Cell> path = new ArrayList<>();
        for (Cell c = end; c != null; c = prev.get(c)) {
            path.add(c);
            if (c.equals(start)) break;
        }
        Collections.reverse(path);
        return path;
    }

    /** A cable run from a machine's power cell to a source, reusing cable already laid. */
    private static List<Cell> routePower(Cell start, Set<Cell> goals, Set<Cell> cableCells,
                                         Map<Cell, String> occupied, Map<Cell, String> nodeCells, Bounds bounds) {
        Map<Cell, Integer> dist = new HashMap<>();
        Map<Cell, Cell> prev = new HashMap<>();
        PriorityQueue<Step> pq = new PriorityQueue<>(STEP_ORDER);
        dist.put(start, 0);
        pq.add(new Step(0, start));
        Cell end = null;
        while (!pq.isEmpty()) {
            Step step = pq.poll();
            if (step.cost() != dist.getOrDefault(step.cell(), -1)) continue;
            Cell c = step.cell();
            if (goals.contains(c) || (cableCells.contains(c) && !c.equals(start))) { end = c; break; }
            for (Side side : Side.values()) {
                Cell n = c.plus(side);
                if (!bounds.contains(n) || nodeCells.containsKey(n)) continue;
                String occ = occupied.get(n);
                if (occ != null && !occ.equals(Kind.POWER.conduit)) continue;
                int cost = step.cost() + (cableCells.contains(n) ? 0 : 10) + (n.y() > 0 ? 1 : 0);
                if (cost < dist.getOrDefault(n, Integer.MAX_VALUE)) {
                    dist.put(n, cost);
                    prev.put(n, c);
                    pq.add(new Step(cost, n));
                }
            }
        }
        if (end == null) return null;
        List<Cell> path = new ArrayList<>();
        for (Cell c = end; c != null; c = prev.get(c)) {
            path.add(c);
            if (c.equals(start)) break;
        }
        Collections.reverse(path);
        return path;
    }
}
