package net.modhelper;

import com.google.gson.GsonBuilder;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.fabric.api.client.message.v1.ClientReceiveMessageEvents;
import net.fabricmc.fabric.api.client.message.v1.ClientSendMessageEvents;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.client.util.InputUtil;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.util.Identifier;
import org.lwjgl.glfw.GLFW;

import java.nio.file.*;
import java.util.*;
import java.util.regex.*;

public class ModHelper implements ClientModInitializer {
    static class Config {
        // Команды без "/". Подгоните под плагин наказаний сервера.
        String mute21 = "mute {nick} 1h 2.1";
        String mute22 = "mute {nick} 1d 2.2";
        String mute23 = "muteip {nick} 7d 2.3";
        String ban31 = "ban {nick} 3.1";
        String spec = "spec {nick}";
        // Формат строки чата: группы nick и msg
        String chatRegex = "^.*?(?<![A-Za-z0-9_])(?<nick>[A-Za-z0-9_]{3,16})\\s*(?:»|:|>|→|➥)\\s*(?<msg>.+)$";
        List<String> threats = List.of("сдеанон", "задеанон", "сватну", "вычислю по айпи", "найду тебя", "скинь деньги или", "плати или");
        List<String> ethnic = new ArrayList<>(); // добавьте свои слова
        List<String> targets = List.of("сервер", "серв", "проект", "фангриф", "fungrief", "админ", "модер", "мать", "мамк", "родител", "родных");
        List<String> insults = List.of("говно", "дерьмо", "помойк", "параша", "днище", "отстой", "даун", "дебил", "идиот", "тупой", "тупые", "сосать", "шлюх");
        List<String> allowedLinks = List.of("fungrief");
    }

    static class Alert {
        final String text, command, nick;
        final boolean help;
        final long created = System.currentTimeMillis();
        Alert(String text, String command, String nick, boolean help) {
            this.text = text; this.command = command; this.nick = nick; this.help = help;
        }
    }

    static class Track {
        double x, y, z, speedSum, score;
        float yaw;
        int ticks, air;
        boolean seen;
        final Map<UUID, Integer> hurt = new HashMap<>();
    }

    private static final Pattern HELP = Pattern.compile("(?<![\\p{L}])(spek|spec|спек|спэк)(?![\\p{L}])");
    private static final Pattern LINK = Pattern.compile(
        "(\\b\\d{1,3}(\\.\\d{1,3}){3}\\b|[a-zа-я0-9-]{2,}\\.(ru|net|com|org|su|fun|me|gg|pro|xyz|рф)(?![a-zа-я])|t\\.me/|discord\\.gg/)\\S*");

    private Config cfg = new Config();
    private Pattern chat;
    private final Deque<Alert> alerts = new ArrayDeque<>();
    private Alert shown;
    private long shownAt, banArmedAt;
    private String target;
    private Track track = new Track();
    private String lastLine = "";
    private long lastLineAt;

    @Override
    public void onInitializeClient() {
        load();
        KeyBinding.Category category = KeyBinding.Category.create(Identifier.of("modhelper", "main"));
        KeyBinding act = KeyBindingHelper.registerKeyBinding(new KeyBinding("key.modhelper.act", InputUtil.Type.KEYSYM, GLFW.GLFW_KEY_P, category));
        KeyBinding skip = KeyBindingHelper.registerKeyBinding(new KeyBinding("key.modhelper.skip", InputUtil.Type.KEYSYM, GLFW.GLFW_KEY_O, category));
        ClientReceiveMessageEvents.GAME.register((message, overlay) -> { if (!overlay) onLine(message.getString(), null); });
        ClientReceiveMessageEvents.CHAT.register((message, signed, sender, params, time) ->
            onLine(message.getString(), sender == null ? null : sender.name()));
        ClientSendMessageEvents.COMMAND.register(cmd -> {
            String[] p = cmd.split(" ");
            if (p.length > 1 && p[0].equalsIgnoreCase("spec")) setTarget(p[1]);
        });
        ClientTickEvents.END_CLIENT_TICK.register(mc -> {
            if (mc.player == null || mc.world == null) { alerts.clear(); target = null; return; }
            long now = System.currentTimeMillis();
            alerts.removeIf(a -> now - a.created > 30_000);
            Alert head = alerts.peekFirst();
            if (head != shown) { shown = head; shownAt = now; banArmedAt = 0; }
            watch(mc);
            while (act.wasPressed()) press(mc, now);
            while (skip.wasPressed()) {
                if (shown != null) { alerts.remove(shown); shown = null; }
                else target = null;
            }
        });
        HudElementRegistry.addLast(Identifier.of("modhelper", "hud"), (ctx, tick) -> draw(ctx));
    }

    private void load() {
        Path file = FabricLoader.getInstance().getConfigDir().resolve("modhelper.json");
        var gson = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();
        try {
            if (Files.exists(file)) cfg = gson.fromJson(Files.readString(file), Config.class);
            else Files.writeString(file, gson.toJson(cfg));
        } catch (Exception e) {
            System.err.println("ModHelper config: " + e);
        }
        chat = Pattern.compile(cfg.chatRegex);
    }

