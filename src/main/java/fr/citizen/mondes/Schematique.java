package fr.citizen.mondes;

import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.nbt.Tag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.datafix.DataFixTypes;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;

/**
 * Construction chargee depuis un fichier : Sponge .schem (WorldEdit / FAWE, v1 a v3),
 * structure vanilla .nbt, ou Litematica .litematic.
 */
public final class Schematique {
    public static final long MAX_BLOCS = 40_000_000L;

    public final String format;
    public final int largeur, hauteur, longueur;
    /** Index dans la palette par bloc, -1 = ne pas toucher. Ordre : x + z*largeur + y*largeur*longueur. */
    public final int[] blocs;
    public final BlockState[] palette;
    public final Map<Integer, CompoundTag> entites = new HashMap<>();
    public int inconnus = 0;

    private Schematique(String format, int w, int h, int l, BlockState[] palette) {
        if (w <= 0 || h <= 0 || l <= 0) throw new IllegalArgumentException("dimensions invalides");
        if ((long) w * h * l > MAX_BLOCS) throw new IllegalArgumentException("construction trop grande (" + w + "x" + h + "x" + l + ")");
        this.format = format;
        this.largeur = w;
        this.hauteur = h;
        this.longueur = l;
        this.palette = palette;
        this.blocs = new int[w * h * l];
    }

    public int volume() {
        return blocs.length;
    }

    public int index(int x, int y, int z) {
        return x + z * largeur + y * largeur * longueur;
    }

    public String extension() {
        return switch (format) {
            case "litematic" -> ".litematic";
            case "nbt" -> ".nbt";
            default -> ".schem";
        };
    }

    // ------------------------------------------------------------------ lecture

    public static Schematique lire(Path f, MinecraftServer server) throws Exception {
        CompoundTag root;
        try (InputStream raw = new BufferedInputStream(Files.newInputStream(f))) {
            raw.mark(2);
            int b1 = raw.read(), b2 = raw.read();
            raw.reset();
            NbtAccounter quota = NbtAccounter.create(1L << 30);
            if (b1 == 0x1f && b2 == 0x8b) root = NbtIo.readCompressed(raw, quota);
            else root = NbtIo.read(new DataInputStream(raw), quota);
        } catch (IOException e) {
            throw new IOException("fichier illisible (pas un schematic Java : " + e.getMessage() + ")");
        }

        if (root.contains("Regions", Tag.TAG_COMPOUND)) return litematic(root);
        if (root.contains("Schematic", Tag.TAG_COMPOUND)) return sponge(root.getCompound("Schematic"));
        if (root.contains("Materials") || (root.contains("Blocks", Tag.TAG_BYTE_ARRAY) && !root.contains("Palette"))) {
            throw new IOException("ancien format .schematic (avant 1.13) non supporte : ouvre-le dans WorldEdit 1.21 et exporte-le en .schem");
        }
        if (root.contains("Width") && (root.contains("Palette") || root.contains("Blocks", Tag.TAG_COMPOUND))) return sponge(root);
        if (root.contains("size", Tag.TAG_LIST) && root.contains("blocks", Tag.TAG_LIST)) return structure(root, server);
        throw new IOException("format inconnu (formats acceptes : .schem, .litematic, .nbt)");
    }

    private static HolderLookup<Block> blocks() {
        return BuiltInRegistries.BLOCK.asLookup();
    }

    private static BlockState parse(String s, int[] inconnus) {
        try {
            return BlockStateParser.parseForBlock(blocks(), s, false).blockState();
        } catch (Exception e) {
            String nom = s.contains("[") ? s.substring(0, s.indexOf('[')) : s;
            if (nom.equals("minecraft:grass")) nom = "minecraft:short_grass";
            try {
                return BlockStateParser.parseForBlock(blocks(), nom, false).blockState();
            } catch (Exception e2) {
                inconnus[0]++;
                return Blocks.AIR.defaultBlockState();
            }
        }
    }

