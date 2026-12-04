package dev.playertwo.mc;

import java.util.Optional;
import net.minecraft.world.level.block.entity.BlockEntity;

/**
 * Polymorph lets the same inputs make different things, with the choice kept on the station: tell it which recipe was
 * planned, or the station makes whatever was chosen last. Reached by reflection, as the mod is optional.
 */
final class PolymorphSupport {
    static void choose(BlockEntity station, String recipeId) {
        if (station == null || !Platform.modLoaded("polymorph") || station.getLevel() == null || station.getLevel().getServer() == null) return;
        Object recipe = station.getLevel().getServer().getRecipeManager().byKey(Compat.id(recipeId)).map(r -> (Object) r).orElse(null);
        if (recipe == null) return;
        try {
            Class<?> api = Class.forName("com.illusivesoulworks.polymorph.api.PolymorphApi");
            Object data;
            try { // 1.21: getInstance().getBlockEntityRecipeData(be)
                data = call(api.getMethod("getInstance").invoke(null), "getBlockEntityRecipeData", station);
            } catch (NoSuchMethodException older) { // 1.20: common().getRecipeData(be)
                data = call(api.getMethod("common").invoke(null), "getRecipeData", station);
            }
            if (data instanceof Optional<?> o) data = o.orElse(null);
            if (data == null) return; // not a station it knows
            call(data, "selectRecipe", recipe);
            station.setChanged();
        } catch (ReflectiveOperationException | RuntimeException e) {
            KnowledgeLoader.LOG.warn("Couldn't choose {} through Polymorph: {}", recipeId, e.toString());
        }
    }

    private static Object call(Object on, String name, Object argument) throws ReflectiveOperationException {
        for (var m : on.getClass().getMethods()) {
            if (!m.getName().equals(name) || m.getParameterCount() != 1 || !m.getParameterTypes()[0].isInstance(argument)) continue;
            m.setAccessible(true);
            return m.invoke(on, argument);
        }
        throw new NoSuchMethodException(name);
    }
}
