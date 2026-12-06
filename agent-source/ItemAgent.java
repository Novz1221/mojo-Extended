package git.artdeell.mojo.itemagent;

import java.io.File;
import java.lang.instrument.Instrumentation;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.Locale;

/**
 * Java agent untuk Minecraft 26.x (nama kelas Mojang, tidak diobfuskasi).
 *
 * Tidak mengubah bytecode apa pun: agent hanya mencari kelas net.minecraft.client.Minecraft lewat
 * Instrumentation lalu membaca/mengatur inventory pemain lewat refleksi, di thread klien game.
 *
 * Komunikasi dengan launcher lewat folder [dir] (argumen agent):
 *   inventory.json  (agent -> launcher) isi inventory + detak jantung, diperbarui tiap ~500 ms
 *   cmd.txt         (launcher -> agent) satu baris: seq TAB select TAB inv(0/1) TAB pola
 *   ack.txt         (agent -> launcher) satu baris: seq TAB hasil TAB slot TAB id
 * Pola: "minecraft:diamond_sword" = id persis; diawali "*" = nama mengandung teks itu.
 */
public final class ItemAgent {
    private static final String MC_CLASS = "net.minecraft.client.Minecraft";
    private static final int HOTBAR = 9, MAIN_END = 36;

    private static Instrumentation inst;
    private static File dir;
    private static volatile Class<?> mcClass;
    private static String lastCmd = "";

    private ItemAgent() { }

    public static void premain(String arg, Instrumentation i) {
        start(arg, i);
    }

    public static void agentmain(String arg, Instrumentation i) {
        start(arg, i);
    }

    private static synchronized void start(String arg, Instrumentation i) {
        if (dir != null || arg == null || arg.isEmpty()) return;
        inst = i;
        dir = new File(arg);
        //noinspection ResultOfMethodCallIgnored
        dir.mkdirs();
        Thread t = new Thread(ItemAgent::loop, "Mojo-ItemAgent");
        t.setDaemon(true);
        t.start();
    }

    // ------------------------------------------------------------------ loop utama

    private static void loop() {
        long lastSnap = 0;
        File cmdFile = new File(dir, "cmd.txt");
        long lastMod = -1, lastLen = -1;
        while (true) {
            try {
                if (mcClass == null) {
                    findMinecraft();
                    if (mcClass == null) {
                        Thread.sleep(500);
                        continue;
                    }
                }
                long mod = cmdFile.lastModified(), len = cmdFile.length();
                if (mod != lastMod || len != lastLen) {
                    lastMod = mod;
                    lastLen = len;
                    String cmd = read(cmdFile);
                    if (cmd != null && !cmd.isEmpty() && !cmd.equals(lastCmd)) {
                        lastCmd = cmd;
                        final String c = cmd;
                        onClientThread(() -> handle(c));
                    }
                }
                long now = System.currentTimeMillis();
                if (now - lastSnap >= 500) {
                    lastSnap = now;
                    onClientThread(ItemAgent::writeSnapshot);
                }
                Thread.sleep(8);
            } catch (InterruptedException e) {
                return;
            } catch (Throwable t) {
                try {
                    Thread.sleep(250);
                } catch (InterruptedException e) {
                    return;
                }
            }
        }
    }

    private static void findMinecraft() {
        for (Class<?> c : inst.getAllLoadedClasses()) {
            if (MC_CLASS.equals(c.getName())) {
                mcClass = c;
                return;
            }
        }
    }

    /** Jalankan di thread klien Minecraft (Minecraft.execute); kalau tidak ada, jalankan langsung. */
    private static void onClientThread(Runnable r) {
        try {
            Object mc = mc();
            if (mc != null) {
                Method ex = method(mc.getClass(), "execute", Runnable.class);
                if (ex != null) {
                    ex.invoke(mc, r);
                    return;
                }
            }
        } catch (Throwable ignored) { }
        r.run();
    }