    private void onLine(String raw, String sender) {
        MinecraftClient mc = MinecraftClient.getInstance();
        if (mc.player == null) return;
        String line = raw.replaceAll("§.", "").trim();
        long now = System.currentTimeMillis();
        if (line.equals(lastLine) && now - lastLineAt < 500) return;
        lastLine = line; lastLineAt = now;

        String nick, msg;
        Matcher m = chat.matcher(line);
        if (m.matches()) { nick = m.group("nick"); msg = m.group("msg"); }
        else if (sender != null) { nick = sender; msg = line; }
        else return;
        if (nick.equalsIgnoreCase(mc.player.getGameProfile().name())) return;

        String s = msg.toLowerCase(Locale.ROOT).replace('ё', 'е');
        if (HELP.matcher(s).find())
            add("Игрок " + nick + " просит помощи от модерации", cfg.spec, nick, true);
        if (has(s, cfg.threats) || has(s, cfg.ethnic))
            add(nick + ": 2.1 угрозы/рознь, мут 1ч", cfg.mute21, nick, false);
        else if (has(s, cfg.targets) && has(s, cfg.insults))
            add(nick + ": 2.2 оскорбление, мут 1д", cfg.mute22, nick, false);
        Matcher link = LINK.matcher(s);
        while (link.find()) {
            if (!has(link.group(), cfg.allowedLinks)) {
                add(nick + ": 2.3 реклама, мут 7д по IP", cfg.mute23, nick, false);
                break;
            }
        }
    }

    private static boolean has(String s, List<String> words) {
        return words.stream().anyMatch(s::contains);
    }

    private void add(String text, String command, String nick, boolean help) {
        if (alerts.stream().noneMatch(a -> a.text.equals(text)) && alerts.size() < 10)
            alerts.add(new Alert(text, command, nick, help));
    }

    private void setTarget(String nick) {
        if (!nick.equalsIgnoreCase(target)) { target = nick; track = new Track(); banArmedAt = 0; }
    }

    private void press(MinecraftClient mc, long now) {
        if (shown != null) {
            if (now - shownAt < 700) return; // защита от нажатия по только что сменившейся подсказке
            if (shown.help) setTarget(shown.nick);
            mc.player.networkHandler.sendChatCommand(shown.command.replace("{nick}", shown.nick));
            alerts.remove(shown);
            shown = null;
        } else if (target != null && track.score >= 70) {
            if (now - banArmedAt < 3000) {
                mc.player.networkHandler.sendChatCommand(cfg.ban31.replace("{nick}", target));
                target = null;
            } else banArmedAt = now;
        }
    }

    // Эвристика по тому, что видит клиент. Это НЕ доказательство читов.
    private void watch(MinecraftClient mc) {
        if (target == null) return;
        PlayerEntity p = null;
        for (PlayerEntity e : mc.world.getPlayers())
            if (e.getName().getString().equalsIgnoreCase(target)) p = e;
        if (p == null) { track.seen = false; return; }
        Track t = track;
        double dx = p.getX() - t.x, dy = p.getY() - t.y, dz = p.getZ() - t.z;
        double h = Math.hypot(dx, dz);
        boolean excluded = p.isGliding() || p.hasVehicle() || p.isCreative() || p.isSpectator()
            || p.isTouchingWater() || p.isClimbing();
        if (t.seen && !excluded && h < 5) {
            t.speedSum += h;
            if (++t.ticks == 20) {
                if (t.speedSum / 20 > 0.75) t.score += 8;
                t.ticks = 0; t.speedSum = 0;
            }
            boolean floating = !p.isOnGround() && Math.abs(dy) < 0.01
                && mc.world.getBlockState(p.getBlockPos().down()).isAir()
                && mc.world.getBlockState(p.getBlockPos().down(2)).isAir();
            t.air = floating ? t.air + 1 : 0;
            if (t.air > 30) { t.score += 15; t.air = 0; }
        }
        for (PlayerEntity v : mc.world.getPlayers()) {
            if (v == p || v == mc.player) continue;
            int before = t.hurt.getOrDefault(v.getUuid(), 0);
            t.hurt.put(v.getUuid(), v.hurtTime);
            if (v.hurtTime > before && p.handSwinging) {
                double reach = Math.sqrt(v.getBoundingBox().squaredMagnitude(p.getEyePos()));
                if (reach > 3.6 && reach < 6) t.score += 12;
                float turn = Math.abs(net.minecraft.util.math.MathHelper.wrapDegrees(p.getYaw() - t.yaw));
                if (reach < 6 && turn > 100) t.score += 6;
            }
        }
        t.x = p.getX(); t.y = p.getY(); t.z = p.getZ(); t.yaw = p.getYaw(); t.seen = true;
        t.score = Math.max(0, Math.min(100, t.score - 0.01));
    }

    private void draw(DrawContext ctx) {
        MinecraftClient mc = MinecraftClient.getInstance();
        if (mc.options.hudHidden) return;
        int y = 6;
        if (shown != null) {
            y = line(ctx, shown.text, shown.help ? 0x55FFFF : 0xFF5555, y);
            y = line(ctx, "[P] " + (shown.help ? "спек" : "мут") + "  [O] пропустить  (в очереди: " + alerts.size() + ")", 0xFFFFFF, y);
        }
        if (target != null) {
            int chance = (int) track.score;
            y = line(ctx, "Подозрение на читы " + target + ": " + chance + "%", chance >= 70 ? 0xFF5555 : 0xFFFF55, y);
            if (chance >= 70 && shown == null)
                line(ctx, System.currentTimeMillis() - banArmedAt < 3000 ? "Нажмите P ещё раз: БАН 3.1" : "Проверьте сами! [P] ×2 = бан", 0xFFFFFF, y);
        }
    }

    private int line(DrawContext ctx, String s, int color, int y) {
        var font = MinecraftClient.getInstance().textRenderer;
        int x = ctx.getScaledWindowWidth() - font.getWidth(s) - 6;
        ctx.fill(x - 3, y - 2, x + font.getWidth(s) + 3, y + 10, 0x90000000);
        ctx.drawTextWithShadow(font, s, x, y, 0xFF000000 | color);
        return y + 13;
    }
}
