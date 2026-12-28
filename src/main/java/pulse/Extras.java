package pulse;

import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.fabric.api.client.message.v1.ClientReceiveMessageEvents;
import net.fabricmc.fabric.api.client.rendering.v1.WorldRenderContext;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.font.TextRenderer;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.client.render.LightmapTextureManager;
import net.minecraft.client.render.RenderLayer;
import net.minecraft.client.render.VertexConsumer;
import net.minecraft.client.util.InputUtil;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EquipmentSlot;
import net.minecraft.entity.ItemEntity;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.decoration.ArmorStandEntity;
import net.minecraft.entity.decoration.DisplayEntity;
import net.minecraft.entity.projectile.ProjectileEntity;
import net.minecraft.sound.SoundEvents;
import net.minecraft.text.Text;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
import org.joml.Matrix4f;
import org.lwjgl.glfw.GLFW;
import java.util.*;
import java.util.regex.Pattern;

/** Поиск фруктов и дополнительные функции. Всё видно только на этом клиенте. */
public class Extras {
    private record Mark(String name, Vec3d pos, long born) {}
    private record Dot(Vec3d pos, long time) {}
    private record Burst(Vec3d pos, long born) {}

    private static final Map<UUID, Mark> fruits = new LinkedHashMap<>();
    private static final ArrayDeque<String> history = new ArrayDeque<>();
    private static final Map<UUID, Long> attacked = new HashMap<>();
    private static final Map<UUID, Deque<Dot>> arrows = new HashMap<>();
    private static final List<Burst> bursts = new ArrayList<>();
    private static final Pattern COORDS = Pattern.compile("(?<![\\d:])(-?\\d{1,7})[ ,;/]+(-?\\d{1,3})[ ,;/]+(-?\\d{1,7})(?![\\d:])");
    private static final Pattern FRUIT = Pattern.compile("(?iu)(фрукт|fruit|но ми|no mi)");
    private static final Set<String> known = new HashSet<>();
    private static KeyBinding learnKey;
    private static Mark chatMark, deathMark;
    private static Object world;
    private static boolean wasDead, duraWarned, foodWarned;
    private static long stopStart = -1, stopSaved;
    private static KeyBinding copy, stopwatch;

    static void init() {
        learnKey = KeyBindingHelper.registerKeyBinding(new KeyBinding("Запомнить фрукт", InputUtil.Type.KEYSYM, GLFW.GLFW_KEY_K, "HealVisuals"));
        try { known.addAll(java.nio.file.Files.readAllLines(knownFile())); } catch (Exception ignored) {}
        copy = KeyBindingHelper.registerKeyBinding(new KeyBinding("Копировать координаты", InputUtil.Type.KEYSYM, GLFW.GLFW_KEY_H, "HealVisuals"));
        stopwatch = KeyBindingHelper.registerKeyBinding(new KeyBinding("Секундомер", InputUtil.Type.KEYSYM, GLFW.GLFW_KEY_J, "HealVisuals"));
        ClientReceiveMessageEvents.GAME.register((msg, overlay) -> { if (!overlay) chat(msg.getString()); });
        ClientReceiveMessageEvents.CHAT.register((msg, signed, sender, params, time) -> chat(msg.getString()));
    }

    private static void chat(String raw) {
        if (!Config.Mod.CHATPOS.on) return;
        var m = COORDS.matcher(raw.replaceAll("§.", ""));
        if (!m.find()) return;
        int x = Integer.parseInt(m.group(1)), y = Integer.parseInt(m.group(2)), z = Integer.parseInt(m.group(3));
        chatMark = new Mark("Из чата", new Vec3d(x + 0.5, y, z + 0.5), System.currentTimeMillis());
    }

    static void attacked(Entity e) { attacked.put(e.getUuid(), System.currentTimeMillis()); }

