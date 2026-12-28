package pl.target;

import io.papermc.paper.ban.BanListType;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.ItemFrame;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.inventory.*;
import org.bukkit.event.player.*;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.MapMeta;
import org.bukkit.map.MapRenderer;
import org.bukkit.map.MapView;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.profile.PlayerTextures;
import org.bukkit.scoreboard.Team;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

public class TargetPlugin extends JavaPlugin implements Listener {

    static class Data {
        String name, skinUrl;
        boolean slim, eliminated, playing;
        int lives = 3, mapId = -1;
        UUID target;
        final List<UUID> queue = new ArrayList<>();
    }

    final Map<UUID, Data> data = new LinkedHashMap<>();
    private final Map<String, BufferedImage> skins = new ConcurrentHashMap<>();
    private final Set<String> loading = ConcurrentHashMap.newKeySet();
    private final Random random = new Random();
    private NamespacedKey mapKey;
    private boolean running;

    @Override
    public void onEnable() {
        mapKey = new NamespacedKey(this, "target_map");
        load();
        getServer().getPluginManager().registerEvents(this, this);
        for (Map.Entry<UUID, Data> e : data.entrySet()) {
            if (e.getValue().mapId >= 0) {
                MapView view = Bukkit.getMap(e.getValue().mapId);
                if (view != null) attach(view, e.getKey());
            }
        }
        Bukkit.getOnlinePlayers().forEach(this::setup);
    }

    @Override
    public void onDisable() {
        save();
    }

    // ---------- gra ----------

    private void startGame() {
        data.values().forEach(d -> {
            d.playing = false;
            d.target = null;
        });
        for (Player p : Bukkit.getOnlinePlayers()) {
            Data d = data.computeIfAbsent(p.getUniqueId(), x -> new Data());
            d.name = p.getName();
            d.playing = true;
            d.eliminated = false;
            d.lives = 3;
        }
        running = true;
        drawAll();
        Bukkit.getOnlinePlayers().forEach(this::setup);
        Bukkit.broadcast(msg("Gra w targety rozpoczęta!", NamedTextColor.GREEN));
    }

    private void checkWinner() {
        if (!running) return;
        List<Data> left = data.values().stream().filter(d -> d.playing && !d.eliminated).toList();
        if (left.size() > 1) return;
        running = false;
        data.values().forEach(d -> d.target = null);
        if (!left.isEmpty()) {
            Bukkit.broadcast(msg("Koniec gry! Wygrywa " + left.get(0).name + "!", NamedTextColor.GOLD));
        }
    }

    // ---------- targety ----------

    private boolean alive(UUID id) {
        Data d = data.get(id);
        return d != null && !d.eliminated && (!running || d.playing);
    }

    /** Losowanie w jednym kole: kazdy ma 1 target i kazdy jest czyims targetem. */
    private void drawAll() {
        List<UUID> ids = new ArrayList<>(Bukkit.getOnlinePlayers().stream()
                .map(Player::getUniqueId)
                .filter(id -> data.containsKey(id) && data.get(id).playing).toList());
        Collections.shuffle(ids);
        data.values().forEach(d -> d.target = null);
        if (ids.size() < 2) return;
        for (int i = 0; i < ids.size(); i++) data.get(ids.get(i)).target = ids.get((i + 1) % ids.size());
        ids.forEach(this::announce);
    }

    /** Nastepny target: najpierw z kolejki, potem losowy (preferuje tych, na ktorych nikt nie poluje). */
    private void nextTarget(UUID hunter) {
        Data d = data.get(hunter);
        d.target = null;
        while (!d.queue.isEmpty() && d.target == null) {
            UUID q = d.queue.remove(0);
            if (!q.equals(hunter) && alive(q)) d.target = q;
        }
        if (d.target == null) {
            List<UUID> all = data.keySet().stream()
                    .filter(id -> !id.equals(hunter) && alive(id)).toList();
            List<UUID> online = all.stream().filter(id -> Bukkit.getPlayer(id) != null).toList();
            if (!online.isEmpty()) all = online;
            List<UUID> candidates = all;
            List<UUID> free = candidates.stream()
                    .filter(id -> data.values().stream().noneMatch(o -> !o.eliminated && id.equals(o.target))).toList();
            List<UUID> pool = free.isEmpty() ? candidates : free;
            if (!pool.isEmpty()) d.target = pool.get(random.nextInt(pool.size()));
        }
        if (d.target != null) announce(hunter);
    }

