package dev.horizonlab.platform1710;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.JumpInsnNode;
import org.objectweb.asm.tree.LabelNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.VarInsnNode;

/**
 * The game's classes as the bridge needs them, changed while they load (after FML's renaming, so by their run-time
 * names): `ModelRenderer.render`/`renderWithRotation` ask {@link Hooks1710#part} first (a model being read is
 * recorded, not drawn), and a `Teleporter`'s portal placing asks {@link Hooks1710#quiet} (the bridge moving its
 * player between dimensions builds no portal).
 */
public final class Transformer1710 implements net.minecraft.launchwrapper.IClassTransformer {
    private static final String HOOKS = "dev/horizonlab/platform1710/Hooks1710";

    @Override
    public byte[] transform(String name, String transformedName, byte[] bytes) {
        if (bytes == null) return null;
        try {
            if ("net.minecraft.client.model.ModelRenderer".equals(transformedName)) return modelRenderer(bytes);
            if ("net.minecraft.world.Teleporter".equals(transformedName)) return teleporter(bytes);
            if ("net.minecraft.server.MinecraftServer".equals(transformedName)) return server(bytes);
            if ("net.minecraft.client.renderer.Tessellator".equals(transformedName)) return tessellator(bytes);
            if ("net.minecraft.client.Minecraft".equals(transformedName)) return minecraft(bytes);
            if ("net.minecraft.world.chunk.Chunk".equals(transformedName)) return chunk(bytes);
            // Writes the mod's translations out again for translators at each start: a core for a minute and more, and tens
            // of gigabytes of garbage. Nothing of the game reads them.
            if ("lotr.client.LOTRLang".equals(transformedName)) return empty(bytes, "runUpdateThread", "()V");
            if ("lotr.common.world.map.LOTRRoads".equals(transformedName)) return roads(bytes);
            if ("net.minecraft.client.renderer.culling.Frustrum".equals(transformedName)) return frustum(bytes);
            if ("net.minecraft.client.audio.SoundManager".equals(transformedName)) return silent(bytes);
            if ("net.minecraft.world.WorldServer".equals(transformedName)) return worldServer(bytes);
            if ("net.minecraft.entity.player.EntityPlayerMP".equals(transformedName)) return playerChat(bytes);
            if ("net.minecraft.world.World".equals(transformedName)) return playersByUuid(bytes);
            if ("net.minecraft.client.gui.GuiNewChat".equals(transformedName)) return clientChat(bytes);
            if ("net.minecraft.client.particle.EntityFX".equals(transformedName)) return particles(bytes);
            if ("net.minecraft.inventory.Container".equals(transformedName)) return container(bytes);
            if ("cpw.mods.fml.common.network.simpleimpl.SimpleNetworkWrapper".equals(transformedName)) return modPackets(bytes);
            if ("net.minecraft.network.NetHandlerPlayServer".equals(transformedName)) return quietMoves(bytes);
            if ("net.minecraft.client.renderer.EntityRenderer".equals(transformedName)) return skip(bytes, "func_78471_a", "(FJ)V", "renderInfo");
            if ("net.minecraft.client.gui.GuiIngame".equals(transformedName)
                    || "net.minecraftforge.client.GuiIngameForge".equals(transformedName)) return skipUnlessHud(bytes, "func_73830_a", "(FZII)V", "overlay");
            if (transformedName != null && !transformedName.startsWith("org.lwjgl") && !transformedName.startsWith("dev.horizonlab")
                    && new String(bytes, java.nio.charset.StandardCharsets.ISO_8859_1).contains("isButtonDown")) {
                return mouseButtons(bytes);
            }
            if (transformedName != null && !transformedName.startsWith("org.lwjgl") && !transformedName.startsWith("dev.horizonlab")
                    && !"net.minecraft.client.gui.FontRenderer".equals(transformedName) && !"net.minecraft.client.renderer.entity.RenderItem".equals(transformedName)
                    && new String(bytes, java.nio.charset.StandardCharsets.ISO_8859_1).contains("isKeyDown")) {
                return mouseButtons(bytes);
            }
            if ("net.minecraft.client.renderer.texture.TextureManager".equals(transformedName)) return textureManager(bytes);
            if ("net.minecraft.client.gui.FontRenderer".equals(transformedName)) {
                return around(bytes, new String[][] {{"func_78258_a", "(Ljava/lang/String;IIIZ)I", "text", "(Ljava/lang/Object;IIIZ)V", "1,2,3,4,5"}});
            }
            if ("net.minecraft.client.renderer.entity.RenderItem".equals(transformedName)) {
                String gui = "(Lnet/minecraft/client/gui/FontRenderer;Lnet/minecraft/client/renderer/texture/TextureManager;Lnet/minecraft/item/ItemStack;II";
                return around(bytes, new String[][] {
                        {"func_82406_b", gui + ")V", "item", "(Ljava/lang/Object;II)V", "3,4,5"},
                        {"func_77015_a", gui + ")V", "item", "(Ljava/lang/Object;II)V", "3,4,5"},
                        {"func_94148_a", gui + "Ljava/lang/String;)V", "decorations", "(Ljava/lang/Object;IILjava/lang/Object;)V", "3,4,5,6"}});
            }
        } catch (Throwable t) {
            System.err.println("[horizon1710] " + transformedName + " left as it is: " + t);
        }
        return bytes;
    }

