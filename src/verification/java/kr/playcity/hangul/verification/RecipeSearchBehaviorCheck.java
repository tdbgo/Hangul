package kr.playcity.hangul.verification;

import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.recipebook.RecipeBookComponent;
import net.minecraft.client.searchtree.SearchTree;
import net.minecraft.network.chat.Component;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Exercises the installed search hooks without constructing a world or native input context. */
final class RecipeSearchBehaviorCheck {
	static void run() throws Exception {
		Class<?> unsafeType = Class.forName("sun.misc.Unsafe");
		var instance = unsafeType.getDeclaredField("theUnsafe");
		instance.setAccessible(true);
		Object book = unsafeType.getMethod("allocateInstance", Class.class).invoke(instance.get(null), TestBook.class);
		EditBox box = new EditBox(new WidgetBehaviorCheck.CountingFont(), 120, 20, Component.empty());
		WidgetBehaviorCheck.setField(box, "focused", true);
		WidgetBehaviorCheck.setField(book, "searchBox", box);
		WidgetBehaviorCheck.setField(book, "hangul$rawSearch", "");
		WidgetBehaviorCheck.setField(book, "hangul$lastRawSearch", "");
		Method read = hook("hangul$searchVisualPreedit");
		Method compare = hook("hangul$compareOriginalKeys");
		Method search = hook("hangul$searchOriginalKeys");
		boolean modern = Arrays.stream(RecipeBookComponent.class.getDeclaredMethods())
			.anyMatch(method -> method.getName().equals("checkSearchStringUpdate") && method.getParameterCount() == 1);
		Method argument = modern ? hook("hangul$useVisualQuery") : null;
		SearchTree<String> tree = SearchTree.plainText(List.of("까", "가", "다이아몬드"), Stream::of);
		int[] writes = {0};
		box.setResponder(value -> writes[0]++);
		box.setValue("앞뒤");
		box.moveCursorTo(1, false);
		box.moveCursorTo(2, true);
		writes[0] = 0;
		for (String composition : List.of("ㄱ", "가", "각", "가", "漢")) {
			box.preeditUpdated(WidgetBehaviorCheck.preedit(composition, 1));
			String visual = (String) read.invoke(book, box);
			check(visual.equals("앞" + composition), "recipe selection uses live composition " + composition);
			if (modern) check(argument.invoke(book, box.getValue()).equals(visual), "responder argument uses visual query");
			check(box.getValue().equals("앞뒤") && writes[0] == 0, "recipe preedit never commits or invokes a responder");
		}
		box.preeditUpdated(null);
		check(read.invoke(book, box).equals("앞뒤"), "recipe cancellation restores query");
		box.preeditUpdated(WidgetBehaviorCheck.preedit("한", 1));
		box.charTyped(new net.minecraft.client.input.CharacterEvent('한'));
		check(box.getValue().equals("앞한") && writes[0] == 1, "recipe conversion commits selection once");
		for (String raw : List.of("Rk", "rk", "ㄷㅇㅇㅁㄷ")) {
			box.setValue(raw);
			read.invoke(book, box);
			String lower = raw.toLowerCase(Locale.ROOT);
			check(!(boolean) compare.invoke(book, lower, lower), "raw case change invalidates equal lowercase key");
			check((boolean) compare.invoke(book, lower, lower), "duplicate recipe query is unchanged");
			String expected = raw.equals("Rk") ? "까" : raw.equals("rk") ? "가" : "다이아몬드";
			check(search.invoke(book, tree, lower).equals(List.of(expected)), "installed recipe search preserves raw key " + raw);
		}
		box.setValue("가");
		read.invoke(book, box);
		compare.invoke(book, "가", "가");
		WidgetBehaviorCheck.setField(book, "lastSearch", "가");
		// The unchanged-query branch reaches no world-dependent collection refresh.
		// It still executes the real preedit hook and its runtime-specific private method call.
		Method refresh = hook(modern ? "hangul$refreshModernPreedit" : "hangul$refreshDuringPreedit");
		refresh.invoke(book, null, new CallbackInfoReturnable<Boolean>("preeditUpdated", false, true));
		refresh.invoke(book, null, new CallbackInfoReturnable<Boolean>("preeditUpdated", false, false));
		check(box.getValue().equals("가"), "recipe refresh preserves committed input");
		System.out.println("RECIPE_SEARCH_OK backend=" + (modern ? "responder" : "legacy")
			+ " preedit, selection, cancellation, single commit, shifted keys, choseong, and duplicate-query reuse");
	}

	private static Method hook(String name) {
		Method method = Arrays.stream(RecipeBookComponent.class.getDeclaredMethods())
			.filter(item -> item.getName().contains(name)).findFirst().orElseThrow();
		method.setAccessible(true);
		return method;
	}

	private static void check(boolean condition, String label) {
		if (!condition) throw new AssertionError(label);
	}

	// Avoid the real crafting-book class's static ItemStacks before component binding.
	private static final class TestBook extends RecipeBookComponent<net.minecraft.world.inventory.CraftingMenu> {
		private TestBook() { super(null, List.of()); }
		@Override protected net.minecraft.client.gui.components.WidgetSprites getFilterButtonTextures() { return null; }
		@Override protected boolean isCraftingSlot(net.minecraft.world.inventory.Slot slot) { return false; }
		@Override protected void selectMatchingRecipes(net.minecraft.client.gui.screens.recipebook.RecipeCollection collection,
			net.minecraft.world.entity.player.StackedItemContents contents) {}
		@Override protected Component getRecipeFilterName() { return Component.empty(); }
		@Override protected void fillGhostRecipe(net.minecraft.client.gui.screens.recipebook.GhostSlots slots,
			net.minecraft.world.item.crafting.display.RecipeDisplay display, net.minecraft.util.context.ContextMap context) {}
	}
}