    /** Отпечаток головы: текстура, а если её нет, название. Для других предметов null. */
    private static String signature(net.minecraft.item.ItemStack stack) {
        if (!stack.isOf(net.minecraft.item.Items.PLAYER_HEAD)) return null;
        var profile = stack.get(net.minecraft.component.DataComponentTypes.PROFILE);
        if (profile != null) for (var prop : profile.properties().get("textures")) return prop.value();
        String name = stack.getName().getString();
        // безымянную голову без текстуры запоминать нельзя: совпадут все такие
        return stack.contains(net.minecraft.component.DataComponentTypes.CUSTOM_NAME) ? "name:" + name : null;
    }

    private static java.nio.file.Path knownFile() {
        return net.fabricmc.loader.api.FabricLoader.getInstance().getConfigDir().resolve("healvisuals-fruits.txt");
    }

    /** Клавиша K: запомнить голову в руке, а если в руке не голова, то ближайшую рядом. */
    private static void learn(MinecraftClient mc) {
        var p = mc.player;
        String sign = signature(p.getMainHandStack());
        if (sign == null) {
            double best = 16;
            for (var e : mc.world.getEntities()) {
                net.minecraft.item.ItemStack st = null;
                if (e instanceof ItemEntity item) st = item.getStack();
                else if (e instanceof DisplayEntity.ItemDisplayEntity d) st = d.getStackReference(0).get();
                else if (e instanceof ArmorStandEntity stand) st = stand.getEquippedStack(EquipmentSlot.HEAD);
                if (st == null || e.squaredDistanceTo(p) >= best) continue;
                String found = signature(st);
                if (found != null) { sign = found; best = e.squaredDistanceTo(p); }
            }
        }
        if (sign == null) {
            p.sendMessage(Text.literal("§cВозьми фрукт в руку или подойди к нему"), true);
            return;
        }
        boolean added = known.add(sign);
        if (!added) known.remove(sign);
        try { java.nio.file.Files.write(knownFile(), known); } catch (Exception ignored) {}
        p.sendMessage(Text.literal(added ? "§aФрукт запомнен" : "§eФрукт забыт"), true);
    }

    private static String fruitName(Entity e) {
        net.minecraft.item.ItemStack stack = null;
        if (e instanceof ItemEntity item) stack = item.getStack();
        else if (e instanceof DisplayEntity.ItemDisplayEntity d) stack = d.getStackReference(0).get();
        else if (e instanceof ArmorStandEntity stand) stack = stand.getEquippedStack(EquipmentSlot.HEAD);

        String name = e.hasCustomName() ? e.getName().getString() : "";
        if (stack != null && !stack.isEmpty()) name = name + " " + stack.getName().getString();
        name = name.trim();

        if (FRUIT.matcher(name).find()) return name;
        if (stack != null && stack.isOf(net.minecraft.item.Items.PLAYER_HEAD)) return name;
        return null;
    }