    // ------------------------------------------------------------------ perintah

    private static void handle(String cmd) {
        String[] p = cmd.split("\t", 4);
        if (p.length < 4) return;
        String seq = p[0];
        String result = "err";
        int slot = -1;
        String id = "";
        try {
            if ("select".equals(p[1])) {
                Object[] r = select(p[3], "1".equals(p[2]));
                result = (String) r[0];
                slot = (Integer) r[1];
                id = (String) r[2];
            }
        } catch (Throwable t) {
            result = "err:" + t.getClass().getSimpleName();
        }
        write("ack.txt", seq + "\t" + result + "\t" + slot + "\t" + id);
    }

    /** @return {hasil, slot hotbar, id item} dengan hasil ok | none | noplayer */
    private static Object[] select(String pattern, boolean allowInventory) throws Exception {
        Object player = player();
        Object inv = player == null ? null : inventory(player);
        if (inv == null) return new Object[]{"noplayer", -1, ""};
        for (int i = 0; i < HOTBAR; i++) {
            Object st = stack(inv, i);
            if (st == null || isEmpty(st)) continue;
            String id = itemId(st);
            if (matches(id, pattern)) {
                setSelected(inv, i);
                return new Object[]{"ok", i, id};
            }
        }
        if (allowInventory) {
            int cur = Math.max(0, Math.min(HOTBAR - 1, selected(inv)));
            for (int i = HOTBAR; i < MAIN_END; i++) {
                Object st = stack(inv, i);
                if (st == null || isEmpty(st)) continue;
                String id = itemId(st);
                if (matches(id, pattern)) {
                    if (swapIntoHotbar(player, i, cur)) return new Object[]{"ok", cur, id};
                    return new Object[]{"swapfail", -1, id};
                }
            }
        }
        return new Object[]{"none", -1, ""};
    }

    static boolean matches(String id, String pattern) {
        if (id == null || pattern == null || pattern.isEmpty()) return false;
        String a = id.toLowerCase(Locale.ROOT), p = pattern.toLowerCase(Locale.ROOT);
        if (p.startsWith("*")) {
            String q = p.substring(1);
            return !q.isEmpty() && a.contains(q);
        }
        if (!p.contains(":")) p = "minecraft:" + p;
        return a.equals(p);
    }

    /** Tukar item di slot tas [invSlot] (9..35) dengan slot hotbar [hotbar] lewat klik SWAP di menu inventory. */
    private static boolean swapIntoHotbar(Object player, int invSlot, int hotbar) {
        try {
            Object mc = mc();
            Object gm = fieldValue(mc, "gameMode", "MultiPlayerGameMode");
            if (gm == null) return false;
            Method click = null;
            Object swap = null;
            for (Method m : gm.getClass().getMethods()) {
                Class<?>[] t = m.getParameterTypes();
                if (t.length == 5 && t[0] == int.class && t[1] == int.class && t[2] == int.class && t[3].isEnum()) {
                    for (Object c : t[3].getEnumConstants()) {
                        if ("SWAP".equals(((Enum<?>) c).name())) {
                            click = m;
                            swap = c;
                        }
                    }
                    if (click != null) break;
                }
            }
            if (click == null) return false;
            int containerId = 0;
            Object menu = fieldValue(player, "inventoryMenu", "InventoryMenu");
            if (menu != null) {
                Object cid = fieldValue(menu, "containerId", null);
                if (cid instanceof Integer) containerId = (Integer) cid;
            }
            click.invoke(gm, containerId, invSlot, hotbar, swap, player);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    // ------------------------------------------------------------------ snapshot inventory

    private static void writeSnapshot() {
        StringBuilder sb = new StringBuilder(2048);
        sb.append("{\"t\":").append(System.currentTimeMillis());
        try {
            Object player = player();
            Object inv = player == null ? null : inventory(player);
            if (inv == null) {
                sb.append(",\"player\":false,\"selected\":0,\"slots\":[]}");
            } else {
                sb.append(",\"player\":true,\"selected\":").append(selected(inv)).append(",\"slots\":[");
                boolean first = true;
                for (int i = 0; i < MAIN_END; i++) {
                    Object st = stack(inv, i);
                    if (st == null || isEmpty(st)) continue;
                    if (!first) sb.append(',');
                    first = false;
                    sb.append("{\"i\":").append(i)
                            .append(",\"id\":\"").append(esc(itemId(st)))
                            .append("\",\"name\":\"").append(esc(hoverName(st)))
                            .append("\",\"n\":").append(count(st)).append('}');
                }
                sb.append("]}");
            }
        } catch (Throwable t) {
            sb.setLength(0);
            sb.append("{\"t\":").append(System.currentTimeMillis())
                    .append(",\"player\":false,\"selected\":0,\"slots\":[],\"error\":\"")
                    .append(esc(String.valueOf(t))).append("\"}");
        }
        write("inventory.json", sb.toString());
    }

    private static String esc(String s) {
        if (s == null) return "";
        StringBuilder b = new StringBuilder(s.length() + 8);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '"' || c == '\\') b.append('\\').append(c);
            else if (c < 0x20) b.append(' ');
            else b.append(c);
        }
        return b.toString();
    }

