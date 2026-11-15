package fr.citizen.mondes;

import com.mojang.logging.LogUtils;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.common.NeoForge;
import org.slf4j.Logger;

/**
 * Citizen Mondes : gestion multi-mondes facon Multiverse-Core pour NeoForge 21.1.215.
 * Tout se passe cote serveur : aucun contenu client, compatible joueurs PC et console (Geyser).
 */
@Mod(CitizenMondes.MODID)
public class CitizenMondes {
    public static final String MODID = "citizenmondes";
    public static final Logger LOG = LogUtils.getLogger();

    public CitizenMondes(IEventBus modBus) {
        NeoForge.EVENT_BUS.addListener(MondeCommands::register);
        MondeEvents.register(NeoForge.EVENT_BUS);
        LOG.info("[Citizen Mondes] charge");
    }
}
