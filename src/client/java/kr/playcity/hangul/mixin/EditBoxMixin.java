package kr.playcity.hangul.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import kr.playcity.hangul.GraphemeCursor;
import kr.playcity.hangul.HangulController;
import kr.playcity.hangul.EditBoxInputCompat;
import kr.playcity.hangul.InlinePreedit;
import kr.playcity.hangul.NativeImeSupport;
import kr.playcity.hangul.PreeditValueProvider;
import kr.playcity.hangul.PreeditCache;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.input.CharacterEvent;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.PreeditEvent;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Group;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Adds inline OS IME preedit rendering and an emergency physical-key fallback. */
@Mixin(EditBox.class)
public abstract class EditBoxMixin implements PreeditValueProvider {
	@Shadow @Final private Font font;
	@Shadow private String value;
	@Shadow private int displayPos;
	@Shadow private int cursorPos;
	@Shadow private int highlightPos;
	@Shadow private int textX;
	@Shadow private int textY;

	@Unique private PreeditEvent hangul$preedit;
	@Unique private int hangul$preeditStart;
	@Unique private int hangul$preeditEnd;
	@Unique private final PreeditCache hangul$visualCache = new PreeditCache();
	@Unique private final GraphemeCursor hangul$boundaries = new GraphemeCursor();
	@Unique private int hangul$renderCompositionStart;
	@Unique private int hangul$renderCompositionEnd;

	@Inject(method = "getCursorPos(I)I", at = @At("HEAD"), cancellable = true)
	private void hangul$graphemeOffset(final int amount, final CallbackInfoReturnable<Integer> callback) {
		callback.setReturnValue(hangul$boundaries.offset(value, cursorPos, amount));
	}

	@Inject(method = "deleteChars(I)V", at = @At("HEAD"))
	private void hangul$includePartialGrapheme(final int amount, final CallbackInfo callback) {
		// A mouse click or a commit can leave the caret inside a grapheme.
		if (amount != 0 && cursorPos == highlightPos && !hangul$boundaries.isBoundary(value, cursorPos)) {
			cursorPos = hangul$boundaries.offset(value, cursorPos, amount < 0 ? 1 : -1);
			highlightPos = cursorPos;
		}
	}

	@Inject(method = "keyPressed", at = @At("HEAD"), cancellable = true)
	private void hangul$onKeyPress(final KeyEvent event, final CallbackInfoReturnable<Boolean> callback) {
		if (HangulController.onEditBoxKeyPress((EditBox) (Object) this, event)) {
			callback.setReturnValue(true);
		}
	}

	@Inject(method = "charTyped", at = @At("HEAD"), cancellable = true)
	private void hangul$onCharacter(final CharacterEvent event, final CallbackInfoReturnable<Boolean> callback) {
		hangul$clearPreedit();
		if (HangulController.onEditBoxCharacter((EditBox) (Object) this, event)) {
			callback.setReturnValue(true);
		}
	}

	@Inject(method = "preeditUpdated", at = @At("HEAD"), cancellable = true)
	private void hangul$onPreedit(final PreeditEvent event, final CallbackInfoReturnable<Boolean> callback) {
		if (!EditBoxInputCompat.acceptsText((EditBox) (Object) this)) {
			hangul$clearPreedit();
			callback.setReturnValue(false);
			return;
		}
		if (HangulController.isForcedHangulMode((EditBox) (Object) this)
			|| event == null || event.fullText().isEmpty()) {
			hangul$clearPreedit();
		} else {
			if (hangul$preedit == null || !hangul$hasValidRange()) {
				hangul$preeditStart = Math.min(cursorPos, highlightPos);
				hangul$preeditEnd = Math.max(cursorPos, highlightPos);
			}
			hangul$preedit = event;
		}

		// Replace Minecraft's detached popup with the inline render below.
		callback.setReturnValue(true);
	}

	@Inject(method = "setFocused", at = @At("HEAD"))
	private void hangul$onFocusChanged(final boolean focused, final CallbackInfo callback) {
		if (!focused) {
			hangul$clearPreedit();
			HangulController.onFocusLost((EditBox) (Object) this);
		}
	}

	// Older widgets have no independent editing state; setFocused remains their cleanup hook.
	@Inject(method = "setCanChangeValue(Z)V", at = @At("HEAD"), require = 0, expect = 0)
	private void hangul$onEditModeChanged(final boolean editable, final CallbackInfo callback) {
		if (!editable) {
			hangul$clearPreedit();
			HangulController.onFocusLost((EditBox) (Object) this);
		}
	}

	@Inject(method = "setValue", at = @At("HEAD"))
	private void hangul$onValueReplaced(final String newValue, final CallbackInfo callback) {
		hangul$clearPreedit();
	}