    private void announce(UUID hunter) {
        Player p = Bukkit.getPlayer(hunter);
        if (p != null) p.sendMessage(msg("Twój nowy target: " + data.get(data.get(hunter).target).name, NamedTextColor.GOLD));
    }

    private void eliminate(UUID id, String reason) {
        Data d = data.get(id);
        d.eliminated = true;
        d.lives = 0;
        d.target = null;
        Bukkit.getBanList(BanListType.PROFILE)
                .addBan(Bukkit.createProfile(id, d.name), reason, (Date) null, "TargetPlugin");
        Bukkit.getScheduler().runTask(this, () -> {
            Player p = Bukkit.getPlayer(id);
            if (p != null) p.kick(msg(reason, NamedTextColor.RED));
        });
        data.forEach((hunter, o) -> {
            o.queue.remove(id);
            if (o.playing && !o.eliminated && id.equals(o.target)) {
                nextTarget(hunter);
            }
        });
    }

    @EventHandler
    public void onDeath(PlayerDeathEvent e) {
        e.getDrops().removeIf(this::isMap);
        Player victim = e.getPlayer();
        UUID victimId = victim.getUniqueId();
        Data v = data.get(victimId);
        if (!running || v == null || !v.playing || v.eliminated) return;

        Player killer = victim.getKiller();
        Data k = killer == null || killer.equals(victim) ? null : data.get(killer.getUniqueId());

        if (k != null && k.playing && !k.eliminated && victimId.equals(k.target)) {
            // zabity przez swojego lowce = od razu ban
            Bukkit.broadcast(msg(killer.getName() + " zabił swój target: " + victim.getName() + "!", NamedTextColor.RED));
            eliminate(victimId, "Zostałeś zabity przez swojego łowcę!");
        } else {
            // kazda inna smierc = minus jedno zycie
            v.lives--;
            Bukkit.broadcast(msg(v.name + " traci życie (" + v.lives + "/3)", NamedTextColor.RED));
            if (v.lives <= 0) eliminate(victimId, "Straciłeś wszystkie 3 życia!");
            else hearts(victim);
        }
        checkWinner();
        save();
    }

    // ---------- gracze ----------

    @EventHandler
    public void onJoin(PlayerJoinEvent e) {
        Bukkit.getScheduler().runTaskLater(this, () -> {
            if (e.getPlayer().isOnline()) setup(e.getPlayer());
        }, 20L);
    }

    @EventHandler
    public void onRespawn(PlayerRespawnEvent e) {
        Bukkit.getScheduler().runTask(this, () -> {
            if (e.getPlayer().isOnline()) giveMap(e.getPlayer());
        });
    }

    private void setup(Player p) {
        UUID id = p.getUniqueId();
        if (p.isBanned()) return;
        Data d = data.computeIfAbsent(id, x -> new Data());
        d.name = p.getName();
        if (d.eliminated) { // odbanowany przez admina
            d.eliminated = false;
            d.lives = 3;
        }
        PlayerTextures tex = p.getPlayerProfile().getTextures();
        if (tex.getSkin() != null) {
            d.skinUrl = tex.getSkin().toString();
            d.slim = tex.getSkinModel() == PlayerTextures.SkinModel.SLIM;
        }
        if (running && d.playing && (d.target == null || !alive(d.target))) nextTarget(id);
        // gracze czekajacy bez targetu (np. ktos byl sam na serwerze)
        if (running) Bukkit.getOnlinePlayers().forEach(o -> {
            Data od = data.get(o.getUniqueId());
            if (od != null && od.playing && !od.eliminated && od.target == null) nextTarget(o.getUniqueId());
        });
        Bukkit.getOnlinePlayers().forEach(o -> hearts(o));
        if (d.playing) giveMap(p);
        save();
    }

