package kr.playcity.hangul.verification;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Stream;
import net.minecraft.client.StringSplitter;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.MultiLineEditBox;
import net.minecraft.client.searchtree.SearchTree;
import net.minecraft.client.input.PreeditEvent;
import net.minecraft.client.input.CharacterEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.FormattedText;

/** Exercises transformed widgets with deterministic font metrics, without a native window. */
final class WidgetBehaviorCheck {
	static void run() throws Exception {
		CountingFont font = new CountingFont();
		checkSearchTree();
		checkSingleLine(font);
		checkGraphemeEditing(font);
		checkInputLifecycle(font);
		checkInputEligibility(font);
		checkMultiline(font);
		SignBehaviorCheck.run(font);
		System.out.println("WIDGET_BEHAVIOR_OK search, input lifecycle, render restoration, multiline layout reuse, and sign input");
	}

	private static void checkSearchTree() throws Exception {
		SearchTree<String> tree = SearchTree.plainText(List.of("까", "가", "컈", "캐", "다이아몬드"), Stream::of);
		check(tree.search("ㄷㅇㅇㅁㄷ").equals(List.of("다이아몬드")), "transformed choseong index");
		Class<?> search = Class.forName("kr.playcity.hangul.KoreanSearch");
		Method method = search.getMethod("search", java.util.function.Function.class, String.class);
		Object result = method.invoke(null, (java.util.function.Function<String, List<String>>) tree::search, "Rk");
		check(result.equals(List.of("까")), "real search tree preserves shifted query");
	}

	private static void checkSingleLine(final CountingFont font) throws Exception {
		EditBox box = new EditBox(font, 120, 20, Component.empty());
		setField(box, "focused", true);
		box.setValue("abcd");
		box.moveCursorTo(1, false);
		box.moveCursorTo(3, true);
		box.preeditUpdated(preedit("한", 1));
		Method wrapper = wrapper(EditBox.class);
		int cursor = box.getCursorPosition();
		Object selection = field(box, "highlightPos");
		RuntimeException sentinel = new RuntimeException("intentional render interruption");
		Operation<Void> interrupted = args -> {
			check(box.getValue().equals("a한d"), "single-line inline selection");
			throw sentinel;
		};
		invokeInterrupted(wrapper, box, interrupted, sentinel);
		check(box.getValue().equals("abcd") && box.getCursorPosition() == cursor
			&& field(box, "highlightPos").equals(selection), "single-line restoration after render exception");
		box.preeditUpdated(null);
	}

	private static void checkGraphemeEditing(final CountingFont font) {
		EditBox box = new EditBox(font, 120, 20, Component.empty());
		for (String grapheme : List.of("\u1112\u1161\u11ab", "e\u0301", "\uD83D\uDC69\u200D\uD83D\uDCBB")) {
			int after = 1 + grapheme.length();
			String value = "A" + grapheme + "Z";
			box.setValue(value);
			box.moveCursorTo(after, false);
			box.moveCursor(-1, false);
			check(box.getCursorPosition() == 1, "move left across one grapheme");
			box.moveCursor(1, true);
			check(box.getCursorPosition() == after && box.getHighlighted().equals(grapheme), "select one grapheme");
			box.deleteChars(-1);
			check(box.getValue().equals("AZ"), "replace highlighted grapheme");
			for (int direction : List.of(-1, 1)) {
				box.setValue(value);
				box.moveCursorTo(direction < 0 ? after : 1, false);
				box.deleteChars(direction);
				check(box.getValue().equals("AZ") && box.getCursorPosition() == 1, "delete one grapheme");
				box.setValue(value);
				box.moveCursorTo(2, false);
				box.deleteChars(direction);
				check(box.getValue().equals("AZ") && box.getCursorPosition() == 1, "delete grapheme from inside it");
			}
		}
		box.setValue("abc");
		box.moveCursorTo(2, false);
		box.deleteChars(-1);
		check(box.getValue().equals("ac"), "ordinary Backspace still deletes one letter");
		System.out.println("GRAPHEME_EDITING_OK decomposed Hangul, accents, emoji, selection, and ASCII");
	}