    /** `LOTRRoads.isRoadNear` asks {@link Roads1710}; its own way stays as `isRoadNearSlow`. */
    private static byte[] roads(byte[] bytes) {
        ClassNode node = new ClassNode();
        new ClassReader(bytes).accept(node, 0);
        for (MethodNode m : new java.util.ArrayList<>(node.methods)) {
            if (!m.name.equals("isRoadNear") || !m.desc.equals("(III)F")) continue;
            m.name = "isRoadNearSlow";
            MethodNode quick = new MethodNode(Opcodes.ASM5, m.access, "isRoadNear", m.desc, null, null);
            quick.instructions.add(new org.objectweb.asm.tree.FieldInsnNode(Opcodes.GETSTATIC, node.name, "roadPointDatabase", "L" + node.name + "$RoadPointDatabase;"));
            for (int i = 0; i < 3; i++) quick.instructions.add(new VarInsnNode(Opcodes.ILOAD, i));
            quick.instructions.add(new MethodInsnNode(Opcodes.INVOKESTATIC, "dev/horizonlab/platform1710/Roads1710", "near", "(Ljava/lang/Object;III)F", false));
            quick.instructions.add(new InsnNode(Opcodes.FRETURN));
            node.methods.add(quick);
        }
        return write(node);
    }

    private static final String RECORDER = "dev/horizonlab/platform1710/Recorder1710";

    /** Each `{name, desc, hook, hookDesc, args}`: the method tells {@link Recorder1710} it starts (with the arguments
     *  listed, by their local index) and that it ends (`leave`, before each return). */
    private static byte[] around(byte[] bytes, String[][] methods) {
        ClassNode node = new ClassNode();
        new ClassReader(bytes).accept(node, 0);
        for (MethodNode m : node.methods) {
            for (String[] spec : methods) {
                if (!m.name.equals(spec[0]) || !m.desc.equals(spec[1])) continue;
                Type[] params = Type.getArgumentTypes(m.desc);
                InsnList head = new InsnList();
                for (String a : spec[4].split(",")) {
                    int index = Integer.parseInt(a.trim());
                    // Local index: `this` is 0, then each parameter (none here are long or double).
                    head.add(new VarInsnNode(params[index - 1].getOpcode(Opcodes.ILOAD), index));
                }
                head.add(new MethodInsnNode(Opcodes.INVOKESTATIC, RECORDER, spec[2], spec[3], false));
                for (org.objectweb.asm.tree.AbstractInsnNode insn : m.instructions.toArray()) {
                    int op = insn.getOpcode();
                    if (op >= Opcodes.IRETURN && op <= Opcodes.RETURN) {
                        m.instructions.insertBefore(insn, new MethodInsnNode(Opcodes.INVOKESTATIC, RECORDER, "leave", "()V", false));
                    }
                }
                m.instructions.insert(head);
            }
        }
        return write(node);
    }