    /** Serduszka obok nicku nad glowa i na liscie TAB. */
    private void hearts(Player p) {
        Data d = data.get(p.getUniqueId());
        if (d == null) return;
        var board = Bukkit.getScoreboardManager().getMainScoreboard();
        String teamName = "tg_" + p.getName();
        if (teamName.length() > 32) teamName = teamName.substring(0, 32);
        Team team = board.getTeam(teamName);
        if (team == null) team = board.registerNewTeam(teamName);
        team.suffix(d.playing ? Component.text(" " + "❤".repeat(Math.max(0, d.lives)), NamedTextColor.RED) : Component.empty());
        team.addEntry(p.getName());
    }

    /** Pobiera skin w tle; zwraca null dopoki sie nie zaladuje. */
    BufferedImage skin(Data d) {
        String url = d.skinUrl;
        if (url == null) return null;
        BufferedImage img = skins.get(url);
        if (img == null && loading.add(url)) {
            Bukkit.getScheduler().runTaskAsynchronously(this, () -> {
                try {
                    BufferedImage downloaded = ImageIO.read(URI.create(url).toURL());
                    if (downloaded != null) skins.put(url, downloaded);
                } catch (IOException ex) {
                    getLogger().warning("Nie udało się pobrać skina: " + ex.getMessage());
                    Bukkit.getScheduler().runTaskLaterAsynchronously(this, () -> loading.remove(url), 600L);
                }
            });
        }
        return img;
    }

    // ---------- mapa ----------

    private void attach(MapView view, UUID owner) {
        for (MapRenderer r : new ArrayList<>(view.getRenderers())) view.removeRenderer(r);
        view.addRenderer(new SkinMap(this, owner));
    }

    private boolean isMap(ItemStack item) {
        return item != null && item.hasItemMeta()
                && item.getItemMeta().getPersistentDataContainer().has(mapKey, PersistentDataType.BYTE);
    }

    private void giveMap(Player p) {
        Data d = data.get(p.getUniqueId());
        if (d == null || !d.playing) return;
        for (ItemStack item : p.getInventory().getContents()) if (isMap(item)) return;
        MapView view = d.mapId >= 0 ? Bukkit.getMap(d.mapId) : null;
        if (view == null) {
            view = Bukkit.createMap(p.getWorld());
            d.mapId = view.getId();
            attach(view, p.getUniqueId());
        }
        ItemStack item = new ItemStack(Material.FILLED_MAP);
        MapMeta meta = (MapMeta) item.getItemMeta();
        meta.setMapView(view);
        meta.displayName(msg("Mapa z targetem", NamedTextColor.GOLD));
        meta.getPersistentDataContainer().set(mapKey, PersistentDataType.BYTE, (byte) 1);
        item.setItemMeta(meta);
        if (!p.getInventory().addItem(item).isEmpty()) {
            p.sendMessage(msg("Masz pełny ekwipunek. Zwolnij slot i wpisz /target mapa", NamedTextColor.RED));
        }
    }

    // mapy nie mozna wyrzucic ani schowac

    @EventHandler
    public void onDrop(PlayerDropItemEvent e) {
        if (isMap(e.getItemDrop().getItemStack())) e.setCancelled(true);
    }

    @EventHandler
    public void onClick(InventoryClickEvent e) {
        if (e.getView().getTopInventory().getType() == InventoryType.CRAFTING) return;
        ItemStack hotbar = e.getHotbarButton() >= 0
                ? e.getWhoClicked().getInventory().getItem(e.getHotbarButton()) : null;
        boolean offhand = e.getClick() == ClickType.SWAP_OFFHAND
                && isMap(e.getWhoClicked().getInventory().getItemInOffHand());
        if (isMap(e.getCurrentItem()) || isMap(e.getCursor()) || isMap(hotbar) || offhand) e.setCancelled(true);
    }

    @EventHandler
    public void onDrag(InventoryDragEvent e) {
        if (isMap(e.getOldCursor()) && e.getView().getTopInventory().getType() != InventoryType.CRAFTING) {
            e.setCancelled(true);
        }
    }

