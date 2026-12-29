# 1.7.10 Forge bridge: roadmap

First written 2026-12-20; the newest part is "2026-12-26: looked at in the game". Target: LOTR (v36.15) first, then Electrical Age and CoFH-based mods.
"Untested" means written but not yet run in the real game.

## Plan to near 100% (2026-12-23)

As planned on 2026-12-23; what the game showed since is under 2026-12-26.
1. Tint colours in captured mob models (dyed armour, clothes). White mobs checked on the runtime; a dyed one not.
2. Held keys for the mods' key bindings.
3. Mobs: head turning apart from the body, attack swing (frames checked on the runtime).
4. Potion effects the mods give the player (vanilla 1.7.10 effects).
5. Banners (ground told again on a click, taller, vanilla walls included) and mobs' blows on other players.
6. No red flash on hit 1.7.10 mobs.

Electrical Age: the first four machine screens open and draw on the runtime (converters, heat furnaces). CoFHCore is a
library with no screens.

7. Mods' particles of vanilla kinds (server spawns, and their blocks' `randomDisplayTick`): flame and smoke from a
   LOTR chandelier checked on the runtime.
8. Item data (LOTR modifiers, pouch contents) kept as `custom_data.forge1710` through inventory, drops, chests and
   screens: inventory round trip checked on the runtime, the rest not. LOTR bows fire poisoned arrows (checked).
9. Nether and End: left to Horizon on purpose. Their blocks are not told to the runtime (before, they went into its
   overworld), so mod blocks there do nothing and mod items cannot be used on blocks there.

Not done:
- Items used on a block or in the off hand go without their data; LOTR modifiers do not change Horizon's own melee.
- LOTR's own particle kinds.
- Other players' HUD and screens (the runtime has one hidden client; it would have to serve each in turn).
- Chunk speed and memory (needs measuring in a run).
- `tests/forge1710.rs`: LOTR's portal to Middle-earth does not move the player in the headless test (before these
  changes too; to check in game), and the spawn egg's hobbit check is flaky.

## Done (some untested)
- Blocks, items, models, tints, eggs, tile data, containers (as drawn screens, `Recorder1710`).
- Mobs: template body measured in a world, health, hits, riding, name tags, leads, ghosts, smooth movement.
- Breaking: blocks whose material needs no tool (leaves, litter) break by hand or sword (untested).
- Litter and other blocks with no collision box in any value are passable (untested).
- Pause: the runtime's worlds already stand still while Horizon's game does not tick (`Hooks1710.idle`); untested.
- Support: a block of theirs whose neighbour went has the runtime told, and its own rule breaks it (untested).
- Crash guards: slot update before the window is open, closing a screen without a runtime.

Tested in the game on 2026-12-20 and working: mod screens (oven, barrel, chest, map), mod leaves by hand, litter
breaking with the block under it, banner hits, Middle-earth worlds opening with no experimental-settings warning,
mobs no longer hopping over mod plants (clover), LOTR's alignment bar, its faction cycling (keys), the on-screen
compass, and the mods' key bindings on Horizon's Controls page.

## 2026-12-26: looked at in the game (LOTR 36.15, Electrical Age 1.24.8)

Seen working: 713 kinds of LOTR's blocks (stairs, slabs, doors and other repeats aside), all 420 of its mobs summoned (a sample of each
people looked at close to), Electrical Age's 397 items, a source, cables and a lamp at midnight; LOTR's oven, forge, barrel, menu, shields,
alignment bar and compass, the Ring's portal to Middle-earth (a gold ring in a fire; the feet must reach the ring, some 4 blocks up), riding,
trading, banners on the ground and on a wall.