    /** `NetHandlerPlayServer`: its warnings go through {@link Hooks1710#warn}, which leaves out the "moved too quickly" and
     *  "moved wrongly" lines (the players there are Horizon's, moved by the bridge: they say nothing). */
    private static byte[] quietMoves(byte[] bytes) {
        ClassNode node = new ClassNode();
        new ClassReader(bytes).accept(node, 0);
        for (MethodNode m : node.methods) {
            for (org.objectweb.asm.tree.AbstractInsnNode insn : m.instructions.toArray()) {
                if (insn instanceof MethodInsnNode call && call.getOpcode() == Opcodes.INVOKEINTERFACE
                        && call.owner.equals("org/apache/logging/log4j/Logger") && call.name.equals("warn")
                        && call.desc.equals("(Ljava/lang/String;)V")) {
                    m.instructions.set(insn, new MethodInsnNode(Opcodes.INVOKESTATIC, HOOKS, "warn",
                            "(Lorg/apache/logging/log4j/Logger;Ljava/lang/String;)V", false));
                }
            }
        }
        return write(node);
    }

    private static byte[] write(ClassNode node) {
        ClassWriter w = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        node.accept(w);
        return w.toByteArray();
    }

    private static byte[] modelRenderer(byte[] bytes) {
        ClassNode node = new ClassNode();
        new ClassReader(bytes).accept(node, 0);
        for (MethodNode m : node.methods) {
            if (!(m.name.equals("func_78785_a") || m.name.equals("func_78791_b")) || !m.desc.equals("(F)V")) continue;
            InsnList head = new InsnList();
            LabelNode go = new LabelNode();
            head.add(new VarInsnNode(Opcodes.ALOAD, 0));
            head.add(new VarInsnNode(Opcodes.FLOAD, 1));
            head.add(new MethodInsnNode(Opcodes.INVOKESTATIC, HOOKS, "part", "(Ljava/lang/Object;F)Z", false));
            head.add(new JumpInsnNode(Opcodes.IFEQ, go));
            head.add(new InsnNode(Opcodes.RETURN));
            head.add(go);
            m.instructions.insert(head);
        }
        return write(node);
    }

    /** `Tessellator.draw()`: while a model is read, what it would draw is recorded instead ({@link Hooks1710#tessellate}). */
    private static byte[] tessellator(byte[] bytes) {
        ClassNode node = new ClassNode();
        new ClassReader(bytes).accept(node, 0);
        for (MethodNode m : node.methods) {
            if (!m.name.equals("func_78381_a") || !m.desc.equals("()I")) continue;
            InsnList head = new InsnList();
            LabelNode go = new LabelNode();
            head.add(new VarInsnNode(Opcodes.ALOAD, 0));
            head.add(new MethodInsnNode(Opcodes.INVOKESTATIC, HOOKS, "tessellate", "(Ljava/lang/Object;)Z", false));
            head.add(new JumpInsnNode(Opcodes.IFEQ, go));
            head.add(new InsnNode(Opcodes.ICONST_0));
            head.add(new InsnNode(Opcodes.IRETURN));
            head.add(go);
            m.instructions.insert(head);
        }
        return write(node);
    }