    // ------------------------------------------------------------------ akses game (refleksi)

    private static Object mc() throws Exception {
        Class<?> c = mcClass;
        if (c == null) return null;
        for (Method m : c.getDeclaredMethods()) {
            if (Modifier.isStatic(m.getModifiers()) && m.getParameterCount() == 0 && m.getReturnType() == c) {
                m.setAccessible(true);
                Object o = m.invoke(null);
                if (o != null) return o;
            }
        }
        return null;
    }

    private static Object player() throws Exception {
        Object mc = mc();
        return mc == null ? null : fieldValue(mc, "player", "LocalPlayer");
    }

    private static Object inventory(Object player) throws Exception {
        Method m = method(player.getClass(), "getInventory");
        if (m != null) return m.invoke(player);
        return fieldValue(player, "inventory", "Inventory");
    }

    private static Object stack(Object inv, int slot) throws Exception {
        Method m = method(inv.getClass(), "getItem", int.class);
        return m == null ? null : m.invoke(inv, slot);
    }

    private static boolean isEmpty(Object stack) throws Exception {
        Method m = method(stack.getClass(), "isEmpty");
        return m != null && (Boolean) m.invoke(stack);
    }

    private static int count(Object stack) {
        try {
            Method m = method(stack.getClass(), "getCount");
            return m == null ? 1 : (Integer) m.invoke(stack);
        } catch (Throwable t) {
            return 1;
        }
    }

    private static int selected(Object inv) throws Exception {
        Method m = method(inv.getClass(), "getSelectedSlot");
        if (m != null) return (Integer) m.invoke(inv);
        Object v = fieldValue(inv, "selected", null);
        return v instanceof Integer ? (Integer) v : 0;
    }

    private static void setSelected(Object inv, int slot) throws Exception {
        Method m = method(inv.getClass(), "setSelectedSlot", int.class);
        if (m != null) {
            m.invoke(inv, slot);
            return;
        }
        Field f = field(inv.getClass(), "selected", null);
        if (f != null) f.setInt(inv, slot);
    }

    private static String hoverName(Object stack) {
        try {
            Method m = method(stack.getClass(), "getHoverName");
            Object comp = m == null ? null : m.invoke(stack);
            if (comp != null) {
                Method gs = method(comp.getClass(), "getString");
                if (gs != null) return String.valueOf(gs.invoke(comp));
            }
        } catch (Throwable ignored) { }
        try {
            return itemId(stack);
        } catch (Throwable t) {
            return "?";
        }
    }

    private static Object sRegistry;
    private static boolean sRegistryTried;