    static void tick(MinecraftClient mc) {
        var p = mc.player;
        long now = System.currentTimeMillis();
        if (world != mc.world) {
            world = mc.world;
            fruits.clear(); arrows.clear(); bursts.clear(); attacked.clear(); chatMark = null;
        }

        while (learnKey.wasPressed()) learn(mc);
        while (copy.wasPressed()) if (Config.Mod.COPYPOS.on) {
            String s = p.getBlockX() + " " + p.getBlockY() + " " + p.getBlockZ();
            mc.keyboard.setClipboard(s);
            p.sendMessage(Text.literal("Скопировано: " + s), true);
        }
        while (stopwatch.wasPressed()) if (Config.Mod.STOPWATCH.on) {
            if (stopStart >= 0) { stopSaved = now - stopStart; stopStart = -1; }
            else { stopStart = now; stopSaved = 0; }
        }

        boolean dead = p.getHealth() <= 0;
        if (dead && !wasDead && Config.Mod.DEATH.on) {
            deathMark = new Mark("Смерть", p.getPos(), now);
            p.sendMessage(Text.literal("§cМесто смерти: " + p.getBlockX() + " " + p.getBlockY() + " " + p.getBlockZ()), false);
        }
        wasDead = dead;
        if (deathMark != null && !dead && now - deathMark.born > 5000 && p.getPos().distanceTo(deathMark.pos) < 4) deathMark = null;
        if (chatMark != null && (now - chatMark.born > 300_000 || p.getPos().distanceTo(chatMark.pos) < 4)) chatMark = null;

        Set<UUID> present = new HashSet<>();
        Set<UUID> flying = new HashSet<>();
        for (var e : mc.world.getEntities()) {
            if (Config.Mod.FRUIT.on) {
                String name = fruitName(e);
                if (name != null) {
                    present.add(e.getUuid());
                    Mark old = fruits.put(e.getUuid(), new Mark(name, e.getPos(), now));
                    if (old == null) {
                        int x = e.getBlockX(), y = e.getBlockY(), z = e.getBlockZ();
                        p.sendMessage(Text.literal("§6Фрукт: §f" + name + " §7(" + x + " " + y + " " + z + ", " + (int) p.distanceTo(e) + " блоков)"), false);
                        p.playSound(SoundEvents.ENTITY_PLAYER_LEVELUP, 1f, 1f);
                        history.addFirst(name + " (" + x + " " + y + " " + z + ")");
                        while (history.size() > 4) history.removeLast();
                    }
                }
            }
            if (Config.Mod.ARROWS.on && e instanceof ProjectileEntity && e.squaredDistanceTo(p) < 64 * 64) {
                var path = arrows.computeIfAbsent(e.getUuid(), k -> new ArrayDeque<>());
                flying.add(e.getUuid());
                if (path.isEmpty() || path.peekFirst().pos.squaredDistanceTo(e.getPos()) > 0.01) path.addFirst(new Dot(e.getPos(), now));
            }
            if (Config.Mod.KILLFX.on && e instanceof LivingEntity l && l.getHealth() <= 0) {
                Long t = attacked.remove(l.getUuid());
                if (t != null && now - t < 5000) bursts.add(new Burst(l.getPos(), now));
            }
        }
        // фрукт пропал, а мы рядом: его подобрали. Далеко: оставляем метку на 10 минут
        fruits.entrySet().removeIf(f -> !Config.Mod.FRUIT.on || !present.contains(f.getKey())
                && (p.getPos().distanceTo(f.getValue().pos) < 24 || now - f.getValue().born > 600_000));
        arrows.values().forEach(path -> { while (!path.isEmpty() && now - path.peekLast().time > 900) path.removeLast(); });
        arrows.entrySet().removeIf(a -> a.getValue().isEmpty() && !flying.contains(a.getKey()));
        attacked.values().removeIf(t -> now - t > 5000);

        boolean low = false;
        for (var slot : new EquipmentSlot[]{EquipmentSlot.MAINHAND, EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS, EquipmentSlot.FEET}) {
            var st = p.getEquippedStack(slot);
            if (st.isDamageable() && st.getMaxDamage() - st.getDamage() <= st.getMaxDamage() / 10) low = true;
        }
        if (Config.Mod.DURA.on && low && !duraWarned) {
            p.sendMessage(Text.literal("§cПредмет скоро сломается!"), true);
            p.playSound(SoundEvents.ENTITY_EXPERIENCE_ORB_PICKUP, 1f, 0.5f);
        }
        duraWarned = low;
        boolean hungry = p.getHungerManager().getFoodLevel() <= 6;
        if (Config.Mod.FOOD.on && hungry && !foodWarned) p.sendMessage(Text.literal("§eПора поесть!"), true);
        foodWarned = hungry;
    }