    /** `Mouse.isButtonDown` asked by a screen (LOTR's map, dragged): the button Horizon's player holds on the screen
     *  ({@link Hooks1710#mouseDown}), the window here having no mouse of its own. */
    private static byte[] mouseButtons(byte[] bytes) {
        ClassNode node = new ClassNode();
        new ClassReader(bytes).accept(node, 0);
        boolean changed = false;
        for (MethodNode m : node.methods) {
            for (org.objectweb.asm.tree.AbstractInsnNode insn : m.instructions.toArray()) {
                if (insn instanceof MethodInsnNode call && call.getOpcode() == Opcodes.INVOKESTATIC && call.name.equals("isButtonDown")
                        && call.desc.equals("(I)Z") && (call.owner.equals("org/lwjgl/input/Mouse") || call.owner.equals("org/lwjglx/input/Mouse"))) {
                    call.owner = HOOKS;
                    call.name = "mouseDown";
                    changed = true;
                }
                // Shift, control and alt as Horizon's player holds them: the hidden window hears no keys.
                if (insn instanceof MethodInsnNode call && call.getOpcode() == Opcodes.INVOKESTATIC && call.name.equals("isKeyDown")
                        && call.desc.equals("(I)Z") && call.owner.endsWith("/input/Keyboard")) {
                    call.owner = HOOKS;
                    call.name = "keyDown";
                    changed = true;
                }
            }
        }
        return changed ? write(node) : bytes;
    }

    /** A method that returns at once: the hidden client draws no world (`EntityRenderer.renderWorld`) and no HUD
     *  (`GuiIngame.renderGameOverlay`): its frames are the mods' screens alone, over Horizon's own world. */
    private static byte[] skip(byte[] bytes, String name, String desc, String instead) {
        ClassNode node = new ClassNode();
        new ClassReader(bytes).accept(node, 0);
        for (MethodNode m : node.methods) {
            if (!m.name.equals(name) || !m.desc.equals(desc)) continue;
            InsnList head = new InsnList();
            if (instead != null) head.add(new MethodInsnNode(Opcodes.INVOKESTATIC, HOOKS, instead, "()V", false));
            head.add(new InsnNode(Opcodes.RETURN));
            m.instructions.insert(head);
        }
        return write(node);
    }

    /** As {@link #skip}, except while the HUD is being recorded ({@link Hooks1710#hudNow}): the method runs then. */
    private static byte[] skipUnlessHud(byte[] bytes, String name, String desc, String instead) {
        ClassNode node = new ClassNode();
        new ClassReader(bytes).accept(node, 0);
        for (MethodNode m : node.methods) {
            if (!m.name.equals(name) || !m.desc.equals(desc)) continue;
            InsnList head = new InsnList();
            LabelNode go = new LabelNode();
            head.add(new MethodInsnNode(Opcodes.INVOKESTATIC, HOOKS, "hudNow", "()Z", false));
            head.add(new JumpInsnNode(Opcodes.IFNE, go));
            head.add(new MethodInsnNode(Opcodes.INVOKESTATIC, HOOKS, instead, "()V", false));
            head.add(new InsnNode(Opcodes.RETURN));
            head.add(go);
            m.instructions.insert(head);
        }
        return write(node);
    }

    /** `Container.putStacksInSlots`: a window's items for a window of fewer slots (a packet of the screen just closed, for
     *  the one now open) fill what fits ({@link Hooks1710#putStacks}), not crash the client. */
    private static byte[] container(byte[] bytes) {
        ClassNode node = new ClassNode();
        new ClassReader(bytes).accept(node, 0);
        for (MethodNode m : node.methods) {
            if (!m.name.equals("func_75131_a") || !m.desc.equals("([Lnet/minecraft/item/ItemStack;)V")) continue;
            InsnList head = new InsnList();
            head.add(new VarInsnNode(Opcodes.ALOAD, 0));
            head.add(new VarInsnNode(Opcodes.ALOAD, 1));
            head.add(new MethodInsnNode(Opcodes.INVOKESTATIC, HOOKS, "putStacks", "(Ljava/lang/Object;[Ljava/lang/Object;)V", false));
            head.add(new InsnNode(Opcodes.RETURN));
            m.instructions.insert(head);
        }
        // `putStackInSlot(index, stack)`: a slot the open window hasn't (the server's next window's, sent before the
        // client opened it) is left, not a crash of the client.
        for (MethodNode m : node.methods) {
            if (!m.name.equals("func_75141_a") || !m.desc.equals("(ILnet/minecraft/item/ItemStack;)V")) continue;
            InsnList head = new InsnList();
            LabelNode go = new LabelNode();
            head.add(new VarInsnNode(Opcodes.ALOAD, 0));
            head.add(new VarInsnNode(Opcodes.ILOAD, 1));
            head.add(new MethodInsnNode(Opcodes.INVOKESTATIC, HOOKS, "hasSlot", "(Ljava/lang/Object;I)Z", false));
            head.add(new JumpInsnNode(Opcodes.IFNE, go));
            head.add(new InsnNode(Opcodes.RETURN));
            head.add(go);
            m.instructions.insert(head);
        }
        return write(node);
    }

