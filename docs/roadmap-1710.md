# 1.7.10 Forge bridge: roadmap

State on 2026-12-19. Target: LOTR (v36.15) first, then Electrical Age and CoFH-based mods.
"Untested" means written but not yet run in the real game.

## Done (some untested)
- Blocks, items, models, tints, eggs, tile data, containers (as drawn screens, `Recorder1710`).
- Mobs: template body measured in a world, health, hits, riding, name tags, leads, ghosts, smooth movement.
- Breaking: blocks whose material needs no tool (leaves, litter) break by hand or sword (untested).
- Support: a block of theirs whose neighbour went has the runtime told, and its own rule breaks it (untested).
- Crash guards: slot update before the window is open, closing a screen without a runtime.

## Next, in this order
1. **Test what is untested**: oven/barrel/chest/map screens, mod leaves by hand, litter under a broken block, banner hit.
2. **Banners** (entities, not blocks):
   - standing banner sits one block too low on bare ground (top block at the aim, bottom clipped into the ground)
   - wall banner is refused on full blocks of Horizon's walls (the runtime lacks those blocks; widen the grounded area)
3. **Red flash on things** (banners, portals): confirm gone after the hit no longer "kills" the stand-in.
4. **Blocks**: signs, player-placed fences (joins), reeds, litter that has collision in Horizon but none in 1.7.10.
5. **Pause**: the 1.7.10 world must stop while Horizon is paused.
6. **"Block removed" log flood**: find what removes columns of air above grass; stop reporting it.
7. **Drops and loot**: what a mob or broken block drops from the runtime (stand-ins drop nothing from Horizon).
8. **Mob looks**: draw the mod's model and animation, not only the body size.
9. **Player data**: LOTR alignment, fast travel, quests; saving and loading checked.
10. **HUD and keys**: mod overlays (alignment bar), keybinds, map.
11. **GUI polish**: Horizon resource-pack textures, vanilla item textures inside mod GUIs, the LOTR menu (now a picture stream).
12. **Other players**: mirror them into the runtime as ghosts.
13. **Dimensions**: Middle-earth and other mod dimensions, Nether, End.
14. **Robustness and speed**: restart once, cleanly, after a runtime crash; memory and CPU of the hidden client.
15. **Other mods**: Electrical Age (wires, machines, GUIs), CoFH-based mods (Thermal and others).
