"""Check release packaging without loading Minecraft or third-party Python packages."""
import hashlib
import json
from pathlib import Path
import sys
import tomllib
from zipfile import ZipFile


REQUIRED_INPUT_MIXINS = frozenset({
    "AbstractSignEditScreenMixin", "CommandSuggestionsMixin", "CreativeModeInventoryScreenMixin",
    "EditBoxAccessor", "EditBoxMixin", "FontManagerMixin", "GuiScreenMixin", "IMEPreeditOverlayAccessor",
    "KeyboardHandlerMixin", "MinecraftScreenMixin", "MultiLineEditBoxMixin", "MultilineTextFieldAccessor",
    "ModernRecipeBookComponentMixin", "RecipeBookComponentMixin", "SearchTreeMixin", "TextInputManagerMixin",
})


def verify_input_config(config: dict, names: list[str]) -> None:
    clients = config.get("client")
    if (config.get("required") is not True or not isinstance(clients, list)
            or len(clients) != len(REQUIRED_INPUT_MIXINS) or set(clients) != REQUIRED_INPUT_MIXINS):
        raise ValueError("Unexpected required input Mixin set")
    if config.get("package") != "kr.playcity.hangul.mixin":
        raise ValueError("Unexpected input Mixin package")
    if config.get("plugin") != "kr.playcity.hangul.InputCompatibilityPlugin":
        raise ValueError("Input layout selector is missing")
    if config.get("injectors", {}).get("defaultRequire") != 1:
        raise ValueError("Required input hooks must fail on missing targets")
    expected = {f"kr/playcity/hangul/mixin/{name}.class" for name in REQUIRED_INPUT_MIXINS}
    expected.add("kr/playcity/hangul/InputCompatibilityPlugin.class")
    missing = expected - set(names)
    if missing:
        raise ValueError(f"Missing input classes: {sorted(missing)}")


