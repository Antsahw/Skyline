# A server of its own with Java mods

`target/fast/horizon-client --resources .local/horizon-client/26.3 --dedicated --nogui`, started in the server's folder. That folder holds the
mods as the game's does (`mods-java/`, `mods-java-fabric-1.21.1/`, `mods-java-neoforge-1.21.1/`, `mods-java-1.20.1/`,
`mods-java-forge-1.20.1/`, `mods-java-1.7.10/`), `server.properties` and `eula.txt`. The players' games need the same mods.

Tried on 2026-12-26, with a player's game joined: each version alone and all six together (5 GB for the server, about 7 for the game):
windows of machines and what is moved in them, blocks and mobs drawn by the mods' code, commands, Middle-earth, a restart.

- **No display** (a rented machine): the 1.7.10 client draws through SDL's offscreen driver; 1.21.1 NeoForge's and 1.20.1 Forge's need a
  newer GLFW than their own, `tools/java_bridge/fetch_glfw.py` (the install scripts run it). Both draw through EGL: Mesa or a GPU's
  driver has to be there. Not tried on a machine with no GPU at all.
- **Missing mods**: a world is not opened when mods it was saved with did not start; it would lose their blocks.
- **Several players and 1.7.10**: its mods know one player with one screen. Each player's items and windows are their own, a window closes
  when another player opens one, and the mods' HUD is the first player's.

`target/skyline-test/scratch-keep/srv.sh`, `join.sh`: a server and a player's game for testing (`NODISP=1`: with no display).
