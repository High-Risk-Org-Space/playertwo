package dev.playertwo.core.category.placing;

import dev.playertwo.core.brain.Goal;
import dev.playertwo.core.machine.MachineConnections;
import dev.playertwo.core.machine.MachineConnections.*;
import java.util.*;

/**
 * Grouped-machine placement: where a chain of machines stands, not just how its conduits
 * route. A group is declared as machine specs (block + six-side needs, no positions), links
 * between their connections naming what each conduit carries, and power sources. Placement
 * searches candidate cells for the arrangement {@link MachineConnections#generate} routes
 * with the best score: fewest new conduit cells first, then smallest footprint, then clear
 * access in front of each machine and room to expand beside the group.
 *
 * <p>Existing pipelines are part of the score, not an afterthought: a link carrying the same
 * thing as a standing pipeline may join it, power may join a standing cable, and laying no
 * new conduit scores better than laying a parallel run — so beside an existing plant the
 * group settles against its pipelines, and with nothing around it builds the compact
 * greenfield layout instead. The naive row (machines east in declaration order, sources
 * south) is always one candidate, so the result is never worse than the row it replaces;
 * its conduit count is reported for comparison.
 *
 * <p>The first spec may pin its cell (the primary machine the order names stands where the
 * build anchor expects it); every other machine and source is placed by the search. Search
 * is deterministic: fixed candidate cells, fixed starting arrangements, hill-climbing one
 * machine at a time until no move improves the score.
 */
public final class MachineGroupLayout {
    private MachineGroupLayout() {}

    /** One machine to place: block and needs, optionally pinned to a cell. */
    public record Spec(String id, String block, List<Need> needs, List<String> disableTransmissions, Cell pinned, Cell starting) {
        public Spec(String id, String block, List<Need> needs) {
            this(id, block, needs, List.of(), null, null);
        }

        public Spec pinnedAt(Cell at) {
            return new Spec(id, block, needs, disableTransmissions, at, starting);
        }

        /** A known-good starting cell the search may improve on, without pinning it. */
        public Spec startingAt(Cell at) {
            return new Spec(id, block, needs, disableTransmissions, pinned, at);
        }

        public Spec disabling(List<String> transmissions) {
            return new Spec(id, block, needs, transmissions, pinned, starting);
        }
    }

    /** A power source to place: its block/state, position chosen by the search. */
    public record SourceSpec(String item, String state) {}

    /**
     * A placed group: the routed layout, its score, how many conduit cells are new, how many
     * standing pipeline cells it reuses, its footprint, and the naive row's new-conduit
     * count for comparison.
     */
    public record Result(Layout layout, int score, int newConduitCells, int reusedCells,
                         int footprint, int naiveConduitCells) {}

    /** Candidate machine cells: a 2-spaced grid, the spacing endpoints need to stay clear. */
    private static final List<Cell> CANDIDATES = candidates();

    private static List<Cell> candidates() {
        List<Cell> out = new ArrayList<>();
        for (int z = -4; z <= 12; z += 2)
            for (int x = -6; x <= 18; x += 2) out.add(new Cell(x, 0, z));
        return List.copyOf(out);
    }

    public static Result place(List<Spec> specs, List<Link> links, List<SourceSpec> sources) {
        return place(specs, links, sources, List.of());
    }

    private static final Map<String, Result> CACHE = new java.util.concurrent.ConcurrentHashMap<>();

    public static Result place(List<Spec> specs, List<Link> links, List<SourceSpec> sources,
                               List<ExistingPipeline> existing) {
        String key = specs + "|" + links + "|" + sources + "|" + existing;
        Result cached = CACHE.get(key);
        if (cached != null) return cached;
        Result result = search(specs, links, sources, existing);
        CACHE.put(key, result);
        return result;
    }