    @EventHandler
    public void onFrame(PlayerInteractEntityEvent e) {
        if (e.getRightClicked() instanceof ItemFrame
                && isMap(e.getPlayer().getInventory().getItem(e.getHand()))) e.setCancelled(true);
    }

    // ---------- komendy ----------

    private Component msg(String text, NamedTextColor color) {
        return Component.text(text, color);
    }

    private UUID find(String name) {
        return data.entrySet().stream()
                .filter(e -> e.getValue().name.equalsIgnoreCase(name))
                .map(Map.Entry::getKey).findFirst().orElse(null);
    }

    @Override
    public boolean onCommand(CommandSender s, Command cmd, String label, String[] args) {
        String sub = args.length > 0 ? args[0].toLowerCase(Locale.ROOT) : "";
        Player p = s instanceof Player pl ? pl : null;
        Data me = p == null ? null : data.get(p.getUniqueId());

        if (List.of("start", "stop", "losuj", "reset", "wyklucz", "ustaw", "usun").contains(sub)) {
            if (!s.isOp()) {
                s.sendMessage(msg("Tylko OP może użyć tej komendy.", NamedTextColor.RED));
                return true;
            }
            switch (sub) {
                case "start" -> {
                    if (running) s.sendMessage(msg("Gra już trwa.", NamedTextColor.RED));
                    else if (Bukkit.getOnlinePlayers().size() < 2) s.sendMessage(msg("Potrzeba minimum 2 graczy.", NamedTextColor.RED));
                    else startGame();
                }
                case "stop" -> {
                    running = false;
                    Bukkit.broadcast(msg("Gra zatrzymana.", NamedTextColor.YELLOW));
                }
                case "losuj" -> {
                    if (running) drawAll();
                    else s.sendMessage(msg("Gra nie trwa.", NamedTextColor.RED));
                }
                case "reset", "wyklucz" -> {
                    UUID id = args.length > 1 ? find(args[1]) : null;
                    if (id == null) {
                        s.sendMessage(msg("Użycie: /target " + sub + " <nick>", NamedTextColor.RED));
                        return true;
                    }
                    Data d = data.get(id);
                    Player online = Bukkit.getPlayer(id);
                    if (sub.equals("reset")) { // odbanowanie / dodanie do gry z 3 zyciami
                        d.eliminated = false;
                        d.playing = true;
                        d.lives = 3;
                        Bukkit.getBanList(BanListType.PROFILE).pardon(Bukkit.createProfile(id, d.name));
                        if (online != null) setup(online);
                        s.sendMessage(msg("Przywrócono do gry: " + d.name, NamedTextColor.GREEN));
                    } else { // np. ktos przestal wchodzic na serwer
                        d.playing = false;
                        d.target = null;
                        data.forEach((hunter, o) -> {
                            o.queue.remove(id);
                            if (running && o.playing && !o.eliminated && id.equals(o.target)) nextTarget(hunter);
                        });
                        if (online != null) hearts(online);
                        s.sendMessage(msg("Wykluczono z gry: " + d.name, NamedTextColor.YELLOW));
                        checkWinner();
                    }
                }
                case "ustaw", "usun" -> {
                    // /target ustaw <nick>  albo  /target ustaw <gracz> <nick>
                    UUID hunter = args.length > 2 ? find(args[1]) : (p == null ? null : p.getUniqueId());
                    UUID id = args.length > 1 ? find(args[args.length > 2 ? 2 : 1]) : null;
                    Data h = hunter == null ? null : data.get(hunter);
                    if (h == null || id == null || id.equals(hunter)) {
                        s.sendMessage(msg("Użycie: /target " + sub + " [gracz] <nick targetu>", NamedTextColor.RED));
                    } else if (sub.equals("usun")) {
                        h.queue.remove(id);
                        s.sendMessage(msg("Usunięto z kolejki.", NamedTextColor.YELLOW));
                    } else if (!alive(id)) {
                        s.sendMessage(msg("Ten gracz nie bierze udziału w grze.", NamedTextColor.RED));
                    } else if (h.queue.contains(id)) {
                        s.sendMessage(msg("Ten gracz już jest w kolejce.", NamedTextColor.RED));
                    } else {
                        h.queue.add(id);
                        s.sendMessage(msg("Kolejka gracza " + h.name + ": miejsce " + h.queue.size(), NamedTextColor.GREEN));
                    }
                }
            }
            save();
            return true;
        }

        if (sub.equals("kolejka")) {
            Data who = me;
            if (args.length > 1 && s.isOp()) {
                UUID id = find(args[1]);
                who = id == null ? null : data.get(id);
            }
            if (who == null) {
                s.sendMessage(msg("Nie znaleziono gracza.", NamedTextColor.RED));
            } else if (who.queue.isEmpty()) {
                s.sendMessage(msg("Kolejka pusta, następny target będzie losowy.", NamedTextColor.YELLOW));
            } else {
                s.sendMessage(msg("Kolejka gracza " + who.name + ":", NamedTextColor.GOLD));
                for (int i = 0; i < who.queue.size(); i++) {
                    s.sendMessage(msg((i + 1) + ". " + data.get(who.queue.get(i)).name, NamedTextColor.WHITE));
                }
            }
            return true;
        }

        if (me == null) {
            s.sendMessage(msg("Ta komenda jest dla graczy.", NamedTextColor.RED));
            return true;
        }

        if (sub.equals("mapa")) {
            giveMap(p);
        } else {
            String t = me.target == null ? "brak" : data.get(me.target).name;
            p.sendMessage(msg("Target: " + t + " | Życia: " + me.lives + "/3"
                    + (running ? "" : " | Gra nie trwa"), NamedTextColor.GOLD));
        }
        return true;
    }