	private static void checkMultiline(final CountingFont font) throws Exception {
		MultiLineEditBox box = MultiLineEditBox.builder().build(font, 120, 80, Component.empty());
		String value = "첫째 줄\n둘째 줄\n".repeat(30);
		box.setValue(value);
		Object textField = field(box, "textField");
		setField(textField, "cursor", 2);
		setField(textField, "selectCursor", 5);
		box.preeditUpdated(preedit("한글", 1));
		Object originalLines = field(textField, "displayLines");
		Method wrapper = wrapper(MultiLineEditBox.class);
		Operation<Void> render = args -> {
			check(!box.getValue().equals(value), "multiline visual installed");
			return null;
		};
		invoke(wrapper, box, render);
		int measured = font.measured;
		Object cachedLines = layoutLines(box);
		for (int frame = 0; frame < 500; frame++) {
			invoke(wrapper, box, render);
		}
		check(font.measured == measured && layoutLines(box) == cachedLines, "unchanged frames do not reflow");
		check(field(textField, "displayLines") == originalLines, "original line-list identity restored");
		check(box.getValue().equals(value) && field(textField, "cursor").equals(2)
			&& field(textField, "selectCursor").equals(5), "multiline input untouched");
		box.preeditUpdated(preedit("한글", 2));
		measured = font.measured;
		invoke(wrapper, box, render);
		check(font.measured == measured && layoutLines(box) == cachedLines, "caret-only update reuses wrapping");
		Class.forName("kr.playcity.hangul.FontLayoutRevision").getMethod("invalidate").invoke(null);
		invoke(wrapper, box, render);
		check(font.measured > measured && layoutLines(box) != cachedLines, "font reload rebuilds wrapping");
		RuntimeException sentinel = new RuntimeException("intentional render interruption");
		invokeInterrupted(wrapper, box, args -> { throw sentinel; }, sentinel);
		check(box.getValue().equals(value) && field(textField, "displayLines") == originalLines,
			"multiline restoration after render exception");
		box.preeditUpdated(null);
		check(layoutLines(box) == null, "cancellation releases cached text layout");
	}

	private static void checkInputLifecycle(final CountingFont font) throws Exception {
		EditBox box = new EditBox(font, 120, 20, Component.empty());
		setField(box, "focused", true);
		box.setValue("앞뒤");
		box.moveCursorTo(1, false);
		Method visual = box.getClass().getMethod("hangul$getVisualValue");
		for (String composition : List.of("ㄱ", "가", "각", "가", "漢")) {
			box.preeditUpdated(preedit(composition, 1));
			check(visual.invoke(box).equals("앞" + composition + "뒤"), "immediate middle preedit " + composition);
			check(box.getValue().equals("앞뒤"), "preedit does not commit text");
		}
		box.preeditUpdated(null);
		check(visual.invoke(box).equals("앞뒤"), "conversion cancellation restores body");
		box.moveCursorTo(0, false);
		box.moveCursorTo(2, true);
		box.preeditUpdated(preedit("한", 1));
		check(visual.invoke(box).equals("한"), "preedit replaces selection visually");
		box.charTyped(new CharacterEvent('한'));
		box.preeditUpdated(null);
		check(box.getValue().equals("한") && visual.invoke(box).equals("한"), "character commits selection exactly once");
		box.preeditUpdated(preedit("글", 1));
		// Exercise the installed focus-loss hook without Minecraft's native focus callback.
		Method focus = Arrays.stream(EditBox.class.getDeclaredMethods())
			.filter(method -> method.getName().contains("hangul$onFocusChanged")).findFirst().orElseThrow();
		focus.setAccessible(true);
		focus.invoke(box, false, new org.spongepowered.asm.mixin.injection.callback.CallbackInfo("setFocused", false));
		setField(box, "focused", false);
		check(visual.invoke(box).equals("한"), "focus loss clears preedit");
		setField(box, "focused", true);
		box.preeditUpdated(preedit("ㄱ", 1));
		box.setValue("replacement");
		check(visual.invoke(box).equals("replacement"), "external value replacement clears preedit");
		box.setMaxLength(1);
		box.setValue("가");
		box.moveCursorTo(1, false);
		box.preeditUpdated(preedit("나", 1));
		box.charTyped(new CharacterEvent('나'));
		check(box.getValue().equals("가") && visual.invoke(box).equals("가"), "length rejection does not leave a ghost preedit");
	}