    static void render(WorldRenderContext c, MinecraftClient mc, MatrixStack ms, float td) {
        var p = mc.player;
        Vec3d cam = c.camera().getPos();
        long now = System.currentTimeMillis();
        ms.push();
        ms.translate(-cam.x, -cam.y, -cam.z);
        Matrix4f m = ms.peek().getPositionMatrix();
        VertexConsumer v = c.consumers().getBuffer(RenderLayer.getDebugQuads());

        if (Config.Mod.FRUIT.on) for (var f : fruits.values()) {
            Vec3d a = f.pos, top = a.add(0, 30, 0);
            int col = 0x70FFB020;
            quad(v, m, a.add(-0.1, 0, 0), a.add(0.1, 0, 0), top.add(0.1, 0, 0), top.add(-0.1, 0, 0), col);
            quad(v, m, a.add(0, 0, -0.1), a.add(0, 0, 0.1), top.add(0, 0, 0.1), top.add(0, 0, -0.1), col);
        }
        if (Config.Mod.BLOCKBOX.on && mc.crosshairTarget instanceof BlockHitResult hit && hit.getType() == HitResult.Type.BLOCK) {
            var b = hit.getBlockPos();
            box(v, m, b.getX() - 0.003, b.getY() - 0.003, b.getZ() - 0.003, 1.006, Config.flow(0, 60));
        }
        if (Config.Mod.REACH.on) ring(v, m, p.getLerpedPos(td).add(0, 0.05, 0), 3.0, 0.06, 150);
        if (Config.Mod.ARROWS.on) for (var path : arrows.values()) {
            Dot prev = null;
            for (var d : path) {
                if (prev != null) {
                    int col = Config.flow(0, (int) (200 * Math.max(0, 1 - (now - d.time) / 900f)));
                    quad(v, m, prev.pos.add(0, 0.05, 0), d.pos.add(0, 0.05, 0), d.pos.add(0, -0.05, 0), prev.pos.add(0, -0.05, 0), col);
                }
                prev = d;
            }
        }
        for (var it = bursts.iterator(); it.hasNext();) {
            var b = it.next();
            float t = (now - b.born) / 1200f;
            if (t >= 1) { it.remove(); continue; }
            for (int i = 0; i < 4; i++) ring(v, m, b.pos.add(0, t * 2.5 + i * 0.3, 0), 0.3 + t * 0.9, 0.08, (int) (220 * (1 - t)));
        }
        ms.pop();

        if (Config.Mod.FRUIT.on) for (var f : fruits.values()) label(c, mc, ms, f.pos.add(0, 1.2, 0), "◆ " + f.name, 0xFFFFB020);
        if (Config.Mod.DEATH.on && deathMark != null) label(c, mc, ms, deathMark.pos.add(0, 1.5, 0), "✖ Смерть", 0xFFFF5566);
        if (Config.Mod.CHATPOS.on && chatMark != null) label(c, mc, ms, chatMark.pos.add(0, 1.5, 0), "● " + chatMark.name, 0xFF66DDFF);
        if (Config.Mod.BOSSMARK.on) for (var e : mc.world.getEntities())
            if (e instanceof LivingEntity l && l != p && !l.isPlayer() && !(l instanceof ArmorStandEntity) && l.isAlive()
                    && !l.isInvisibleTo(p) && l.getMaxHealth() >= 40)
                label(c, mc, ms, l.getLerpedPos(td).add(0, l.getHeight() + 1.4, 0), "☠ " + l.getName().getString(), 0xFFFF7744);
    }

    /** Метка, видимая сквозь стены, с расстоянием в блоках. */
    private static void label(WorldRenderContext c, MinecraftClient mc, MatrixStack ms, Vec3d at, String name, int color) {
        Vec3d d = at.subtract(c.camera().getPos());
        double dist = d.length();
        if (dist > 12) d = d.multiply(12 / dist);
        ms.push();
        ms.translate(d.x, d.y, d.z);
        ms.multiply(c.camera().getRotation());
        ms.scale(0.03f, -0.03f, 0.03f);
        String s = name + "  " + (int) dist + " бл.";
        mc.textRenderer.draw(s, -mc.textRenderer.getWidth(s) / 2f, 0, color, false, ms.peek().getPositionMatrix(), c.consumers(),
                TextRenderer.TextLayerType.SEE_THROUGH, 0x80000000, LightmapTextureManager.MAX_LIGHT_COORDINATE);
        ms.pop();
    }

    private static int row(DrawContext g, MinecraftClient mc, String s, int y) {
        int w = mc.textRenderer.getWidth(s) + 12, x = g.getScaledWindowWidth() / 2;
        Hud.round(g, x - w / 2, y, w, 14, 4, 0x90101018);
        g.drawCenteredTextWithShadow(mc.textRenderer, s, x, y + 3, 0xFFFFFFFF);
        return y + 16;
    }

