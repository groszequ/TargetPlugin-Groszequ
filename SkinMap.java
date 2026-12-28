package pl.target;

import org.bukkit.entity.Player;
import org.bukkit.map.*;

import java.awt.Color;
import java.awt.image.BufferedImage;
import java.util.UUID;

public class SkinMap extends MapRenderer {
    private final TargetPlugin plugin;
    private final UUID owner;
    private String drawn = "";

    public SkinMap(TargetPlugin plugin, UUID owner) {
        super(false);
        this.plugin = plugin;
        this.owner = owner;
    }

    @Override
    public void render(MapView view, MapCanvas canvas, Player viewer) {
        TargetPlugin.Data me = plugin.data.get(owner);
        TargetPlugin.Data target = me == null || me.target == null ? null : plugin.data.get(me.target);
        BufferedImage skin = target == null ? null : plugin.skin(target);
        String state = (target == null ? "-" : target.name) + (skin != null);
        if (state.equals(drawn)) return;
        drawn = state;

        for (int x = 0; x < 128; x++)
            for (int y = 0; y < 128; y++) canvas.setPixelColor(x, y, new Color(220, 200, 160));

        canvas.drawText(4, 4, MinecraftFont.Font, "TARGET:");
        canvas.drawText(4, 16, MinecraftFont.Font, target == null ? "brak" : target.name);
        if (skin == null) return;

        int arm = target.slim ? 3 : 4;
        boolean modern = skin.getHeight() >= 64;
        // cialo od przodu (skala 3), lewa czesc mapy
        int bx = 8, by = 30, s = 3;
        part(canvas, skin, 8, 8, 8, 8, bx + 4 * s, by, s);                 // glowa
        part(canvas, skin, 20, 20, 8, 12, bx + 4 * s, by + 8 * s, s);      // tulow
        part(canvas, skin, 44, 20, arm, 12, bx + (4 - arm) * s, by + 8 * s, s);
        part(canvas, skin, modern ? 36 : 44, modern ? 52 : 20, arm, 12, bx + 12 * s, by + 8 * s, s);
        part(canvas, skin, 4, 20, 4, 12, bx + 4 * s, by + 20 * s, s);
        part(canvas, skin, modern ? 20 : 4, modern ? 52 : 20, 4, 12, bx + 8 * s, by + 20 * s, s);
        part(canvas, skin, 40, 8, 8, 8, bx + 4 * s, by, s);                // czapka
        // duza glowka po prawej
        part(canvas, skin, 8, 8, 8, 8, 64, 44, 7);
        part(canvas, skin, 40, 8, 8, 8, 64, 44, 7);
    }

    private void part(MapCanvas c, BufferedImage img, int sx, int sy, int w, int h, int dx, int dy, int scale) {
        for (int x = 0; x < w * scale; x++) {
            for (int y = 0; y < h * scale; y++) {
                int argb = img.getRGB(sx + x / scale, sy + y / scale);
                if ((argb >>> 24) > 127) c.setPixelColor(dx + x, dy + y, new Color(argb));
            }
        }
    }
}
