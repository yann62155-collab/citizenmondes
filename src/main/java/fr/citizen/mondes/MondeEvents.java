package fr.citizen.mondes;

import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.animal.Animal;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.event.entity.EntityJoinLevelEvent;
import net.neoforged.neoforge.event.entity.EntityTravelToDimensionEvent;
import net.neoforged.neoforge.event.entity.living.LivingIncomingDamageEvent;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.server.ServerStartedEvent;
import net.neoforged.neoforge.event.server.ServerStoppedEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

/** Application des regles de chaque monde. */
final class MondeEvents {
    private MondeEvents() {}

    static void register(IEventBus bus) {
        bus.addListener(MondeEvents::onStarted);
        bus.addListener(MondeEvents::onStopped);
        bus.addListener(MondeEvents::onStopping);
        bus.addListener(MondeEvents::onTick);
        bus.addListener(Portails::onEntityTick);
        bus.addListener(Decors::onChunkLoad);
        bus.addListener(Portails::onLeftClick);
        bus.addListener(Portails::onRightClick);
        bus.addListener(MondeEvents::onDamage);
        bus.addListener(MondeEvents::onJoinLevel);
        bus.addListener(MondeEvents::onTravel);
        bus.addListener(MondeEvents::onChangedDim);
        bus.addListener(MondeEvents::onLogin);
        bus.addListener(MondeEvents::onRespawn);
    }

    private static void onStarted(ServerStartedEvent e) {
        MondeManager.onServerStarted(e.getServer());
        Portails.charger(e.getServer());
        PanelWeb.demarrer(e.getServer());
    }

    private static void onStopping(net.neoforged.neoforge.event.server.ServerStoppingEvent e) {
        PanelWeb.arreter();
    }

    private static void onStopped(ServerStoppedEvent e) {
        MondeManager.onServerStopped();
        Portails.vider();
        Decors.vider();
        Chantiers.vider();
    }

    private static void onTick(ServerTickEvent.Post e) {
        MondeManager.runPending();
        Chantiers.tick();
        Portails.tick(e.getServer());
        Decors.tick();
    }

    private static boolean admin(Player p) {
        return p.hasPermissions(2);
    }

    /** PvP desactive. */
    private static void onDamage(LivingIncomingDamageEvent e) {
        if (!(e.getEntity() instanceof ServerPlayer victim)) return;
        Entity src = e.getSource().getEntity();
        if (!(src instanceof Player) || src == victim) return;
        MondeConfig cfg = MondeManager.config(victim.serverLevel());
        if (cfg != null && !cfg.pvp) e.setCanceled(true);
    }

    /** Apparition des monstres / animaux. */
    private static void onJoinLevel(EntityJoinLevelEvent e) {
        if (e.loadedFromDisk() || !(e.getLevel() instanceof ServerLevel level)) return;
        MondeConfig cfg = MondeManager.config(level);
        if (cfg == null) return;
        Entity ent = e.getEntity();
        if (!cfg.monstres && ent instanceof Enemy) e.setCanceled(true);
        else if (!cfg.animaux && ent instanceof Animal) e.setCanceled(true);
    }

    /** Acces restreint et portails. */
    private static void onTravel(EntityTravelToDimensionEvent e) {
        Entity ent = e.getEntity();
        if (ent instanceof ServerPlayer p && (Teleports.isBypassing(p.getUUID()) || admin(p))) return;
        MondeConfig cible = MondeManager.config(e.getDimension());
        if (cible != null && !cible.estPublic()) {
            e.setCanceled(true);
            if (ent instanceof ServerPlayer p) p.sendSystemMessage(Msg.err("Le monde " + cible.nom + " est reserve aux admins."));
            return;
        }
        if (ent.level() instanceof ServerLevel from) {
            MondeConfig depart = MondeManager.config(from);
            if (depart != null && !depart.portails) {
                e.setCanceled(true);
                if (ent instanceof ServerPlayer p) p.sendSystemMessage(Msg.err("Les portails sont desactives dans ce monde."));
            }
        }
    }

    private static void appliquerMode(ServerPlayer p, ResourceKey<Level> dim) {
        MondeConfig cfg = MondeManager.config(dim);
        if (cfg == null || cfg.modeDeJeu == null || admin(p)) return;
        GameType gt = GameType.byName(cfg.modeDeJeu, null);
        if (gt != null && p.gameMode.getGameModeForPlayer() != gt) p.setGameMode(gt);
    }

    private static void onChangedDim(PlayerEvent.PlayerChangedDimensionEvent e) {
        if (!(e.getEntity() instanceof ServerPlayer p)) return;
        appliquerMode(p, e.getTo());
        MondeConfig cfg = MondeManager.config(e.getTo());
        if (cfg != null) p.sendSystemMessage(Msg.info("Bienvenue dans le monde " + cfg.nom + "."));
    }

    private static void onLogin(PlayerEvent.PlayerLoggedInEvent e) {
        if (e.getEntity() instanceof ServerPlayer p) appliquerMode(p, p.level().dimension());
    }

    /** Mort dans un monde Citizen sans lit : reapparition au spawn de ce monde. */
    private static void onRespawn(PlayerEvent.PlayerRespawnEvent e) {
        if (e.isEndConquered() || !(e.getEntity() instanceof ServerPlayer p)) return;
        ResourceKey<Level> mort = p.getLastDeathLocation().map(g -> g.dimension()).orElse(null);
        if (mort == null) return;
        MondeConfig cfg = MondeManager.config(mort);
        if (cfg == null || !cfg.respawnIci) return;
        // Le joueur a un lit / une ancre : on respecte son point de reapparition
        if (p.getRespawnPosition() != null) return;
        ServerLevel level = p.server.getLevel(mort);
        if (level != null) {
            MondeManager.nextTick(() -> Teleports.toSpawn(p, level));
        }
    }
}
