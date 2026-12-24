package dev.playertwo.core.event;

import dev.playertwo.core.report.EventRing;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * The tick queue between fact sources and State (docs/event-overlay-spec.md).
 * Facts are published as owners notice them and drained once per tick in a
 * fixed order — priority class (survival &gt; order &gt; goal &gt; idle), then
 * first-seen tick, then arrival sequence — so the same facts always produce
 * the same decisions. The same fact repeated before it drains coalesces into
 * one entry with a repeat count: a repeated fact is a state, not a new
 * decision, so it cannot loop the brain. Every fact and decision is written
 * to the EventRing bus log. Subscribers observe facts as they are published;
 * they never decide (Instinct is the survival subscriber).
 */
public final class EventQueue {
    private final EventRing bus;
    private final Map<String, FactEvent> pending = new LinkedHashMap<>();
    private final Map<String, Long> sequence = new LinkedHashMap<>();
    private final List<Consumer<FactEvent>> subscribers = new ArrayList<>();
    private long nextSequence;

    public EventQueue(EventRing bus) { this.bus = bus; }

    /** Observe every published fact (before coalescing). Observation only. */
    public void subscribe(Consumer<FactEvent> subscriber) { subscribers.add(subscriber); }

    public void publish(FactEvent fact) {
        for (Consumer<FactEvent> s : subscribers) s.accept(fact);
        FactEvent held = pending.get(fact.key());
        if (held == null) {
            pending.put(fact.key(), fact);
            sequence.put(fact.key(), nextSequence++);
            log(fact, "fact", fact.detail());
        } else {
            pending.put(fact.key(), held.repeated(fact));
        }
    }

    /** This tick's facts in drain order; the queue is empty afterwards. */
    public List<FactEvent> drain() {
        List<FactEvent> out = new ArrayList<>(pending.values());
        out.sort(Comparator
                .comparingInt((FactEvent f) -> f.kind().priority().ordinal())
                .thenComparingLong(FactEvent::tick)
                .thenComparingLong(f -> sequence.getOrDefault(f.key(), Long.MAX_VALUE)));
        pending.clear();
        sequence.clear();
        return out;
    }

    public int pending() { return pending.size(); }

    /** Record State's classification of a drained fact on the bus log. */
    public void decided(FactEvent fact, StateDecider.Decision decision) {
        log(fact, "decision:" + decision.handling(),
                decision.intent() + (decision.reason().isEmpty() ? "" : " -- " + decision.reason()));
    }

    private void log(FactEvent fact, String action, String reason) {
        if (bus == null) return;
        bus.add(new EventRing.Event(fact.tick(), "events/" + fact.kind().source(),
                fact.kind().name(), action, fact.subject(), -1, -1,
                fact.kind().priority().name(), "",
                (fact.repeats() > 1 ? "x" + fact.repeats() + " " : "") + reason));
    }
}
