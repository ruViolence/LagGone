package ru.violence.laggone.listener;

import com.destroystokyo.paper.event.entity.EntityAddToWorldEvent;
import io.papermc.paper.event.entity.EntityMoveEvent;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Fireball;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.world.EntitiesLoadEvent;
import ru.violence.laggone.LagGonePlugin;

import java.util.EnumMap;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.logging.Logger;
import java.util.stream.Collectors;

/**
 * Removes every entity but a player once it stands far above the top or below the bottom of its world: a creature a
 * levitation potion carries up without end, a ghast fireball fired straight up. Nothing a player builds gets there,
 * since blocks stop at the world's height, and the server itself only removes what falls below the bottom.
 * <p>
 * Each kind of entity is watched by what moves it: living entities as they move, every entity as its chunk's entities
 * load, and the projectiles that fly with no gravity (fireballs, wither skulls, wind charges) from the moment they enter
 * the world. Everything else falls back or despawns by itself; a slow sweep of all entities is the fallback. A player's
 * mount, seat or passenger is left alone: the player goes there.
 */
public class OutsideWorldRemover implements Listener {
    private static final String SECTION = "outside-world-remover";
    // Past the top of any arc a launched, thrown or blown-up entity falls back from, and of any elytra flight: an item a
    // player drops up there must still fall back into the world
    private static final int DEFAULT_MARGIN_BLOCKS = 1024;
    // A projectile with no gravity flies at most about 2 blocks a tick, so it passes the margin by about 200 blocks
    private static final long FLYING_PROJECTILE_CHECK_TICKS = 100;
    // Sweeping every entity costs a few milliseconds per 10,000 entities, so it only backs up the events
    private static final int DEFAULT_FULL_SWEEP_MINUTES = 10;
    private static final long REPORT_PERIOD_TICKS = 1200;
    private static final long TICKS_PER_MINUTE = 1200;
    private static final int MAX_TYPES_IN_REPORT = 6;
    private static final double NANOS_PER_MILLISECOND = 1_000_000.0;

    private final Logger logger;
    private final int margin;
    private final Set<EntityType> ignoredEntities = EnumSet.noneOf(EntityType.class);
    // Every projectile the API calls a Fireball has no gravity: fireballs, small fireballs, dragon fireballs, wither
    // skulls and wind charges
    private final Set<Fireball> flyingProjectiles = new HashSet<>();
    private final Map<EntityType, Integer> removedSinceReport = new EnumMap<>(EntityType.class);
    private String latestRemovalPlace;
    private String latestFullSweep;

    public OutsideWorldRemover(LagGonePlugin plugin) {
        this.logger = plugin.getLogger();
        this.margin = Math.max(0, plugin.getConfig().getInt(SECTION + ".margin", DEFAULT_MARGIN_BLOCKS));
        if (!plugin.getConfig().getBoolean(SECTION + ".enabled", false)) return;

        for (String entityTypeName : plugin.getConfig().getStringList(SECTION + ".ignored-entity")) {
            try {
                this.ignoredEntities.add(EntityType.valueOf(entityTypeName.toUpperCase(Locale.ROOT)));
            } catch (IllegalArgumentException e) {
                this.logger.severe("[Outside World Remover] Unknown entity type: " + entityTypeName);
            }
        }

        int fullSweepMinutes = Math.max(1, plugin.getConfig().getInt(SECTION + ".full-sweep-period-minutes", DEFAULT_FULL_SWEEP_MINUTES));
        long fullSweepTicks = fullSweepMinutes * TICKS_PER_MINUTE;
        Bukkit.getPluginManager().registerEvents(this, plugin);
        Bukkit.getScheduler().runTaskTimer(plugin, this::checkFlyingProjectiles, FLYING_PROJECTILE_CHECK_TICKS, FLYING_PROJECTILE_CHECK_TICKS);
        Bukkit.getScheduler().runTaskTimer(plugin, this::sweepAll, fullSweepTicks, fullSweepTicks);
        Bukkit.getScheduler().runTaskTimer(plugin, this::report, REPORT_PERIOD_TICKS, REPORT_PERIOD_TICKS);
    }