	@Group(name = "hangulInlineRender", min = 1, max = 1)
	@WrapMethod(method = "extractWidgetRenderState(Lnet/minecraft/client/gui/GuiGraphicsExtractor;IIF)V", require = 0, expect = 0)
	private void hangul$renderInlinePreedit(
		final GuiGraphicsExtractor graphics,
		final int mouseX,
		final int mouseY,
		final float partialTick,
		final Operation<Void> original
	) {
		hangul$renderComposition(graphics, mouseX, mouseY, partialTick, original, false);
	}

	@Group(name = "hangulInlineRender", min = 1, max = 1)
	@WrapMethod(method = "extractWidgetRenderState(Lnet/minecraft/client/gui/GuiGraphicsExtractor;)V", require = 0, expect = 0)
	private void hangul$renderInlinePreeditCompact(final GuiGraphicsExtractor graphics, final Operation<Void> original) {
		hangul$renderComposition(graphics, 0, 0, 0.0f, original, true);
	}

	@Unique
	private void hangul$renderComposition(final GuiGraphicsExtractor graphics, final int mouseX, final int mouseY,
		final float partialTick, final Operation<Void> original, final boolean compact) {
		EditBox box = (EditBox) (Object) this;
		if (hangul$preedit == null || HangulController.isForcedHangulMode(box)
			|| !box.isVisible() || !hangul$hasValidRange()) {
			if (compact) original.call(graphics); else original.call(graphics, mouseX, mouseY, partialTick);
			return;
		}

		InlinePreedit.Visual visual = hangul$visualCache.get(
			value,
			hangul$preeditStart,
			hangul$preeditEnd,
			hangul$preedit.fullText(),
			hangul$preedit.caretPosition()
		);

		String savedValue = value;
		int savedDisplayPos = displayPos;
		int savedCursorPos = cursorPos;
		int savedHighlightPos = highlightPos;
		try {
			value = visual.value();
			cursorPos = visual.cursor();
			highlightPos = cursorPos;
			hangul$renderCompositionStart = visual.compositionStart();
			hangul$renderCompositionEnd = visual.compositionEnd();
			hangul$scrollVisualCursor(box);
			if (compact) original.call(graphics); else original.call(graphics, mouseX, mouseY, partialTick);
			hangul$drawCompositionUnderline(graphics, box);
		} finally {
			value = savedValue;
			displayPos = savedDisplayPos;
			cursorPos = savedCursorPos;
			highlightPos = savedHighlightPos;
		}
	}

	@Unique
	@Override
	public String hangul$getVisualValue() {
		if (hangul$preedit == null || HangulController.isForcedHangulMode((EditBox) (Object) this)
			|| !hangul$hasValidRange()) {
			return value;
		}
		return hangul$visualCache.get(
			value,
			hangul$preeditStart,
			hangul$preeditEnd,
			hangul$preedit.fullText(),
			hangul$preedit.caretPosition()
		).value();
	}

	@Unique
	private boolean hangul$hasValidRange() {
		return hangul$preeditStart >= 0
			&& hangul$preeditStart <= hangul$preeditEnd
			&& hangul$preeditEnd <= value.length();
	}

	@Unique
	private void hangul$clearPreedit() {
		hangul$visualCache.clear();
		hangul$preedit = null;
		hangul$preeditStart = 0;
		hangul$preeditEnd = 0;
	}

	@Unique
	private void hangul$scrollVisualCursor(final EditBox box) {
		displayPos = Math.max(0, Math.min(displayPos, value.length()));
		String visible = font.plainSubstrByWidth(value.substring(displayPos), box.getInnerWidth());
		int visibleEnd = displayPos + visible.length();
		if (cursorPos > visibleEnd) {
			displayPos += cursorPos - visibleEnd;
		} else if (cursorPos <= displayPos) {
			displayPos = cursorPos;
		}
		displayPos = Math.max(0, Math.min(displayPos, value.length()));
	}

	@Unique
	private void hangul$drawCompositionUnderline(final GuiGraphicsExtractor graphics, final EditBox box) {
		int caretX = textX + font.width(value.substring(displayPos, Math.max(displayPos, cursorPos)));
		int right = box.getX() + box.getWidth() - (box.isBordered() ? 4 : 0);
		NativeImeSupport.positionCandidateWindow(Math.min(caretX, right), textY, 10);

		int visibleStart = Math.max(displayPos, hangul$renderCompositionStart);
		int visibleEnd = Math.max(visibleStart, Math.min(value.length(), hangul$renderCompositionEnd));
		if (visibleStart >= visibleEnd) {
			return;
		}

		int startX = textX + font.width(value.substring(displayPos, visibleStart));
		int endX = startX + font.width(value.substring(visibleStart, visibleEnd));
		endX = Math.min(endX, right);
		if (endX > startX) {
			graphics.fill(startX, textY + 9, endX, textY + 10, 0xFFFFFFFF);
		}
	}
}