    // Sponge .schem
    private static Schematique sponge(CompoundTag s) {
        int version = s.getInt("Version");
        int w = s.getShort("Width") & 0xFFFF, h = s.getShort("Height") & 0xFFFF, l = s.getShort("Length") & 0xFFFF;
        CompoundTag pal;
        byte[] data;
        ListTag bes;
        if (version >= 3 || s.contains("Blocks", Tag.TAG_COMPOUND)) {
            CompoundTag b = s.getCompound("Blocks");
            pal = b.getCompound("Palette");
            data = b.getByteArray("Data");
            bes = b.getList("BlockEntities", Tag.TAG_COMPOUND);
        } else {
            pal = s.getCompound("Palette");
            data = s.getByteArray("BlockData");
            bes = s.contains("BlockEntities") ? s.getList("BlockEntities", Tag.TAG_COMPOUND) : s.getList("TileEntities", Tag.TAG_COMPOUND);
        }
        int max = 0;
        for (String k : pal.getAllKeys()) max = Math.max(max, pal.getInt(k));
        BlockState[] palette = new BlockState[max + 1];
        Arrays.fill(palette, Blocks.AIR.defaultBlockState());
        int[] inconnus = {0};
        for (String k : pal.getAllKeys()) palette[pal.getInt(k)] = parse(k, inconnus);

        Schematique sc = new Schematique("schem", w, h, l, palette);
        sc.inconnus = inconnus[0];
        int i = 0, pos = 0;
        while (i < sc.blocs.length && pos < data.length) {
            int value = 0, shift = 0, b;
            do {
                b = data[pos++];
                value |= (b & 0x7F) << shift;
                shift += 7;
            } while ((b & 0x80) != 0 && pos < data.length);
            sc.blocs[i++] = Math.min(value, max);
        }
        for (int j = 0; j < bes.size(); j++) {
            CompoundTag be = bes.getCompound(j);
            int[] p = be.getIntArray("Pos");
            if (p.length < 3 || p[0] < 0 || p[1] < 0 || p[2] < 0 || p[0] >= w || p[1] >= h || p[2] >= l) continue;
            CompoundTag t;
            if (be.contains("Data", Tag.TAG_COMPOUND)) {
                t = be.getCompound("Data").copy();
            } else {
                t = be.copy();
                t.remove("Pos");
                t.remove("Id");
            }
            if (be.contains("Id")) t.putString("id", be.getString("Id"));
            sc.entites.put(sc.index(p[0], p[1], p[2]), t);
        }
        return sc;
    }

    // Structure vanilla .nbt (bloc structure)
    private static Schematique structure(CompoundTag root, MinecraftServer server) {
        int dv = root.getInt("DataVersion");
        if (dv > 0) root = DataFixTypes.STRUCTURE.updateToCurrentVersion(server.getFixerUpper(), root, dv);
        ListTag size = root.getList("size", Tag.TAG_INT);
        ListTag pal = root.contains("palettes", Tag.TAG_LIST)
                ? root.getList("palettes", Tag.TAG_LIST).getList(0)
                : root.getList("palette", Tag.TAG_COMPOUND);
        BlockState[] palette = new BlockState[pal.size()];
        for (int i = 0; i < pal.size(); i++) palette[i] = NbtUtils.readBlockState(blocks(), pal.getCompound(i));

        Schematique sc = new Schematique("nbt", size.getInt(0), size.getInt(1), size.getInt(2), palette);
        Arrays.fill(sc.blocs, -1);
        ListTag blocs = root.getList("blocks", Tag.TAG_COMPOUND);
        for (int i = 0; i < blocs.size(); i++) {
            CompoundTag b = blocs.getCompound(i);
            ListTag p = b.getList("pos", Tag.TAG_INT);
            int x = p.getInt(0), y = p.getInt(1), z = p.getInt(2);
            if (x < 0 || y < 0 || z < 0 || x >= sc.largeur || y >= sc.hauteur || z >= sc.longueur) continue;
            int st = b.getInt("state");
            if (st < 0 || st >= palette.length) continue;
            int idx = sc.index(x, y, z);
            sc.blocs[idx] = st;
            if (b.contains("nbt", Tag.TAG_COMPOUND)) sc.entites.put(idx, b.getCompound("nbt").copy());
        }
        return sc;
    }