    /** `World.getPlayerEntityByUUID`: Horizon's player is two there, the one acting is the one meant ({@link Hooks1710#byUuid}). */
    private static byte[] playersByUuid(byte[] bytes) {
        ClassNode node = new ClassNode();
        new ClassReader(bytes).accept(node, 0);
        for (MethodNode m : node.methods) {
            // What Horizon's redstone gives a block of theirs is in every answer of `getIndirectPowerLevelTo`.
            if (m.name.equals("func_72878_l") && m.desc.equals("(IIII)I")) {
                for (org.objectweb.asm.tree.AbstractInsnNode insn : m.instructions.toArray()) {
                    if (insn.getOpcode() != Opcodes.IRETURN) continue;
                    InsnList ask = new InsnList();
                    ask.add(new VarInsnNode(Opcodes.ALOAD, 0));
                    for (int i = 1; i <= 4; i++) ask.add(new VarInsnNode(Opcodes.ILOAD, i));
                    ask.add(new MethodInsnNode(Opcodes.INVOKESTATIC, HOOKS, "power", "(ILjava/lang/Object;IIII)I", false));
                    m.instructions.insertBefore(insn, ask);
                }
                continue;
            }
            if (!m.name.equals("func_152378_a") || !m.desc.equals("(Ljava/util/UUID;)Lnet/minecraft/entity/player/EntityPlayer;")) continue;
            InsnList head = new InsnList();
            LabelNode go = new LabelNode();
            head.add(new VarInsnNode(Opcodes.ALOAD, 0));
            head.add(new VarInsnNode(Opcodes.ALOAD, 1));
            head.add(new MethodInsnNode(Opcodes.INVOKESTATIC, HOOKS, "byUuid", "(Ljava/lang/Object;Ljava/util/UUID;)Ljava/lang/Object;", false));
            head.add(new InsnNode(Opcodes.DUP));
            head.add(new JumpInsnNode(Opcodes.IFNULL, go));
            head.add(new org.objectweb.asm.tree.TypeInsnNode(Opcodes.CHECKCAST, "net/minecraft/entity/player/EntityPlayer"));
            head.add(new InsnNode(Opcodes.ARETURN));
            head.add(go);
            head.add(new InsnNode(Opcodes.POP));
            m.instructions.insert(head);
        }
        return write(node);
    }

    /** `GuiNewChat.printChatMessage`: what the client's own code writes in its chat ({@link Hooks1710#clientSaid}). */
    private static byte[] clientChat(byte[] bytes) {
        ClassNode node = new ClassNode();
        new ClassReader(bytes).accept(node, 0);
        for (MethodNode m : node.methods) {
            if (!m.name.equals("func_146227_a") || !m.desc.equals("(Lnet/minecraft/util/IChatComponent;)V")) continue;
            InsnList head = new InsnList();
            head.add(new VarInsnNode(Opcodes.ALOAD, 1));
            head.add(new MethodInsnNode(Opcodes.INVOKESTATIC, HOOKS, "clientSaid", "(Ljava/lang/Object;)V", false));
            m.instructions.insert(head);
        }
        return write(node);
    }

