package kr.playcity.hangul.mixin;

import java.util.List;
import kr.playcity.hangul.KoreanSearch;
import kr.playcity.hangul.PreeditValueProvider;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.recipebook.RecipeBookComponent;
import net.minecraft.client.input.PreeditEvent;
import net.minecraft.client.searchtree.SearchTree;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Adapts responder-driven recipe search without committing the IME's visual text. */
@Mixin(RecipeBookComponent.class)
public abstract class ModernRecipeBookComponentMixin {
	@Shadow private EditBox searchBox;
	@Shadow private void checkSearchStringUpdate(String query) {}
	@Unique private String hangul$rawSearch = "";
	@Unique private String hangul$lastRawSearch = "";

	@Inject(method = "preeditUpdated", at = @At("RETURN"))
	private void hangul$refreshModernPreedit(PreeditEvent event, CallbackInfoReturnable<Boolean> callback) {
		if (callback.getReturnValue()) checkSearchStringUpdate(searchBox.getValue());
	}

	@ModifyVariable(method = "checkSearchStringUpdate(Ljava/lang/String;)V", at = @At("HEAD"), argsOnly = true, index = 1)
	private String hangul$useVisualQuery(String query) {
		return hangul$searchVisualPreedit(searchBox);
	}

	@Redirect(method = "updateCollections", at = @At(value = "INVOKE",
		target = "Lnet/minecraft/client/gui/components/EditBox;getValue()Ljava/lang/String;"))
	private String hangul$searchVisualPreedit(EditBox box) {
		hangul$rawSearch = ((PreeditValueProvider) box).hangul$getVisualValue();
		return hangul$rawSearch;
	}

	@Redirect(method = "updateCollections", at = @At(value = "INVOKE",
		target = "Lnet/minecraft/client/searchtree/SearchTree;search(Ljava/lang/String;)Ljava/util/List;"))
	private <T> List<T> hangul$searchOriginalKeys(SearchTree<T> tree, String lowercaseQuery) {
		return KoreanSearch.search(tree::search, hangul$rawSearch);
	}

	@Redirect(method = "checkSearchStringUpdate(Ljava/lang/String;)V", at = @At(value = "INVOKE",
		target = "Ljava/lang/String;equals(Ljava/lang/Object;)Z"))
	private boolean hangul$compareOriginalKeys(String lowercaseQuery, Object previousQuery) {
		boolean unchanged = lowercaseQuery.equals(previousQuery) && hangul$rawSearch.equals(hangul$lastRawSearch);
		hangul$lastRawSearch = hangul$rawSearch;
		return unchanged;
	}
}
