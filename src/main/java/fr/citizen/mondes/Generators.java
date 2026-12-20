package fr.citizen.mondes;

import net.minecraft.core.Holder;
import net.minecraft.core.HolderGetter;
import net.minecraft.core.HolderSet;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.Registries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.entity.ai.village.VillageSiege;
import net.minecraft.world.entity.npc.CatSpawner;
import net.minecraft.world.level.CustomSpawner;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.biome.MultiNoiseBiomeSource;
import net.minecraft.world.level.biome.MultiNoiseBiomeSourceParameterList;
import net.minecraft.world.level.biome.MultiNoiseBiomeSourceParameterLists;
import net.minecraft.world.level.biome.TheEndBiomeSource;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.dimension.BuiltinDimensionTypes;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.level.dimension.LevelStem;
import net.minecraft.world.level.levelgen.FlatLevelSource;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.PatrolSpawner;
import net.minecraft.world.level.levelgen.PhantomSpawner;
import net.minecraft.world.level.levelgen.flat.FlatLevelGeneratorSettings;
import net.minecraft.world.level.levelgen.placement.PlacedFeature;
import net.minecraft.world.level.levelgen.structure.StructureSet;

import java.util.List;
import java.util.Optional;

/** Fabrique les generateurs des differents types de mondes. */
public final class Generators {
    public static final List<String> TYPES = List.of("normal", "nether", "end", "plat", "vide");

    private Generators() {}

    /** Alias francais pour les mondes a biome unique. */
    public static final java.util.Map<String, String> ALIAS_BIOMES = java.util.Map.ofEntries(
            java.util.Map.entry("champignon", "minecraft:mushroom_fields"),
            java.util.Map.entry("champignons", "minecraft:mushroom_fields"),
            java.util.Map.entry("desert", "minecraft:desert"),
            java.util.Map.entry("jungle", "minecraft:jungle"),
            java.util.Map.entry("neige", "minecraft:snowy_plains"),
            java.util.Map.entry("glace", "minecraft:ice_spikes"),
            java.util.Map.entry("foret", "minecraft:forest"),
            java.util.Map.entry("foret_sombre", "minecraft:dark_forest"),
            java.util.Map.entry("bouleaux", "minecraft:birch_forest"),
            java.util.Map.entry("taiga", "minecraft:taiga"),
            java.util.Map.entry("savane", "minecraft:savanna"),
            java.util.Map.entry("plaines", "minecraft:plains"),
            java.util.Map.entry("fleurs", "minecraft:flower_forest"),
            java.util.Map.entry("cerisiers", "minecraft:cherry_grove"),
            java.util.Map.entry("marais", "minecraft:swamp"),
            java.util.Map.entry("mangrove", "minecraft:mangrove_swamp"),
            java.util.Map.entry("ocean", "minecraft:ocean"),
            java.util.Map.entry("badlands", "minecraft:badlands"),
            java.util.Map.entry("montagnes", "minecraft:jagged_peaks"),
            java.util.Map.entry("grottes_luxuriantes", "minecraft:lush_caves"),
            java.util.Map.entry("foret_cramoisie", "minecraft:crimson_forest"),
            java.util.Map.entry("foret_biscornue", "minecraft:warped_forest"),
            java.util.Map.entry("basaltes", "minecraft:basalt_deltas"),
            java.util.Map.entry("ames", "minecraft:soul_sand_valley"));

    public static boolean isType(String t) {
        return TYPES.contains(t) || t.startsWith("biome:");
    }

    /** Resout un nom de biome (alias francais ou id minecraft) ; null si inconnu. */
    public static String biome(MinecraftServer server, String saisie) {
        String id = ALIAS_BIOMES.getOrDefault(saisie.replace("minecraft:", ""), saisie);
        net.minecraft.resources.ResourceLocation rl = net.minecraft.resources.ResourceLocation.tryParse(id);
        if (rl == null) return null;
        boolean existe = server.registryAccess().registryOrThrow(Registries.BIOME)
                .containsKey(rl);
        return existe ? rl.toString() : null;
    }

    public static String libelle(String type) {
        return type.startsWith("biome:") ? "biome " + type.substring(6).replace("minecraft:", "") : type;
    }