    // Litematica .litematic
    private static Schematique litematic(CompoundTag root) {
        CompoundTag regions = root.getCompound("Regions");
        int minX = Integer.MAX_VALUE, minY = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE;
        int maxX = Integer.MIN_VALUE, maxY = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;
        for (String nom : regions.getAllKeys()) {
            int[] r = region(regions.getCompound(nom));
            minX = Math.min(minX, r[0]); minY = Math.min(minY, r[1]); minZ = Math.min(minZ, r[2]);
            maxX = Math.max(maxX, r[0] + r[3] - 1); maxY = Math.max(maxY, r[1] + r[4] - 1); maxZ = Math.max(maxZ, r[2] + r[5] - 1);
        }
        if (minX == Integer.MAX_VALUE) throw new IllegalArgumentException("fichier litematic vide");

        // palette globale construite au fur et a mesure
        Map<BlockState, Integer> index = new HashMap<>();
        java.util.List<BlockState> globale = new java.util.ArrayList<>();
        int w = maxX - minX + 1, h = maxY - minY + 1, l = maxZ - minZ + 1;
        if ((long) w * h * l > MAX_BLOCS) throw new IllegalArgumentException("construction trop grande (" + w + "x" + h + "x" + l + ")");
        int[] tmp = new int[w * h * l];
        Arrays.fill(tmp, -1);
        Map<Integer, CompoundTag> ents = new HashMap<>();

        for (String nom : regions.getAllKeys()) {
            CompoundTag reg = regions.getCompound(nom);
            int[] r = region(reg);
            ListTag pal = reg.getList("BlockStatePalette", Tag.TAG_COMPOUND);
            int[] map = new int[pal.size()];
            for (int i = 0; i < pal.size(); i++) {
                BlockState st = NbtUtils.readBlockState(blocks(), pal.getCompound(i));
                Integer g = index.get(st);
                if (g == null) {
                    g = globale.size();
                    globale.add(st);
                    index.put(st, g);
                }
                map[i] = g;
            }
            long[] arr = reg.getLongArray("BlockStates");
            int bits = Math.max(2, 32 - Integer.numberOfLeadingZeros(Math.max(1, pal.size() - 1)));
            long mask = (1L << bits) - 1L;
            int ax = r[3], ay = r[4], az = r[5];
            long vol = (long) ax * ay * az;
            for (long i = 0; i < vol; i++) {
                long start = i * bits;
                int si = (int) (start >> 6);
                int ei = (int) (((i + 1) * bits - 1) >> 6);
                if (ei >= arr.length) break;
                int off = (int) (start & 0x3F);
                long v = si == ei ? (arr[si] >>> off) & mask : ((arr[si] >>> off) | (arr[ei] << (64 - off))) & mask;
                if (v >= map.length) continue;
                int x = (int) (i % ax), z = (int) ((i / ax) % az), y = (int) (i / ((long) ax * az));
                int gx = r[0] - minX + x, gy = r[1] - minY + y, gz = r[2] - minZ + z;
                tmp[gx + gz * w + gy * w * l] = map[(int) v];
            }
            ListTag tes = reg.getList("TileEntities", Tag.TAG_COMPOUND);
            for (int i = 0; i < tes.size(); i++) {
                CompoundTag t = tes.getCompound(i).copy();
                int gx = r[0] - minX + t.getInt("x"), gy = r[1] - minY + t.getInt("y"), gz = r[2] - minZ + t.getInt("z");
                if (gx < 0 || gy < 0 || gz < 0 || gx >= w || gy >= h || gz >= l) continue;
                t.remove("x");
                t.remove("y");
                t.remove("z");
                ents.put(gx + gz * w + gy * w * l, t);
            }
        }
        Schematique sc = new Schematique("litematic", w, h, l, globale.toArray(new BlockState[0]));
        System.arraycopy(tmp, 0, sc.blocs, 0, tmp.length);
        sc.entites.putAll(ents);
        return sc;
    }

    /** {minX, minY, minZ, tailleX, tailleY, tailleZ} d'une region litematic (les tailles peuvent etre negatives). */
    private static int[] region(CompoundTag reg) {
        CompoundTag p = reg.getCompound("Position"), s = reg.getCompound("Size");
        int px = p.getInt("x"), py = p.getInt("y"), pz = p.getInt("z");
        int sx = s.getInt("x"), sy = s.getInt("y"), sz = s.getInt("z");
        return new int[]{
                sx < 0 ? px + sx + 1 : px, sy < 0 ? py + sy + 1 : py, sz < 0 ? pz + sz + 1 : pz,
                Math.abs(sx), Math.abs(sy), Math.abs(sz)};
    }
}
