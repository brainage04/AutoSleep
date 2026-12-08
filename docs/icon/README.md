# AutoSleep icon

## The icon

`src/main/resources/assets/autosleep/icon.png` is the current icon. Its SHA-256 is `60750a820bf81b52e544aac337400b1a4a1dec8cc8f47686f73d9c547857ed98`.
The shipped in-jar icon is the 128 x 128 candidate A output. There is no docs/icon/icon.png.


## Making the icon

The icon is deterministic Pillow pixel art. Its regeneration reads only pixel_a.py, sources/bed_item_1.8.9.png, sources/ascii.png and sources/font_include_default.json. The committed output scene or metadata is kept when the render writes one. Files for rejected candidates, earlier icons, capture harnesses, verification runs and duplicate round-3 copies were removed because this render does not read them.

## Regenerating

```sh
cd docs/icon/provenance && python3 pixel_a.py
```

Compare the regenerated pixels with the committed icon. Blender renders in this repository were run headless on CPU.