    /**
     * @return whether the height is inside the world or no further outside it than the margin; false for NaN
     */
    static boolean isWithinReach(double y, int minHeight, int maxHeight, int margin) {
        return y >= (double) minHeight - margin && y <= (double) maxHeight + margin;
    }

    @EventHandler(ignoreCancelled = true, priority = EventPriority.MONITOR)
    public void onEntityMove(EntityMoveEvent event) {
        Location to = event.getTo();
        if (!isWithinReach(to.getWorld(), to.getY())) removeUnlessKept(event.getEntity());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onEntitiesLoad(EntitiesLoadEvent event) {
        World world = event.getWorld();
        for (Entity entity : event.getEntities()) {
            if (!isWithinReach(world, entity.getY())) removeUnlessKept(entity);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onEntityAddToWorld(EntityAddToWorldEvent event) {
        if (event.getEntity() instanceof Fireball projectile) this.flyingProjectiles.add(projectile);
    }

    private void checkFlyingProjectiles() {
        Iterator<Fireball> iterator = this.flyingProjectiles.iterator();
        while (iterator.hasNext()) {
            Fireball projectile = iterator.next();
            if (!projectile.isValid()) {
                iterator.remove(); // hit something, despawned or unloaded; a reload adds it again
            } else if (!isWithinReach(projectile.getWorld(), projectile.getY())) {
                removeUnlessKept(projectile);
                iterator.remove();
            }
        }
    }

    private void sweepAll() {
        long started = System.nanoTime();
        int checked = 0;
        for (World world : Bukkit.getWorlds()) {
            List<Entity> entities = world.getEntities();
            checked += entities.size();
            for (Entity entity : entities) {
                if (!isWithinReach(world, entity.getY())) removeUnlessKept(entity);
            }
        }
        this.latestFullSweep = String.format(Locale.ROOT, "%d entities in %.2f ms",
                checked, (System.nanoTime() - started) / NANOS_PER_MILLISECOND);
    }

    private boolean isWithinReach(World world, double y) {
        return isWithinReach(y, world.getMinHeight(), world.getMaxHeight(), this.margin);
    }

    private void removeUnlessKept(Entity entity) {
        if (entity instanceof Player || !entity.isValid() || this.ignoredEntities.contains(entity.getType())) return;
        if (ridesPlayer(entity) || carriesPlayer(entity)) return;

        Location location = entity.getLocation();
        entity.remove();
        this.removedSinceReport.merge(entity.getType(), 1, Integer::sum);
        this.latestRemovalPlace = String.format(Locale.ROOT, "%s %.0f %.0f %.0f",
                location.getWorld().getName(), location.getX(), location.getY(), location.getZ());
    }

    private static boolean ridesPlayer(Entity entity) {
        for (Entity vehicle = entity.getVehicle(); vehicle != null; vehicle = vehicle.getVehicle()) {
            if (vehicle instanceof Player) return true;
        }
        return false;
    }

    private static boolean carriesPlayer(Entity entity) {
        for (Entity passenger : entity.getPassengers()) {
            if (passenger instanceof Player || carriesPlayer(passenger)) return true;
        }
        return false;
    }

    // At most one console line a minute, so a purge of a whole plot is one line, not hundreds
    private void report() {
        if (this.removedSinceReport.isEmpty()) return;

        int removed = this.removedSinceReport.values().stream().mapToInt(Integer::intValue).sum();
        String types = this.removedSinceReport.entrySet().stream()
                .sorted(Map.Entry.<EntityType, Integer>comparingByValue().reversed())
                .limit(MAX_TYPES_IN_REPORT)
                .map(entry -> entry.getKey().name().toLowerCase(Locale.ROOT) + " " + entry.getValue())
                .collect(Collectors.joining(", "));
        this.logger.info(String.format(Locale.ROOT,
                "[Outside World Remover] Removed %d entities more than %d blocks outside their world's height (%s), "
                        + "the latest at %s; the latest full sweep: %s",
                removed, this.margin, types, this.latestRemovalPlace,
                this.latestFullSweep == null ? "none yet" : this.latestFullSweep));
        this.removedSinceReport.clear();
    }
}