    private static Result search(List<Spec> specs, List<Link> links, List<SourceSpec> sources,
                                 List<ExistingPipeline> existing) {
        int nodes = specs.size() + sources.size();
        // Candidates also seed from standing pipelines: a machine cell whose assigned
        // endpoint is a standing conduit cell, so joining it is one move away in search.
        List<Cell> candidates = new ArrayList<>(CANDIDATES);
        for (ExistingPipeline pipeline : existing)
            for (Cell cell : pipeline.cells())
                for (Side side : Side.values()) {
                    Cell machineCell = new Cell(cell.x() - side.dx, 0, cell.z() - side.dz);
                    if (!candidates.contains(machineCell)) candidates.add(machineCell);
                }
        List<List<Cell>> starts = new ArrayList<>();
        starts.add(naiveRow(specs, sources));
        starts.add(compact(specs, sources));
        if (specs.stream().allMatch(spec -> spec.starting() != null || spec.pinned() != null)) {
            List<Cell> declared = new ArrayList<>();
            for (Spec spec : specs) declared.add(spec.pinned() != null ? spec.pinned() : spec.starting());
            for (int i = 0; i < sources.size(); i++) declared.add(new Cell(3 + 4 * i, 0, 2));
            starts.add(declared);
        }
        Result best = null;
        int naiveConduits = -1;
        for (int s = 0; s < starts.size(); s++) {
            List<Cell> cells = new ArrayList<>(starts.get(s));
            Result current = evaluate(specs, links, sources, existing, cells, 200);
            if (s == 0 && current != null) naiveConduits = current.newConduitCells();
            if (current == null) continue;
            boolean improved = true;
            while (improved) {
                improved = false;
                for (int i = 0; i < nodes; i++) {
                    if (i < specs.size() && specs.get(i).pinned() != null) continue;
                    for (Cell candidate : candidates) {
                        if (cells.contains(candidate)) continue;
                        // Nearby moves only: placement runs inside a server tick when the
                        // order is parsed, so search must stay well under a tick budget.
                        Cell currentCell = cells.get(i);
                        boolean seeded = !CANDIDATES.contains(candidate);
                        if (!seeded && Math.abs(candidate.x() - currentCell.x())
                                + Math.abs(candidate.z() - currentCell.z()) > 4) continue;
                        List<Cell> trial = new ArrayList<>(cells);
                        trial.set(i, candidate);
                        Result scored = evaluate(specs, links, sources, existing, trial);
                        if (scored != null && scored.score() < current.score()) {
                            cells = trial;
                            current = scored;
                            improved = true;
                        }
                    }
                }
            }
            if (best == null || current.score() < best.score()) best = current;
        }
        if (best == null) throw new IllegalStateException("no placement routes this machine group");
        return new Result(best.layout(), best.score(), best.newConduitCells(), best.reusedCells(),
                best.footprint(), naiveConduits);
    }

    private static List<Cell> naiveRow(List<Spec> specs, List<SourceSpec> sources) {
        List<Cell> out = new ArrayList<>();
        for (int i = 0; i < specs.size(); i++)
            out.add(specs.get(i).pinned() != null ? specs.get(i).pinned() : new Cell(2 + 4 * i, 0, 0));
        for (int i = 0; i < sources.size(); i++) out.add(new Cell(3 + 3 * i, 0, 2));
        return out;
    }

    private static List<Cell> snake(List<Spec> specs, List<SourceSpec> sources) {
        List<Cell> out = new ArrayList<>();
        int placed = 0;
        for (Spec spec : specs) {
            if (spec.pinned() != null) { out.add(spec.pinned()); continue; }
            int row = placed / 4, col = placed % 4;
            if (row % 2 == 1) col = 3 - col;
            out.add(new Cell(6 + 4 * col, 0, 4 * row));
            placed++;
        }
        for (int i = 0; i < sources.size(); i++) out.add(new Cell(3 + 3 * i, 0, 2));
        return out;
    }

    private static List<Cell> compact(List<Spec> specs, List<SourceSpec> sources) {
        List<Cell> out = new ArrayList<>();
        int placed = 0;
        for (Spec spec : specs) {
            if (spec.pinned() != null) { out.add(spec.pinned()); continue; }
            out.add(new Cell(6 + 4 * (placed % 3), 0, 4 * (placed / 3)));
            placed++;
        }
        for (int i = 0; i < sources.size(); i++) out.add(new Cell(3 + 3 * i, 0, 2));
        return out;
    }