	private static void checkInputEligibility(final CountingFont font) throws Exception {
		EditBox box = new EditBox(font, 120, 20, Component.empty());
		box.setValue("body");
		Method accepts = Class.forName("kr.playcity.hangul.EditBoxInputCompat").getMethod("acceptsText", EditBox.class);
		Method visual = box.getClass().getMethod("hangul$getVisualValue");
		for (String state : List.of("focused", "active", "editable", "visible")) {
			setField(box, "focused", true); setField(box, "active", true);
			setField(box, "isEditable", true); setField(box, "visible", true);
			setField(box, state.equals("editable") ? "isEditable" : state, false);
			check(!(boolean) accepts.invoke(null, box), "inactive input state " + state);
			box.preeditUpdated(preedit("한", 1));
			check(visual.invoke(box).equals("body"), "inactive input rejects delayed composition " + state);
		}
		setField(box, "focused", true); setField(box, "visible", true);
		check((boolean) accepts.invoke(null, box), "focused editor accepts text");
		if (Arrays.stream(EditBox.class.getDeclaredFields()).noneMatch(field -> field.getName().equals("canChangeValue"))) return;
		box.preeditUpdated(preedit("한", 1));
		Method editMode = Arrays.stream(EditBox.class.getDeclaredMethods())
			.filter(method -> method.getName().contains("hangul$onEditModeChanged")).findFirst().orElseThrow();
		editMode.setAccessible(true);
		editMode.invoke(box, false, new org.spongepowered.asm.mixin.injection.callback.CallbackInfo("setCanChangeValue", false));
		setField(box, "canChangeValue", false);
		check(!(boolean) accepts.invoke(null, box) && visual.invoke(box).equals("body"), "arrow focus clears composition without editing");
		box.preeditUpdated(preedit("가", 1));
		check(visual.invoke(box).equals("body"), "highlight-only input does not accept preedit");
		setField(box, "canChangeValue", true);
		check((boolean) accepts.invoke(null, box), "Enter/Space editing state accepts text");
		box.preeditUpdated(preedit("가", 1));
		check(visual.invoke(box).equals("body가"), "editing resumes with fresh composition");
		System.out.println("EDIT_FOCUS_OK highlighted, editing, inactive, delayed preedit, and cleanup states");
	}

	private static Object layoutLines(final MultiLineEditBox box) throws Exception {
		return field(field(box, "hangul$layoutCache"), "layout");
	}

	static PreeditEvent preedit(final String text, final int caret) {
		return new PreeditEvent(text, caret, List.of(text), 0);
	}

	static Method wrapper(final Class<?> type) {
		boolean compact = Arrays.stream(type.getDeclaredMethods()).anyMatch(method ->
			(method.getName().equals("extractWidgetRenderState") || method.getName().equals("extractContents"))
				&& method.getParameterCount() == 1);
		Method method = Arrays.stream(type.getDeclaredMethods())
			.filter(m -> m.getName().contains(compact ? "hangul$renderInlinePreeditCompact" : "hangul$renderInlinePreedit")
				&& m.getParameterCount() == (compact ? 2 : 5))
			.findFirst().orElseThrow();
		method.setAccessible(true);
		return method;
	}

	static void invoke(final Method wrapper, final Object widget, final Operation<Void> original) throws Exception {
		Operation<Void> checked = args -> {
			if (args.length != wrapper.getParameterCount() - 1) throw new AssertionError("Incorrect render argument count");
			return original.call(args);
		};
		if (wrapper.getParameterCount() == 2) wrapper.invoke(widget, null, checked);
		else wrapper.invoke(widget, null, 0, 0, 0.0f, checked);
	}

	private static void invokeInterrupted(final Method wrapper, final Object widget,
		final Operation<Void> original, final RuntimeException sentinel) throws Exception {
		try {
			invoke(wrapper, widget, original);
			throw new AssertionError("Expected render interruption");
		} catch (InvocationTargetException failure) {
			if (failure.getCause() != sentinel) {
				throw failure;
			}
		}
	}

	private static Object field(final Object owner, final String name) throws Exception {
		Field field = owner.getClass().getDeclaredField(name);
		field.setAccessible(true);
		return field.get(owner);
	}

	static void setField(final Object owner, final String name, final Object value) throws Exception {
		for (Class<?> type = owner.getClass(); type != null; type = type.getSuperclass()) {
			try {
				Field field = type.getDeclaredField(name);
				field.setAccessible(true);
				field.set(owner, value);
				return;
			} catch (NoSuchFieldException absent) {
				// Continue through widget base classes.
			}
		}
		throw new NoSuchFieldException(name);
	}

	private static void check(final boolean condition, final String label) {
		if (!condition) throw new AssertionError(label);
	}

	static final class CountingFont extends Font {
		private int measured;
		private final StringSplitter testSplitter = new StringSplitter((codePoint, style) -> {
			measured++;
			return 6;
		});

		CountingFont() {
			super(null);
		}

		@Override
		public StringSplitter getSplitter() {
			return testSplitter;
		}

		@Override
		public int width(final String value) {
			return value.length() * 6;
		}

		@Override
		public int width(final FormattedText value) {
			return (int) testSplitter.stringWidth(value);
		}

		@Override
		public String plainSubstrByWidth(final String value, final int width) {
			return value.substring(0, Math.min(value.length(), Math.max(0, width / 6)));
		}

		@Override
		public String plainSubstrByWidth(final String value, final int width, final boolean fromEnd) {
			int count = Math.min(value.length(), Math.max(0, width / 6));
			return fromEnd ? value.substring(value.length() - count) : value.substring(0, count);
		}
	}
}
