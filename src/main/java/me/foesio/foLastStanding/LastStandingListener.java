package me.foesio.foLastStanding;

import java.util.ArrayList;
import java.util.List;
import org.bukkit.block.Block;
import org.bukkit.entity.AreaEffectCloud;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.entity.TNTPrimed;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockBurnEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.block.BlockFromToEvent;
import org.bukkit.event.block.BlockFormEvent;
import org.bukkit.event.block.BlockGrowEvent;
import org.bukkit.event.block.BlockIgniteEvent;
import org.bukkit.event.block.BlockMultiPlaceEvent;
import org.bukkit.event.block.BlockPistonEvent;
import org.bukkit.event.block.BlockPistonExtendEvent;
import org.bukkit.event.block.BlockPistonRetractEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.block.BlockSpreadEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityChangeBlockEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.entity.ProjectileLaunchEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerBucketEmptyEvent;
import org.bukkit.event.player.PlayerBucketFillEvent;
import org.bukkit.event.player.PlayerPortalEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.event.player.PlayerTeleportEvent;

public final class LastStandingListener implements Listener {

    private final LastStandingEventManager manager;

    public LastStandingListener(LastStandingEventManager manager) {
        this.manager = manager;
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onCommand(PlayerCommandPreprocessEvent event) {
        Player player = event.getPlayer();
        if (!manager.isParticipant(player.getUniqueId())) {
            return;
        }
        String root = EventSettings.normalizeCommand(event.getMessage());
        if (root.equals("laststanding") || root.equals("folaststandingadmin") || root.equals("laststandingadmin")) {
            return;
        }
        if (manager.settings().blockedCommands().contains(root)) {
            event.setCancelled(true);
            manager.sendBlockedCommand(player);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onTeleport(PlayerTeleportEvent event) {
        Player player = event.getPlayer();
        if (!manager.isParticipant(player.getUniqueId()) || manager.isInternalTeleport(player.getUniqueId())) {
            return;
        }
        if (manager.settings().preventExternalTeleport()) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onPortal(PlayerPortalEvent event) {
        if (manager.isParticipant(event.getPlayer().getUniqueId()) && manager.settings().preventPortals()) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onDeath(PlayerDeathEvent event) {
        Player player = event.getEntity();
        if (!manager.isParticipant(player.getUniqueId())) {
            return;
        }
        event.setKeepInventory(false);
        event.getDrops().clear();
        manager.handleDeath(player);
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onRespawn(PlayerRespawnEvent event) {
        manager.restoreAfterRespawn(event.getPlayer());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent event) {
        manager.restoreAfterJoin(event.getPlayer());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        manager.handleQuit(event.getPlayer());
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onDamage(EntityDamageByEntityEvent event) {
        if (!(event.getEntity() instanceof Player victim)) {
            return;
        }
        Player attacker = attacker(event.getDamager());
        if (attacker == null) {
            return;
        }
        boolean victimParticipant = manager.isParticipant(victim.getUniqueId());
        boolean attackerParticipant = manager.isParticipant(attacker.getUniqueId());
        if (manager.isGracePeriod() && victimParticipant && attackerParticipant) {
            event.setCancelled(true);
            return;
        }
        if (victimParticipant != attackerParticipant) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onGraceDamage(EntityDamageEvent event) {
        if (manager.isGracePeriod() && event.getEntity() instanceof Player player
                && manager.isParticipant(player.getUniqueId())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onGraceProjectile(ProjectileLaunchEvent event) {
        if (manager.isGracePeriod() && event.getEntity().getShooter() instanceof Player player
                && manager.isParticipant(player.getUniqueId())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onGraceBucketEmpty(PlayerBucketEmptyEvent event) {
        if (manager.isGracePeriod() && manager.isParticipant(event.getPlayer().getUniqueId())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onGraceBucketFill(PlayerBucketFillEvent event) {
        if (manager.isGracePeriod() && manager.isParticipant(event.getPlayer().getUniqueId())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onPlace(BlockPlaceEvent event) {
        if (!manager.isActive() || !manager.isInsideArena(event.getBlock().getLocation())) {
            return;
        }
        if (!manager.isParticipant(event.getPlayer().getUniqueId())) {
            event.setCancelled(true);
            return;
        }
        if (!manager.canBuildDuringEvent() || !manager.isInsideArena(event.getBlock().getLocation())) {
            event.setCancelled(true);
            return;
        }
        if (event instanceof BlockMultiPlaceEvent multiPlace) {
            if (!manager.canSnapshotStates(multiPlace.getReplacedBlockStates())) {
                event.setCancelled(true);
                manager.sendRollbackLimit(event.getPlayer());
                return;
            }
            for (var state : multiPlace.getReplacedBlockStates()) {
                manager.snapshotState(state);
            }
        } else if (!manager.snapshotState(event.getBlockReplacedState())) {
            event.setCancelled(true);
            manager.sendRollbackLimit(event.getPlayer());
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onBreak(BlockBreakEvent event) {
        if (!manager.isActive() || !manager.isInsideArena(event.getBlock().getLocation())) {
            return;
        }
        if (!manager.isParticipant(event.getPlayer().getUniqueId())) {
            event.setCancelled(true);
            return;
        }
        if (!manager.canBuildDuringEvent() || !manager.isInsideArena(event.getBlock().getLocation())) {
            event.setCancelled(true);
            return;
        }
        if (!manager.snapshotBlock(event.getBlock())) {
            event.setCancelled(true);
            manager.sendRollbackLimit(event.getPlayer());
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onPistonExtend(BlockPistonExtendEvent event) {
        snapshotPiston(event, event.getBlocks());
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onPistonRetract(BlockPistonRetractEvent event) {
        snapshotPiston(event, event.getBlocks());
    }

    private void snapshotPiston(BlockPistonEvent event, List<Block> blocks) {
        List<Block> affected = new ArrayList<>();
        affected.add(event.getBlock());
        for (Block block : blocks) {
            affected.add(block);
            affected.add(block.getRelative(event.getDirection()));
            affected.add(block.getRelative(event.getDirection().getOppositeFace()));
        }
        if (!manager.canSnapshotBlocks(affected)) {
            event.setCancelled(true);
            return;
        }
        for (Block block : affected) {
            manager.snapshotBlock(block);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onBlockExplode(BlockExplodeEvent event) {
        if (!manager.canSnapshotBlocks(event.blockList())) {
            event.setCancelled(true);
            return;
        }
        event.blockList().forEach(manager::snapshotBlock);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onEntityExplode(EntityExplodeEvent event) {
        if (!manager.canSnapshotBlocks(event.blockList())) {
            event.setCancelled(true);
            return;
        }
        event.blockList().forEach(manager::snapshotBlock);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onFlow(BlockFromToEvent event) {
        if (!manager.snapshotBlock(event.getToBlock())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onBurn(BlockBurnEvent event) {
        if (!manager.snapshotBlock(event.getBlock())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onIgnite(BlockIgniteEvent event) {
        if (manager.isGracePeriod() && event.getPlayer() != null
                && manager.isParticipant(event.getPlayer().getUniqueId())) {
            event.setCancelled(true);
            return;
        }
        if (!manager.snapshotBlock(event.getBlock())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onSpread(BlockSpreadEvent event) {
        if (!manager.snapshotBlock(event.getBlock())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onForm(BlockFormEvent event) {
        if (!manager.snapshotBlock(event.getBlock())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onGrow(BlockGrowEvent event) {
        if (!manager.snapshotBlock(event.getBlock())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onEntityChangeBlock(EntityChangeBlockEvent event) {
        if (!manager.snapshotBlock(event.getBlock())) {
            event.setCancelled(true);
        }
    }

    private Player attacker(Entity entity) {
        if (entity instanceof Player player) {
            return player;
        }
        if (entity instanceof Projectile projectile && projectile.getShooter() instanceof Player player) {
            return player;
        }
        if (entity instanceof AreaEffectCloud cloud && cloud.getSource() instanceof Player player) {
            return player;
        }
        if (entity instanceof TNTPrimed tnt && tnt.getSource() instanceof Player player) {
            return player;
        }
        return null;
    }
}