    private static Result evaluate(List<Spec> specs, List<Link> links, List<SourceSpec> sources,
                                   List<ExistingPipeline> existing, List<Cell> cells) {
        return evaluate(specs, links, sources, existing, cells, 12);
    }

    private static Result evaluate(List<Spec> specs, List<Link> links, List<SourceSpec> sources,
                                   List<ExistingPipeline> existing, List<Cell> cells, int routeAttempts) {
        if (new HashSet<>(cells).size() != cells.size()) return null;
        List<Machine> machines = new ArrayList<>();
        for (int i = 0; i < specs.size(); i++) {
            Spec spec = specs.get(i);
            machines.add(new Machine(spec.id(), spec.block(), cells.get(i), spec.needs(),
                    spec.disableTransmissions()));
        }
        List<Source> placedSources = new ArrayList<>();
        for (int i = 0; i < sources.size(); i++)
            placedSources.add(new Source(cells.get(specs.size() + i), sources.get(i).item(), sources.get(i).state()));
        Layout layout;
        try {
            layout = MachineConnections.generate(machines, links, placedSources, existing, routeAttempts);
        } catch (IllegalStateException e) {
            return null;
        }
        Set<Cell> existingCells = new HashSet<>();
        for (ExistingPipeline e : existing) existingCells.addAll(e.cells());
        int newConduits = 0, elevatedPenalty = 0;
        Set<Cell> occupied = new HashSet<>();
        for (Goal.Placement p : layout.placements()) {
            Cell cell = new Cell(p.x(), p.y(), p.z());
            occupied.add(cell);
            boolean conduit = p.item().contains("cable") || p.item().contains("pipe") || p.item().contains("tube");
            if (conduit && !existingCells.contains(cell)) newConduits++;
            // A conduit directly over a machine top connects where no side was assigned;
            // other elevated runs are merely untidy.
            if (conduit && cell.y() > 0) {
                boolean overMachine = machines.stream().anyMatch(m ->
                        m.at().x() == cell.x() && m.at().z() == cell.z());
                elevatedPenalty += overMachine ? 200 : 10;
            }
        }
        Set<Cell> reusable = new HashSet<>();
        for (ExistingPipeline e : existing)
            if (e.conduit().equals(Kind.POWER.conduit)
                    || links.stream().anyMatch(l -> e.network().equals(l.network())))
                reusable.addAll(e.cells());
        int reused = 0;
        for (Network network : layout.conduitNetworks())
            for (Cell cell : network.cells()) if (reusable.contains(cell)) reused++;
        int minX = Integer.MAX_VALUE, maxX = Integer.MIN_VALUE, minZ = Integer.MAX_VALUE, maxZ = Integer.MIN_VALUE;
        for (Cell cell : occupied) {
            minX = Math.min(minX, cell.x()); maxX = Math.max(maxX, cell.x());
            minZ = Math.min(minZ, cell.z()); maxZ = Math.max(maxZ, cell.z());
        }
        int footprint = (maxX - minX + 1) * (maxZ - minZ + 1);
        // Access: the cell in front of a machine (north, where the companion stands to feed
        // it) should be clear; expansion: a machine walled in by conduits on every side
        // leaves nowhere to grow the group.
        int accessPenalty = 0, expansionPenalty = 0;
        for (Machine machine : machines) {
            if (occupied.contains(machine.at().plus(Side.NORTH))) accessPenalty += 10;
            int walled = 0;
            for (Side side : List.of(Side.NORTH, Side.EAST, Side.SOUTH, Side.WEST))
                if (occupied.contains(machine.at().plus(side))) walled++;
            if (walled == 4) expansionPenalty += 10;
        }
        int score = newConduits * 10 + footprint + accessPenalty + expansionPenalty + elevatedPenalty - reused * 2;
        return new Result(layout, score, newConduits, reused, footprint, -1);
    }
}