    /** `new EntityFX(...)`: each particle made, of any mod's class, is known to {@link Particles1710}. */
    private static byte[] particles(byte[] bytes) {
        ClassNode node = new ClassNode();
        new ClassReader(bytes).accept(node, 0);
        for (MethodNode m : node.methods) {
            // The one with the place alone: the other calls it.
            if (!m.name.equals("<init>") || !m.desc.equals("(Lnet/minecraft/world/World;DDD)V")) continue;
            for (org.objectweb.asm.tree.AbstractInsnNode insn : m.instructions.toArray()) {
                if (insn.getOpcode() != Opcodes.RETURN) continue;
                InsnList tail = new InsnList();
                tail.add(new VarInsnNode(Opcodes.ALOAD, 0));
                tail.add(new MethodInsnNode(Opcodes.INVOKESTATIC, "dev/horizonlab/platform1710/Particles1710", "made", "(Ljava/lang/Object;)V", false));
                m.instructions.insertBefore(insn, tail);
            }
        }
        return write(node);
    }

    /** `EntityPlayerMP.addChatMessage`: what the mods' code tells the player ({@link Hooks1710#said}), whatever becomes of
     *  the packet on its way (the player's connection goes nowhere). */
    private static byte[] playerChat(byte[] bytes) {
        ClassNode node = new ClassNode();
        new ClassReader(bytes).accept(node, 0);
        for (MethodNode m : node.methods) {
            if (!m.name.equals("func_145747_a") || !m.desc.equals("(Lnet/minecraft/util/IChatComponent;)V")) continue;
            InsnList head = new InsnList();
            head.add(new VarInsnNode(Opcodes.ALOAD, 0));
            head.add(new VarInsnNode(Opcodes.ALOAD, 1));
            head.add(new MethodInsnNode(Opcodes.INVOKESTATIC, HOOKS, "said", "(Ljava/lang/Object;Ljava/lang/Object;)V", false));
            m.instructions.insert(head);
        }
        // And where it puts them ({@link World1710#sentTo}).
        for (MethodNode m : node.methods) {
            if (!m.name.equals("func_70634_a") || !m.desc.equals("(DDD)V")) continue;
            InsnList head = new InsnList();
            head.add(new VarInsnNode(Opcodes.ALOAD, 0));
            for (int at = 1; at < 7; at += 2) head.add(new VarInsnNode(Opcodes.DLOAD, at));
            head.add(new MethodInsnNode(Opcodes.INVOKESTATIC, HOOKS, "sentTo", "(Ljava/lang/Object;DDD)V", false));
            m.instructions.insert(head);
        }
        return write(node);
    }

    /** `SimpleNetworkWrapper.sendTo(message, player)`: what a mod's server tells one player ({@link Popups1710#sent}); the
     *  bridge's player has no client to show it. */
    private static byte[] modPackets(byte[] bytes) {
        ClassNode node = new ClassNode();
        new ClassReader(bytes).accept(node, 0);
        for (MethodNode m : node.methods) {
            if (!m.name.equals("sendTo") || Type.getArgumentTypes(m.desc).length != 2) continue;
            InsnList head = new InsnList();
            head.add(new VarInsnNode(Opcodes.ALOAD, 0));
            head.add(new VarInsnNode(Opcodes.ALOAD, 1));
            head.add(new VarInsnNode(Opcodes.ALOAD, 2));
            head.add(new MethodInsnNode(Opcodes.INVOKESTATIC, "dev/horizonlab/platform1710/Popups1710", "sent",
                    "(Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;)V", false));
            m.instructions.insert(head);
        }
        return write(node);
    }

    /** `WorldServer.tick` and `updateEntities`: a world Horizon is not in (or none while its game does not tick) stands
     *  still ({@link Hooks1710#idle}). */
    private static byte[] worldServer(byte[] bytes) {
        ClassNode node = new ClassNode();
        new ClassReader(bytes).accept(node, 0);
        for (MethodNode m : node.methods) {
            if (!(m.name.equals("func_72835_b") || m.name.equals("func_72939_s")) || !m.desc.equals("()V")) continue;
            InsnList head = new InsnList();
            LabelNode go = new LabelNode();
            head.add(new VarInsnNode(Opcodes.ALOAD, 0));
            head.add(new MethodInsnNode(Opcodes.INVOKESTATIC, HOOKS, "idle", "(Ljava/lang/Object;)Z", false));
            head.add(new JumpInsnNode(Opcodes.IFEQ, go));
            head.add(new InsnNode(Opcodes.RETURN));
            head.add(go);
            m.instructions.insert(head);
        }
        return write(node);
    }