Mended:
- **Looks are asked for on their render thread** (`World1710.looksAtTickEnd`, `Gui1710.later`): a horse's texture is made as it is asked for,
  and OpenGL on the server thread ended the whole runtime. A texture with no file (a horse's layers) is read back from OpenGL.
- **The Giant is a body only** (`creatures/mod.rs`, `is_java1710_kind`): every mob type of theirs is declared on the game's Giant, for its hitbox,
  health and armour. It is never drawn: it showed until the mob's own look had come, and to spectators through it.
- **Mobs come with what they carry** (`World1710.spawn`: `onSpawnWithEgg`, as 1.7.10's `/summon`), so soldiers have their armour.
- **Their client clicks a mob too** (`Gui1710.openEntityNow`): LOTR's traders open their screen on the client's side alone.
- **`/damage` and `/tp`** reach their mobs (`dealt_by_something`, `World1710.place`). What a stand-in suffers where it stands is not passed on:
  a banner on a wall "suffocated" and fell.
- **The hidden window is hidden** (`Hidden.java`, `@Lwjgl3Aware`), and does not pause for being out of focus (`pauseOnLostFocus:false`).
- 256 places for their mobs' textures (were 128: a battle ran out).

Later the same day:
- **What is moved in a machine's window is the player's own** (`java1710_screen_packet`): the window's game used to handle it itself, on its
  copy of the inventory, so items were doubled or came back; it is sent to the server now, which acts as that player. On a server of its own
  these windows did not work at all before.
- **A click does not turn a machine back** (`World1710.setTileDataLater`, `TILES_GIVEN`): each click gave the block Horizon's copy of its
  contents, up to five seconds old. The copy is only for a block just made, or first seen since the world was opened.
- **Two players**: a window another player opens closes the first one's properly (`java1710_close_others`); the HUD and the chat are the
  turn's player's alone. The mods still know one player with one screen at a time.
- **Teleports and deaths are no journeys** (`World1710.sentTo`): only the mods' own `setPositionAndUpdate` is one (LOTR's fast travel).
- **People's words are in the chat** (`Popups1710.SPOKEN`, `World1710.clientSaid`, `say`), in their colours, with the player's name
  (`World1710.named`). Speech bubbles are not drawn.
- **The mods' commands** (`java_mods_1710/commands.rs`): `/alignment`, `/lotrWaypoints`..., at the player's permission level.
- **The mods' own particles** (`Particles1710`): noted as `EntityFX` is made, drawn by their code into one model a tick.
- **Horizon's player is one to the mods** (`Hooks1710.byUuid`): asked for by either of its two ids, it is the one acting (a hired soldier
  knows who hired it).
- Screens clip (`glScissor` in `Recorder1710.draw`: the map's names ran out of its frame); a mob summoned has its ground first; a click
  on a mob, heard twice, opens its screen once.
- `tests/forge1710.rs` runs to its end again (the portal, another save, the egg, a command).

Open: speech bubbles; quests, invasions, Utumno, fellowships not tried; ordering a hired soldier about not tried.

## Next, in this order
(The banners of 2 are done, see above.)
1. (Keys held down are done: `pressBinding` holds until `releaseBinding`.)
2. **Banners** (entities, not blocks):
   - standing banner sits one block too low on bare ground (top block at the aim, bottom clipped into the ground). LOTR puts the entity at the block above the clicked one, so the runtime's place is right; the offset is in how Horizon shows the stand-in (a bat, positioned by the entity's feet) or the captured model. Needs a run with a log of the entity's y and the model's lowest point.
   - wall banner is refused on full blocks of Horizon's walls (the runtime lacks those blocks; widen the grounded area)