    private static String itemId(Object stack) throws Exception {
        Method gi = method(stack.getClass(), "getItem");
        Object item = gi == null ? null : gi.invoke(stack);
        if (item == null) return "";
        if (!sRegistryTried) {
            sRegistryTried = true;
            try {
                Class<?> br = Class.forName("net.minecraft.core.registries.BuiltInRegistries", true, mcClass.getClassLoader());
                Field f = br.getField("ITEM");
                sRegistry = f.get(null);
            } catch (Throwable ignored) { }
        }
        if (sRegistry != null) {
            // kumpulkan getKey(x) dari kelas registry dan semua interface-nya (kelas bisa non-publik)
            java.util.List<Method> cands = new java.util.ArrayList<>();
            java.util.ArrayDeque<Class<?>> todo = new java.util.ArrayDeque<>();
            todo.add(sRegistry.getClass());
            java.util.Set<Class<?>> seen = new java.util.HashSet<>();
            while (!todo.isEmpty()) {
                Class<?> k = todo.poll();
                if (k == null || !seen.add(k)) continue;
                for (Method m : k.getDeclaredMethods()) {
                    if ("getKey".equals(m.getName()) && m.getParameterCount() == 1 && !m.isBridge()
                            && m.getParameterTypes()[0].isAssignableFrom(item.getClass())) cands.add(m);
                }
                if (k.getSuperclass() != null) todo.add(k.getSuperclass());
                for (Class<?> i : k.getInterfaces()) todo.add(i);
            }
            for (Method m : cands) {
                try {
                    m.setAccessible(true);
                    Object key = m.invoke(sRegistry, item);
                    if (key != null) return key.toString();
                } catch (Throwable ignored) { }
            }
        }
        // cadangan: item.minecraft.diamond_sword -> minecraft:diamond_sword
        Method gd = method(stack.getClass(), "getDescriptionId");
        if (gd != null) {
            String d = String.valueOf(gd.invoke(stack));
            String[] parts = d.split("\\.", 3);
            if (parts.length == 3) return parts[1] + ":" + parts[2];
            return d;
        }
        return item.getClass().getSimpleName();
    }

    // ------------------------------------------------------------------ util refleksi

    private static Method method(Class<?> c, String name, Class<?>... params) {
        for (Class<?> k = c; k != null; k = k.getSuperclass()) {
            try {
                Method m = k.getDeclaredMethod(name, params);
                m.setAccessible(true);
                return m;
            } catch (NoSuchMethodException ignored) { }
        }
        for (Class<?> i : c.getInterfaces()) {
            Method m = method(i, name, params);
            if (m != null) return m;
        }
        return null;
    }

    private static Field field(Class<?> c, String name, String typeSuffix) {
        for (Class<?> k = c; k != null; k = k.getSuperclass()) {
            for (Field f : k.getDeclaredFields()) {
                boolean nameOk = name != null && f.getName().equals(name);
                boolean typeOk = typeSuffix != null && f.getType().getSimpleName().equals(typeSuffix);
                if (nameOk || (name == null && typeOk) || (typeOk && !Modifier.isStatic(f.getModifiers()))) {
                    f.setAccessible(true);
                    return f;
                }
            }
        }
        return null;
    }

    private static Object fieldValue(Object o, String name, String typeSuffix) throws Exception {
        if (o == null) return null;
        Field f = field(o.getClass(), name, typeSuffix);
        return f == null ? null : f.get(o);
    }

    // ------------------------------------------------------------------ berkas

    private static String read(File f) {
        try {
            return new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8).trim();
        } catch (Exception e) {
            return null;
        }
    }

    private static void write(String name, String text) {
        try {
            File tmp = new File(dir, name + ".tmp");
            Files.write(tmp.toPath(), text.getBytes(StandardCharsets.UTF_8));
            Files.move(tmp.toPath(), new File(dir, name).toPath(),
                    StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (Exception ignored) { }
    }
}
