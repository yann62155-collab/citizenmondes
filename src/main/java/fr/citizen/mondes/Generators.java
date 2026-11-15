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

    public static boolean isType(String t) {
        return TYPES.contains(t);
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