3. **Red flash on things** (banners, portals): confirm gone after the hit no longer "kills" the stand-in.
4. **Blocks**: signs, player-placed fences (joins), reeds.
5. **Pause**: test that the 1.7.10 world stops while Horizon is paused.
6. **"Block removed" log lines**: a diagnostic capped at 300 lines; find what removes the columns of air above grass, or drop the line.
7. **Drops and loot**: mob drops come from the runtime (`LivingDropsEvent`, `drops`). Mod blocks broken in Horizon now drop what their own `getDrops` rolls at that moment (fortune from the tool; silk touch and blocks not in step with the runtime fall back to the exported loot table), so random drops (saplings, fruit, seeds, crops by age) match 1.7.10. Fixed: Rust called `breakBlock`, the runtime only knew `break`, so a mug's contents never dropped. Written, not compiled.
8. **Mob looks**: each mob's model is drawn through its own renderer (armour layers included) with a walk cycle. Now read per look, not per kind: `lookOf` (the renderer's texture and the five equipment slots) keys the cache, asked when the mob comes and every 5 s, so each hobbit has its own skin and each orc its own armour and weapon. Held items and other atlas-drawn parts now show: `texture` reads `textures/atlas/*` back from GL. Written, not compiled. Still static: the head does not turn apart from the body, and attack swings are not animated.
9. **Player data**: LOTR alignment, fast travel and quests live in the runtime's own save of each Horizon world (`openWorld`). Now saved whenever Horizon saves for good (save-all, quit): `saveNow` saves the 1.7.10 players and every world (`WorldEvent.Save`, where LOTR writes its data), so only a hard kill can lose up to ~45 s. Written, not compiled. To check in game: change alignment, quit, reopen.
10. **HUD and keys**: the mods' part of the HUD (LOTR's alignment bar) is recorded from the client's own `renderGameOverlay` (vanilla's elements cancelled, vignette off) and sent as a third HUD part (`HudPart::Mods1710`). Written, untested. The mods' end-of-frame drawing (LOTR's `onRenderTick`: alignment bar, notices, tracker) is recorded too, between a HIGHEST and a LOWEST `RenderTickEvent` END handler; what can't be operations (the 3D compass model) is left out, so the on-screen compass still does not show: LOTR draws it as a 3D model from display lists, which no Tessellator call records (to do: read its pixels back from the hidden frame). The viewer (HorizonView) stands where Horizon's player stands and shares LOTR's player data (alignment) with it. The hidden client joins by itself in a mods' dimension; arrows are clicked on the mods' key bindings (`press`: LOTR's faction cycle). Written, untested. Limit: laid out at the window size last seen. The map key and other keys still to do.
11. **GUI polish**: Horizon resource-pack textures, vanilla item textures inside mod GUIs, the LOTR menu (now a picture stream).
12. **Other players**: every placed player but the one the bridge player follows is a ghost in the runtime (`others`, every 5 ticks): an `EntityPlayerMP` with their own UUID and name (LOTR keeps their own data), at their place and dimension, never killed there; gone when they leave. Their mobs see and chase them. Written, not compiled. Not yet: their own HUD and screens (only the first player's are shown), hits they take there reaching Horizon.
13. **Dimensions**: every static Forge dimension of the mods is a `forge1710:` level (Middle-earth, Utumno), and a mod's portal moving the player is followed. Nether and End: not mapped. The runtime's own Nether/End terrain would sit under Horizon's (unlike the flat overworld stand-in), so their mobs and blocks would be in rock; needs a decision (a void provider there, or leave them out).
14. **Robustness and speed**: a runtime whose process ended is let go at the next turn (its last lines logged, its stand-ins removed) and started again, at most 3 times a session and 30 s apart, with a chat line; it opens the world's save again. Written, not compiled. Still to do: memory and CPU of the hidden client (needs measuring in a run).
15. **Other mods**: Electrical Age (wires, machines, GUIs), CoFH-based mods (Thermal and others).

HUD models (LOTR's on-screen compass): drawn from display lists, so their square on the screen (from the parts' reach and the GL matrices) is read back from the hidden frame and sent as an image (`t1710_hudmodel`). Written, untested.

Keys: the mods' key bindings (outside vanilla's categories) are read from their client once it runs and sent to each player's game as Controls rows (`horizon:java1710_key_mappings`, names `forge1710.<binding>`, default their own key), rebindable there and saved with Horizon's options. A press of the key bound comes back as a `bind` input and that binding is pressed and clicked in the mods' client with FML's KeyInputEvent; a screen it opens is shown. Not yet: held keys (presses only).

Cleanup (2026-12-20): the HUD and key-press diagnostic logs (`hud frame/images/shapes`, `Java HUD: ...`, `key binding ...`) and the first key attempt's leftovers (`Gui1710.press/modKeys`, `java1710_gui_key`) are removed; a 120-only build no longer needs the 1.21.1 bridge (feature guards in `keys.rs`, `worldgen.rs`, `level_access.rs`). Written, not compiled here: build with the full features once to check.

Reeds: LOTR draws the top of a stack of reeds with its upper icon (the cattail heads). Each reed now has a `_top` block (content format 54) used where no reed stands above it (in chunks, and when their code grows or removes one; the reed under a changed block is updated). Written, not compiled or tested here. Dried reeds likewise.

Held use (2026-12-20): a mod item that goes into use on a right click (a bow) stays in use in the runtime while the client repeats the use (key held), and is let go (`onPlayerStoppedUsing`, a bow fires) a few ticks after the repeats stop; used in its own hotbar slot with the player's inventory in (arrows). Written, not compiled. Still to do: held keys (key bindings held down).

Bows (2026-12-20): a mod's `ItemBow` (LOTR's) is exported as the game's own bow (`minecraft:bow` template, its pulling icons as the draw goes on) and registered in `horizon_items::mod_bows` with its draw ticks (`bowPullTime`) and arrow damage factor (`arrowDamageFactor`); the game's bow code goes by `mod_bows::kind` (use start, animation, use duration, release, first person, FOV, prediction) and scales the draw and the arrow's damage by them. Content format 59. Written, not compiled. LOTR's own arrow effects (its arrow entities, poisoned arrows) are not used: the game's arrows fly.

## Electrical Age (2026-12-23, on the headless runtime)

Checked: 192 of its 202 machine and part variants place on a floor, the rest on the face they belong to (wall,
ceiling) except the Grid Switch; all draw; a battery powers its cable (read with the multimeter in hand) and still
does after a world reload.

Fixed: screens of small parts open whatever face of the cube is clicked; screens with no container (sources)
open; tools in the hand are seen on a click; breaking a part takes that part only and drops it.

Open: all of this in game (not run there); the Grid Switch; lamps lighting the world, generators and machine
processing are unchecked; many parts in view draw in one by one.
