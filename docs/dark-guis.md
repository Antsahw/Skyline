# Dark GUIs

Every window dark: the game's, and each mod's of every version, with no picture made for any of them.

- For good: **Options > Resource Packs > Dark GUIs**. For one run: `--dark-guis` (`./run-skyline.sh --dark-guis`).
- Off by default, as anything that changes vanilla's look.

How it works (`crates/horizon-client-render/src/gui_recolor.rs`): nearly every window is drawn from vanilla's few greys. As a window's picture
is loaded (`HudAtlas::build`, and the 1.7.10 client's as they are sent), its greys are given others by a table; a light window in other colours
(Applied Energistics, a parchment, a toast) is darkened by how light each pixel is, its tint kept; buttons are dimmed. What is dark already
stays as drawn. A dark label is made light only where it stands on a recoloured picture (`HudBatch::label_color`).

The pack has one file, `assets/horizon/gui_colors.json`; a resource pack may bring its own:

```json
{"colors": {"c6c6c6": "4d4d4d", "8b8b8b": "3a3a3a", "ffffff": "696969", "000000": "0d0d0d"}, "text": "cfcfcf"}
```

`colors`: a grey and what it becomes (those between are blended). `text`: dark labels.

The idea and the choice of which greys matter are from [Default Dark Mode](https://modrinth.com/resourcepack/default-dark-mode) by nebuIr
(CC BY-NC-SA 4.0). None of its files are used or shipped here.
