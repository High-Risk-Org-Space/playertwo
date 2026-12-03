package dev.playertwo.core;

import static org.junit.jupiter.api.Assertions.*;

import dev.playertwo.core.brain.CommandParser;
import dev.playertwo.core.brain.Goal;
import dev.playertwo.core.llm.BundledModel;
import java.util.*;
import org.junit.jupiter.api.Test;

/** Lines written apart from the training templates: how often the shipped model gets them right. */
class BundledModelTest {
    static final CommandParser ITEMS = new CommandParser(List.of("minecraft:oak_log", "minecraft:cobblestone", "minecraft:iron_ingot", "minecraft:torch",
            "minecraft:bread", "minecraft:glass", "minecraft:arrow", "minecraft:ender_pearl", "minecraft:diamond", "minecraft:oak_planks", "create:andesite_alloy"));

    static final String[][] HELD_OUT = {
            {"obtain", "could you whip up a few torches for us"}, {"obtain", "we are going to want 20 glass"}, {"obtain", "scrounge up some cobble would ya"},
            {"obtain", "i could really use 8 arrows right about now"}, {"obtain", "be a pal and craft 4 andesite alloy"}, {"obtain", "go mining for 12 diamonds"},
            {"bring", "could you hand over a couple of bread"}, {"bring", "pass 5 torches my way"},
            {"follow", "come along with me now"}, {"follow", "hey stick close to me"}, {"follow", "lets move out, with me"},
            {"stay", "just wait right there for a moment"}, {"stay", "stop moving please"}, {"stay", "stay where you are"},
            {"farm", "the crops are ripe, go harvest them"}, {"unload", "go empty your bags into storage"}, {"refuel", "the generator ran dry, add some fuel"},
            {"flatten", "make the ground here nice and level"}, {"duty", "alright back to your duties"}, {"scan", "go check what the chests hold"},
            {"guard", "keep watch around the base"}, {"trees", "could you cut those trees down"}, {"fish", "why not catch us a few fish"},
            {"collect", "pick up all that stuff on the ground"}, {"shear", "those sheep could use a trim"}, {"milk", "go milk those cows for us"},
            {"breed", "breed some more chickens"}, {"torch", "light this place up with torches"}, {"extinguish", "quick put that fire out"},
            {"none", "wow that sunset is gorgeous"}, {"none", "i just got back from the nether"}, {"none", "my internet is so bad today"},
            {"none", "do you think the dragon is hard"}, {"none", "haha that was funny"}, {"none", "who built that tower"}};

    @Test
    void readsPhrasingsItWasNotTrainedOn() {
        BundledModel model = BundledModel.load(ITEMS).orElseThrow();
        int right = 0, acted = 0, chatter = 0;
        List<String> wrong = new ArrayList<>();
        for (String[] c : HELD_OUT) {
            var g = model.guess(c[1]);
            boolean ok = c[0].equals("none") ? model.goals(c[1]).isEmpty() : g.label().equals(c[0]);
            if (ok) right++; else wrong.add(c[1] + " -> " + g.label() + " " + Math.round(g.probability() * 100));
            if (c[0].equals("none")) { chatter++; if (!model.goals(c[1]).isEmpty()) acted++; }
        }
        System.out.println("HELDOUT " + right + "/" + HELD_OUT.length + " chatter acted on " + acted + "/" + chatter + " wrong: " + wrong);
        assertTrue(right >= HELD_OUT.length * 0.8, right + "/" + HELD_OUT.length + " " + wrong);
        assertTrue(acted <= 1, wrong.toString());
        assertEquals(List.of(new Goal.Obtain("minecraft:torch", 5), new Goal.Deliver("minecraft:torch", 5, "owner")), model.goals("pass 5 torches my way"));
    }
}