    /** `SoundManager.playSound` and `playDelayedSound`: the hidden client plays nothing (Horizon plays what the mods' code
     *  did, heard from the server's worlds); its own world's sounds (a slime hitting its player) are no one's to hear. */
    private static byte[] silent(byte[] bytes) {
        ClassNode node = new ClassNode();
        new ClassReader(bytes).accept(node, 0);
        for (MethodNode m : node.methods) {
            if (!(m.name.equals("func_148611_c") || m.name.equals("func_148599_a")) || !m.desc.endsWith(")V")) continue;
            InsnList head = new InsnList();
            head.add(new InsnNode(Opcodes.RETURN));
            m.instructions.insert(head);
        }
        return write(node);
    }

    /** `Frustrum.isBoundingBoxInFrustum` (and the box test): while a model is read, everything is in view (a renderer that
     *  culls itself, as LOTR's banners do, draws at the origin of no camera). */
    private static byte[] frustum(byte[] bytes) {
        ClassNode node = new ClassNode();
        new ClassReader(bytes).accept(node, 0);
        for (MethodNode m : node.methods) {
            if (!(m.name.equals("func_78546_a") || m.name.equals("func_78548_b")) || !m.desc.endsWith(")Z")) continue;
            InsnList head = new InsnList();
            LabelNode go = new LabelNode();
            head.add(new MethodInsnNode(Opcodes.INVOKESTATIC, HOOKS, "capturing", "()Z", false));
            head.add(new JumpInsnNode(Opcodes.IFEQ, go));
            head.add(new InsnNode(Opcodes.ICONST_1));
            head.add(new InsnNode(Opcodes.IRETURN));
            head.add(go);
            m.instructions.insert(head);
        }
        return write(node);
    }

    /** `TextureManager.bindTexture(location)`: the texture a model's next parts are drawn with ({@link Hooks1710#bound}). */
    private static byte[] textureManager(byte[] bytes) {
        ClassNode node = new ClassNode();
        new ClassReader(bytes).accept(node, 0);
        for (MethodNode m : node.methods) {
            if (!m.name.equals("func_110577_a") || !m.desc.equals("(Lnet/minecraft/util/ResourceLocation;)V")) continue;
            InsnList head = new InsnList();
            head.add(new VarInsnNode(Opcodes.ALOAD, 1));
            head.add(new MethodInsnNode(Opcodes.INVOKESTATIC, HOOKS, "bound", "(Ljava/lang/Object;)V", false));
            m.instructions.insert(head);
        }
        return write(node);
    }

    /**
     * `MinecraftServer.run`: the wait between two ticks is spent doing what the game asked of the server thread
     * ({@link Hooks1710#sleep}), so a request is answered when it is made, not a tick later.
     */
    private static byte[] server(byte[] bytes) {
        ClassNode node = new ClassNode();
        new ClassReader(bytes).accept(node, 0);
        for (MethodNode m : node.methods) {
            if (!m.name.equals("run") || !m.desc.equals("()V")) continue;
            for (org.objectweb.asm.tree.AbstractInsnNode insn : m.instructions.toArray()) {
                if (insn instanceof MethodInsnNode call && call.getOpcode() == Opcodes.INVOKESTATIC
                        && call.owner.equals("java/lang/Thread") && call.name.equals("sleep") && call.desc.equals("(J)V")) {
                    call.owner = HOOKS;
                    call.name = "sleep";
                } else if (insn instanceof MethodInsnNode call && call.getOpcode() == Opcodes.INVOKESTATIC
                        && call.name.equals("func_130071_aq") && call.desc.equals("()J")) {
                    call.owner = HOOKS;
                    call.name = "clock";
                }
            }
        }
        return write(node);
    }

