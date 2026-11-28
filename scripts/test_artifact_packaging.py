import copy
import importlib.util
import json
from pathlib import Path
import unittest


spec = importlib.util.spec_from_file_location("verify_artifacts", Path(__file__).with_name("verify-artifacts.py"))
artifacts = importlib.util.module_from_spec(spec)
spec.loader.exec_module(artifacts)


class InputPackagingTest(unittest.TestCase):
    def setUp(self):
        root = Path(__file__).resolve().parents[1]
        self.config = json.loads((root / "src/client/resources/hangul.client.mixins.json").read_text(encoding="utf-8"))
        self.names = [f"kr/playcity/hangul/mixin/{name}.class" for name in artifacts.REQUIRED_INPUT_MIXINS]
        self.names.append("kr/playcity/hangul/InputCompatibilityPlugin.class")

    def test_current_layout_selector_and_both_recipe_paths_pass(self):
        artifacts.verify_input_config(self.config, self.names)

    def test_missing_modern_recipe_path_is_rejected(self):
        self.config["client"].remove("ModernRecipeBookComponentMixin")
        with self.assertRaises(ValueError):
            artifacts.verify_input_config(self.config, self.names)

    def test_duplicate_with_same_entry_count_is_rejected(self):
        self.config["client"][0] = self.config["client"][1]
        with self.assertRaises(ValueError):
            artifacts.verify_input_config(self.config, self.names)

    def test_unknown_mixin_is_rejected(self):
        self.config["client"][0] = "UnknownMixin"
        with self.assertRaises(ValueError):
            artifacts.verify_input_config(self.config, self.names)

    def test_old_selector_is_rejected(self):
        self.config["plugin"] = "kr.playcity.hangul.SignCompatibilityPlugin"
        with self.assertRaises(ValueError):
            artifacts.verify_input_config(self.config, self.names)

    def test_each_required_class_must_be_packaged(self):
        for missing in self.names:
            with self.subTest(missing=missing), self.assertRaises(ValueError):
                artifacts.verify_input_config(self.config, [name for name in self.names if name != missing])

    def test_optional_required_hooks_are_rejected(self):
        for change in ({"required": False}, {"injectors": {"defaultRequire": 0}}):
            config = copy.deepcopy(self.config)
            config.update(change)
            with self.subTest(change=change), self.assertRaises(ValueError):
                artifacts.verify_input_config(config, self.names)

    def test_wrong_package_is_rejected(self):
        self.config["package"] = "kr.playcity.hangul.other"
        with self.assertRaises(ValueError):
            artifacts.verify_input_config(self.config, self.names)


if __name__ == "__main__":
    unittest.main()