    @Override
    public List<String> onTabComplete(CommandSender s, Command cmd, String label, String[] args) {
        if (args.length == 1) {
            List<String> subs = new ArrayList<>(List.of("kolejka", "mapa"));
            if (s.isOp()) subs.addAll(List.of("ustaw", "usun", "start", "stop", "losuj", "reset", "wyklucz"));
            return subs.stream().filter(x -> x.startsWith(args[0].toLowerCase(Locale.ROOT))).toList();
        }
        if (args.length == 2 || args.length == 3) {
            return data.values().stream().map(d -> d.name)
                    .filter(n -> n.toLowerCase(Locale.ROOT).startsWith(args[args.length - 1].toLowerCase(Locale.ROOT))).toList();
        }
        return List.of();
    }

    // ---------- zapis ----------

    private void load() {
        YamlConfiguration y = YamlConfiguration.loadConfiguration(new File(getDataFolder(), "data.yml"));
        running = y.getBoolean("running");
        ConfigurationSection players = y.getConfigurationSection("players");
        if (players == null) return;
        for (String key : players.getKeys(false)) {
            ConfigurationSection c = players.getConfigurationSection(key);
            Data d = new Data();
            d.name = c.getString("name");
            d.skinUrl = c.getString("skin");
            d.slim = c.getBoolean("slim");
            d.eliminated = c.getBoolean("eliminated");
            d.playing = c.getBoolean("playing");
            d.lives = c.getInt("lives", 3);
            d.mapId = c.getInt("mapId", -1);
            String t = c.getString("target");
            if (t != null) d.target = UUID.fromString(t);
            c.getStringList("queue").forEach(q -> d.queue.add(UUID.fromString(q)));
            data.put(UUID.fromString(key), d);
        }
    }

    private void save() {
        YamlConfiguration y = new YamlConfiguration();
        y.set("running", running);
        data.forEach((id, d) -> {
            String k = "players." + id + ".";
            y.set(k + "name", d.name);
            y.set(k + "skin", d.skinUrl);
            y.set(k + "slim", d.slim);
            y.set(k + "eliminated", d.eliminated);
            y.set(k + "playing", d.playing);
            y.set(k + "lives", d.lives);
            y.set(k + "mapId", d.mapId);
            y.set(k + "target", d.target == null ? null : d.target.toString());
            y.set(k + "queue", d.queue.stream().map(UUID::toString).toList());
        });
        try {
            y.save(new File(getDataFolder(), "data.yml"));
        } catch (IOException ex) {
            getLogger().severe("Błąd zapisu: " + ex.getMessage());
        }
    }
}