    /** `Minecraft`'s frame limiter (`Display.sync`) waits for a frame of use instead ({@link Hooks1710#frame}). */
    private static byte[] minecraft(byte[] bytes) {
        ClassNode node = new ClassNode();
        new ClassReader(bytes).accept(node, 0);
        for (MethodNode m : node.methods) {
            for (org.objectweb.asm.tree.AbstractInsnNode insn : m.instructions.toArray()) {
                if (insn instanceof MethodInsnNode call && call.getOpcode() == Opcodes.INVOKESTATIC
                        && call.owner.endsWith("/opengl/Display") && call.name.equals("sync") && call.desc.equals("(I)V")) {
                    call.owner = HOOKS;
                    call.name = "frame";
                }
            }
        }
        return write(node);
    }

    /** `Chunk.func_150804_b` (its tick): the first light of a new chunk a few milliseconds a tick ({@link Hooks1710#light}). */
    private static byte[] chunk(byte[] bytes) {
        ClassNode node = new ClassNode();
        new ClassReader(bytes).accept(node, 0);
        for (MethodNode m : node.methods) {
            // A block set, or its metadata: said when Horizon has a copy of the chunk already (`World1710.placed`).
            if (m.name.equals("func_150807_a") && m.desc.equals("(IIILnet/minecraft/block/Block;I)Z") || m.name.equals("func_76589_b") && m.desc.equals("(IIII)Z")) {
                InsnList head = new InsnList();
                head.add(new VarInsnNode(Opcodes.ALOAD, 0));
                for (int i = 1; i <= 3; i++) head.add(new VarInsnNode(Opcodes.ILOAD, i));
                head.add(new MethodInsnNode(Opcodes.INVOKESTATIC, HOOKS, "placed", "(Ljava/lang/Object;III)V", false));
                m.instructions.insert(head);
            }
            if (!m.name.equals("func_150804_b") || !m.desc.equals("(Z)V")) continue;
            for (org.objectweb.asm.tree.AbstractInsnNode insn : m.instructions.toArray()) {
                if (insn instanceof MethodInsnNode call && call.name.equals("func_150809_p") && call.desc.equals("()V")) {
                    m.instructions.set(insn, new MethodInsnNode(Opcodes.INVOKESTATIC, HOOKS, "light", "(Ljava/lang/Object;)V", false));
                }
            }
        }
        return write(node);
    }

    /** The method does nothing. */
    private static byte[] empty(byte[] bytes, String name, String desc) {
        ClassNode node = new ClassNode();
        new ClassReader(bytes).accept(node, 0);
        for (MethodNode m : node.methods) {
            if (m.name.equals(name) && m.desc.equals(desc)) m.instructions.insert(new InsnNode(Opcodes.RETURN));
        }
        return write(node);
    }

    private static byte[] teleporter(byte[] bytes) {
        ClassNode node = new ClassNode();
        new ClassReader(bytes).accept(node, 0);
        for (MethodNode m : node.methods) {
            if (m.name.startsWith("<") || (m.access & Opcodes.ACC_STATIC) != 0) continue;
            Type[] args = Type.getArgumentTypes(m.desc);
            if (args.length == 0 || !args[0].getInternalName().equals("net/minecraft/entity/Entity")) continue;
            Type back = Type.getReturnType(m.desc);
            if (back != Type.VOID_TYPE && back != Type.BOOLEAN_TYPE) continue;
            InsnList head = new InsnList();
            LabelNode go = new LabelNode();
            head.add(new MethodInsnNode(Opcodes.INVOKESTATIC, HOOKS, "quiet", "()Z", false));
            head.add(new JumpInsnNode(Opcodes.IFEQ, go));
            if (back == Type.BOOLEAN_TYPE) {
                head.add(new InsnNode(Opcodes.ICONST_1));
                head.add(new InsnNode(Opcodes.IRETURN));
            } else {
                head.add(new InsnNode(Opcodes.RETURN));
            }
            head.add(go);
            m.instructions.insert(head);
        }
        return write(node);
    }
}