    public static LevelStem stem(MinecraftServer server, String type) {
        RegistryAccess ra = server.registryAccess();
        HolderGetter<DimensionType> dims = ra.lookupOrThrow(Registries.DIMENSION_TYPE);
        HolderGetter<NoiseGeneratorSettings> noise = ra.lookupOrThrow(Registries.NOISE_SETTINGS);
        HolderGetter<MultiNoiseBiomeSourceParameterList> params = ra.lookupOrThrow(Registries.MULTI_NOISE_BIOME_SOURCE_PARAMETER_LIST);
        HolderGetter<Biome> biomes = ra.lookupOrThrow(Registries.BIOME);
        HolderGetter<StructureSet> structures = ra.lookupOrThrow(Registries.STRUCTURE_SET);
        HolderGetter<PlacedFeature> features = ra.lookupOrThrow(Registries.PLACED_FEATURE);

        Holder<DimensionType> dimType;
        ChunkGenerator gen;
        if (type.startsWith("biome:")) {
            net.minecraft.resources.ResourceLocation rl = net.minecraft.resources.ResourceLocation.parse(type.substring(6));
            Holder<Biome> b = biomes.getOrThrow(net.minecraft.resources.ResourceKey.create(Registries.BIOME, rl));
            if (b.is(net.minecraft.tags.BiomeTags.IS_NETHER)) {
                dimType = dims.getOrThrow(BuiltinDimensionTypes.NETHER);
                gen = new NoiseBasedChunkGenerator(new net.minecraft.world.level.biome.FixedBiomeSource(b), noise.getOrThrow(NoiseGeneratorSettings.NETHER));
            } else if (b.is(net.minecraft.tags.BiomeTags.IS_END)) {
                dimType = dims.getOrThrow(BuiltinDimensionTypes.END);
                gen = new NoiseBasedChunkGenerator(new net.minecraft.world.level.biome.FixedBiomeSource(b), noise.getOrThrow(NoiseGeneratorSettings.END));
            } else {
                dimType = dims.getOrThrow(BuiltinDimensionTypes.OVERWORLD);
                gen = new NoiseBasedChunkGenerator(new net.minecraft.world.level.biome.FixedBiomeSource(b), noise.getOrThrow(NoiseGeneratorSettings.OVERWORLD));
            }
            return new LevelStem(dimType, gen);
        }
        switch (type) {
            case "nether" -> {
                dimType = dims.getOrThrow(BuiltinDimensionTypes.NETHER);
                gen = new NoiseBasedChunkGenerator(
                        MultiNoiseBiomeSource.createFromPreset(params.getOrThrow(MultiNoiseBiomeSourceParameterLists.NETHER)),
                        noise.getOrThrow(NoiseGeneratorSettings.NETHER));
            }
            case "end" -> {
                dimType = dims.getOrThrow(BuiltinDimensionTypes.END);
                gen = new NoiseBasedChunkGenerator(TheEndBiomeSource.create(biomes), noise.getOrThrow(NoiseGeneratorSettings.END));
            }
            case "plat" -> {
                dimType = dims.getOrThrow(BuiltinDimensionTypes.OVERWORLD);
                gen = new FlatLevelSource(FlatLevelGeneratorSettings.getDefault(biomes, structures, features));
            }
            case "vide" -> {
                dimType = dims.getOrThrow(BuiltinDimensionTypes.OVERWORLD);
                FlatLevelGeneratorSettings vide = FlatLevelGeneratorSettings.getDefault(biomes, structures, features)
                        .withBiomeAndLayers(List.of(), Optional.of(HolderSet.direct(List.<Holder<StructureSet>>of())),
                                biomes.getOrThrow(Biomes.THE_VOID));
                gen = new FlatLevelSource(vide);
            }
            default -> {
                dimType = dims.getOrThrow(BuiltinDimensionTypes.OVERWORLD);
                gen = new NoiseBasedChunkGenerator(
                        MultiNoiseBiomeSource.createFromPreset(params.getOrThrow(MultiNoiseBiomeSourceParameterLists.OVERWORLD)),
                        noise.getOrThrow(NoiseGeneratorSettings.OVERWORLD));
            }
        }
        return new LevelStem(dimType, gen);
    }

    public static List<CustomSpawner> spawners(String type) {
        if ("normal".equals(type)) {
            return List.of(new PhantomSpawner(), new PatrolSpawner(), new CatSpawner(), new VillageSiege());
        }
        return List.of();
    }
}