    private static String arrow(MinecraftClient mc, Vec3d to) {
        var p = mc.player;
        double rel = MathHelper.wrapDegrees(Math.toDegrees(Math.atan2(-(to.x - p.getX()), to.z - p.getZ())) - p.getYaw());
        return Math.abs(rel) < 30 ? "↑" : Math.abs(rel) > 150 ? "↓" : rel > 0 ? "→" : "←";
    }

    static void hud(DrawContext g, MinecraftClient mc) {
        var p = mc.player;
        int y = g.getScaledWindowHeight() / 2 + 60;
        if (Config.Mod.FRUIT.on) {
            var near = fruits.values().stream().sorted(Comparator.comparingDouble(f -> p.getPos().distanceTo(f.pos))).limit(3).toList();
            for (var f : near) y = row(g, mc, "§6" + arrow(mc, f.pos) + " " + f.name + ": " + (int) p.getPos().distanceTo(f.pos) + " бл.", y);
        }
        if (Config.Mod.DEATH.on && deathMark != null)
            y = row(g, mc, "§c" + arrow(mc, deathMark.pos) + " Смерть: " + (int) p.getPos().distanceTo(deathMark.pos) + " бл.", y);
        if (Config.Mod.STOPWATCH.on && (stopStart >= 0 || stopSaved > 0)) {
            long t = stopStart >= 0 ? System.currentTimeMillis() - stopStart : stopSaved;
            row(g, mc, String.format("%d:%02d.%d", t / 60000, t / 1000 % 60, t / 100 % 10), y);
        }
        int left = 90;
        if (Config.Mod.FRUITLOG.on) for (var s : history) {
            g.drawText(mc.textRenderer, "§6" + s, 66, left, 0xFFFFFFFF, true);
            left += 11;
        }
        if (Config.Mod.NEARBY.on) {
            var players = mc.world.getPlayers().stream().filter(o -> o != p && !o.isInvisibleTo(p) && p.canSee(o))
                    .sorted(Comparator.comparingDouble(p::distanceTo)).limit(4).toList();
            for (var o : players) {
                g.drawText(mc.textRenderer, o.getName().getString() + " " + (int) p.distanceTo(o) + " бл.", 66, left, 0xFFAADDFF, true);
                left += 11;
            }
        }
    }

    private static void ring(VertexConsumer v, Matrix4f m, Vec3d c, double r, double w, int alpha) {
        for (int i = 0; i < 64; i++) {
            double a = i / 64.0 * Math.PI * 2, b = (i + 1) / 64.0 * Math.PI * 2;
            quad(v, m, c.add(Math.cos(a) * (r - w), 0, Math.sin(a) * (r - w)), c.add(Math.cos(b) * (r - w), 0, Math.sin(b) * (r - w)),
                    c.add(Math.cos(b) * r, 0, Math.sin(b) * r), c.add(Math.cos(a) * r, 0, Math.sin(a) * r), Config.flow(i / 64f, alpha));
        }
    }

    private static void box(VertexConsumer v, Matrix4f m, double x, double y, double z, double s, int col) {
        Vec3d a = new Vec3d(x, y, z), b = a.add(s, 0, 0), c = a.add(s, 0, s), d = a.add(0, 0, s), up = new Vec3d(0, s, 0);
        quad(v, m, a, b, c, d, col);
        quad(v, m, a.add(up), b.add(up), c.add(up), d.add(up), col);
        quad(v, m, a, b, b.add(up), a.add(up), col);
        quad(v, m, b, c, c.add(up), b.add(up), col);
        quad(v, m, c, d, d.add(up), c.add(up), col);
        quad(v, m, d, a, a.add(up), d.add(up), col);
    }

    private static void quad(VertexConsumer v, Matrix4f m, Vec3d a, Vec3d b, Vec3d c, Vec3d d, int col) {
        for (var p : new Vec3d[]{a, b, c, d}) v.vertex(m, (float) p.x, (float) p.y, (float) p.z).color(col);
    }
}