def verify(path: Path, loader: str) -> tuple[set[str], str]:
    metadata_paths = {
        "fabric": "fabric.mod.json",
        "neoforge": "META-INF/neoforge.mods.toml",
        "forge": "META-INF/mods.toml",
    }
    with ZipFile(path) as archive:
        names = archive.namelist()
        assert len(names) == len(set(names)), f"Duplicate entries: {path.name}"
        assert path.stat().st_size < 96 * 1024, f"Unexpected artifact growth: {path.name}"
        assert metadata_paths[loader] in names
        for other, metadata in metadata_paths.items():
            assert other == loader or metadata not in names, f"Foreign metadata: {metadata}"
        assert any(name.lower() == "license_hangul" for name in names)
        assert "assets/hangul/icon.png" in names
        assert not any("verification" in name or name.endswith((".dll", ".jar", ".log")) for name in names)
        config = json.loads(archive.read("hangul.client.mixins.json"))
        verify_input_config(config, names)
        assert not config.get("mixins") and not config.get("server"), "Client hooks must remain client-only"
        assert config["compatibilityLevel"] == ("JAVA_21" if loader == "forge" else "JAVA_25")
        optional = json.loads(archive.read("hangul.compat.mixins.json"))
        assert optional["required"] and optional["client"] == ["ReiWidgetAccessor", "ReiTextFieldMixin"]
        assert optional["plugin"] == "kr.playcity.hangul.compat.OptionalCompatibilityPlugin"
        assert optional["compatibilityLevel"] == config["compatibilityLevel"]
        assert not optional.get("mixins") and not optional.get("server")
        if loader == "forge":
            assert config["minVersion"] == "0.8.7"
            assert optional["minVersion"] == "0.8.7"
            assert "pack.mcmeta" in names, "Forge artifact is missing pack.mcmeta"
            pack = json.loads(archive.read("pack.mcmeta"))["pack"]
            assert pack["description"] == "Hangul resources"
            # One pack covers both resource and data formats through Minecraft 26.3.
            assert pack["min_format"] == [84, 0] and pack["max_format"] == [121, 0]
        metadata = archive.read(metadata_paths[loader]).decode("utf-8")
        assert "${" not in metadata, "Unexpanded version"
        if loader == "fabric":
            mod = json.loads(metadata)
            assert mod["environment"] == "client" and mod["id"] == "hangul"
            assert set(mod["depends"]) == {"fabricloader", "minecraft", "java"}
            assert {item["config"] for item in mod["mixins"]} == {"hangul.client.mixins.json", "hangul.compat.mixins.json"}
            version = mod["version"]
        else:
            mod = tomllib.loads(metadata)
            assert mod["mods"][0]["modId"] == "hangul" and mod["license"] == "MIT"
            assert {item["modId"] for item in mod["dependencies"]["hangul"]} == {loader, "minecraft"}
            version = mod["mods"][0]["version"]
            matrix = json.loads((Path(__file__).resolve().parents[1] / "platform-matrix.json").read_text())[loader]
            required = {item["modId"]: item["versionRange"] for item in mod["dependencies"]["hangul"]}
            games = dict.fromkeys(item["minecraft"] for item in matrix)
            assert required["minecraft"] == ",".join(f"[{game}]" for game in games)
            loader_versions = [item["loader"] if loader == "neoforge" else item["loader"].split("-", 1)[1] for item in matrix]
            assert required[loader] == ",".join(f"[{item}]" for item in loader_versions)
            if loader == "forge":
                assert mod["clientSideOnly"]
                manifest = archive.read("META-INF/MANIFEST.MF").replace(b"\r\n ", b"")
                assert b"MixinConfigs: hangul.client.mixins.json,hangul.compat.mixins.json" in manifest
            else:
                assert {item["config"] for item in mod["mixins"]} == {"hangul.client.mixins.json", "hangul.compat.mixins.json"}
                assert "logoFile" not in mod and all("logoFile" not in item for item in mod["mods"]), "Deprecated NeoForge logoFile"
                assert mod["mods"][0]["iconFile"] == "assets/hangul/icon.png"
        classes = {name for name in names if name.endswith(".class")}
        assert classes and all(name.startswith("kr/playcity/hangul/") for name in classes)
        for name in classes:
            data = archive.read(name)
            assert int.from_bytes(data[6:8], "big") == (65 if loader == "forge" else 69)
            assert b"net/fabricmc/" not in data, f"Runtime Fabric coupling: {name}"
        with path.open("rb") as stream:
            digest = hashlib.file_digest(stream, "sha256").hexdigest()
        print(f"PASS {loader}: {path.name}, {path.stat().st_size} bytes, SHA-256 {digest}")
        return {name for name in classes if not name.startswith("kr/playcity/hangul/neoforge/")}, version


def main() -> None:
    if not 2 <= len(sys.argv) <= 4:
        raise SystemExit("Usage: verify-artifacts.py JAR [JAR ...] (one per selected platform)")
    properties = dict(line.split("=", 1) for line in (Path(__file__).resolve().parents[1] / "gradle.properties").read_text().splitlines()
                      if "=" in line and not line.startswith("#"))
    results = []
    seen = set()
    for argument in sys.argv[1:]:
        path = Path(argument)
        with ZipFile(path) as archive:
            names = set(archive.namelist())
        loader = "fabric" if "fabric.mod.json" in names else "neoforge" if "META-INF/neoforge.mods.toml" in names else "forge"
        assert loader not in seen, f"Duplicate platform: {loader}"
        seen.add(loader)
        classes, version = verify(path, loader)
        assert version == properties[f"{loader}_mod_version"], f"Unexpected {loader} version: {version}"
        results.append(classes)
    assert all(classes == results[0] for classes in results), "Shared class sets differ between selected loaders"
    print("Selected platforms passed packaging checks; platform versions may differ.")


if __name__ == "__main__":
    main()
