package me.haiztek.xray.client;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongIterator;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import me.haiztek.xray.config.XrayConfig;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.ChunkStatus;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;

import java.util.ArrayDeque;
import java.util.Collection;

public final class XrayScanner
{
    public static final XrayScanner INSTANCE = new XrayScanner();

    private static final int BLOCKS_PER_TICK = 131_072;
    private static final int SECTION_PALETTE_COST = 64;
    private static final int CHUNK_REFRESH_TICKS = 100;
    private static final int RANGE_REFRESH_TICKS = 20;
    private static final int VALIDATE_RADIUS = 8;

    private final Long2ObjectOpenHashMap<LongArrayList> results = new Long2ObjectOpenHashMap<>();
    private final LongOpenHashSet desiredChunks = new LongOpenHashSet();
    private final LongOpenHashSet queuedChunks = new LongOpenHashSet();
    private final ArrayDeque<ChunkPos> scanQueue = new ArrayDeque<>();

    private ClientLevel level;
    private ScanTask activeTask;
    private int ticks;
    private int lastDistance = -1;
    private int lastTargetRevision = -1;
    private int resultsRevision;

    private XrayScanner()
    {
    }

    public void tick(Minecraft minecraft)
    {
        ClientLevel currentLevel = minecraft.level;
        if (currentLevel == null || minecraft.player == null)
        {
            reset();
            return;
        }

        if (level != currentLevel)
        {
            reset();
            level = currentLevel;
            TargetCatalog.refresh();
            lastTargetRevision = TargetCatalog.revision();
        }

        if (TargetCatalog.refreshEnabledTargets() || lastTargetRevision != TargetCatalog.revision())
        {
            lastTargetRevision = TargetCatalog.revision();
            clearScans();
        }

        if (Boolean.FALSE.equals(XrayConfig.ENABLED.get()) || !TargetCatalog.hasEnabledTargets())
        {
            return;
        }

        int distance = XrayConfig.DISTANCE.get();
        if (distance != lastDistance || ticks % RANGE_REFRESH_TICKS == 0)
        {
            lastDistance = distance;
            updateDesiredChunks(minecraft.player.getBlockX(), minecraft.player.getBlockZ(), distance);
        }

        refreshStaggeredChunks();

        processScanBudget();
        validateNearPlayer(
                minecraft.player.getBlockX(),
                minecraft.player.getBlockY(),
                minecraft.player.getBlockZ());
        ticks++;
    }

    public void reset()
    {
        level = null;
        lastDistance = -1;
        lastTargetRevision = -1;
        ticks = 0;
        clearScans();
    }

    public void chunkLoaded(LevelChunk chunk)
    {
        if (level != null)
        {
            enqueue(chunk.getPos());
        }
    }

    public void chunkUnloaded(LevelChunk chunk)
    {
        long key = chunk.getPos().toLong();
        if (results.remove(key) != null)
        {
            resultsRevision++;
        }
        desiredChunks.remove(key);
        queuedChunks.remove(key);
        scanQueue.removeIf(pos -> pos.toLong() == key);
        if (activeTask != null && activeTask.chunkKey == key)
        {
            activeTask = null;
        }
    }

    public void invalidate(BlockPos pos)
    {
        enqueue(new ChunkPos(pos));
    }

    Collection<LongArrayList> resultChunks()
    {
        return results.values();
    }

    public int resultsRevision()
    {
        return resultsRevision;
    }

    private void updateDesiredChunks(int playerX, int playerZ, int distance)
    {
        int centerX = SectionPos.blockToSectionCoord(playerX);
        int centerZ = SectionPos.blockToSectionCoord(playerZ);
        int chunkRadius = Math.max(1, (distance + 15) / 16 + 1);
        LongOpenHashSet nextDesired = new LongOpenHashSet();

        for (int chunkX = centerX - chunkRadius; chunkX <= centerX + chunkRadius; chunkX++)
        {
            for (int chunkZ = centerZ - chunkRadius; chunkZ <= centerZ + chunkRadius; chunkZ++)
            {
                long key = ChunkPos.asLong(chunkX, chunkZ);
                if (getLoadedChunk(chunkX, chunkZ) != null)
                {
                    nextDesired.add(key);
                    if (!results.containsKey(key))
                    {
                        enqueue(new ChunkPos(chunkX, chunkZ));
                    }
                }
            }
        }

        sortQueueByDistance(centerX, centerZ);

        LongIterator resultKeys = results.keySet().iterator();
        while (resultKeys.hasNext())
        {
            if (!nextDesired.contains(resultKeys.nextLong()))
            {
                resultKeys.remove();
                resultsRevision++;
            }
        }

        scanQueue.removeIf(pos -> !nextDesired.contains(pos.toLong()));
        queuedChunks.retainAll(nextDesired);
        if (activeTask != null && !nextDesired.contains(activeTask.chunkKey))
        {
            activeTask = null;
        }

        desiredChunks.clear();
        desiredChunks.addAll(nextDesired);
    }

    /**
     * Re-enqueues each desired chunk once every CHUNK_REFRESH_TICKS, staggered by chunk key
     * so the rescan load stays flat instead of enqueueing everything on one tick.
     */
    private void refreshStaggeredChunks()
    {
        int phase = Math.floorMod(ticks, CHUNK_REFRESH_TICKS);
        LongIterator iterator = desiredChunks.iterator();
        while (iterator.hasNext())
        {
            long key = iterator.nextLong();
            if (Math.floorMod((int) (key ^ (key >>> 32)), CHUNK_REFRESH_TICKS) == phase)
            {
                enqueue(new ChunkPos(key));
            }
        }
    }

    private void enqueue(ChunkPos pos)
    {
        long key = pos.toLong();
        if (queuedChunks.add(key))
        {
            scanQueue.addLast(pos);
        }
    }

    /**
     * Orders pending scans outward from the player so nearby results appear first.
     */
    private void sortQueueByDistance(int centerX, int centerZ)
    {
        if (scanQueue.size() < 2)
        {
            return;
        }

        LongArrayList pending = new LongArrayList(scanQueue.size());
        for (ChunkPos pos : scanQueue)
        {
            pending.add(pos.toLong());
        }
        pending.sort((left, right) -> Integer.compare(
                chunkDistanceSquared(left, centerX, centerZ),
                chunkDistanceSquared(right, centerX, centerZ)));

        scanQueue.clear();
        for (int index = 0; index < pending.size(); index++)
        {
            scanQueue.addLast(new ChunkPos(pending.getLong(index)));
        }
    }

    private static int chunkDistanceSquared(long key, int centerX, int centerZ)
    {
        int dx = ChunkPos.getX(key) - centerX;
        int dz = ChunkPos.getZ(key) - centerZ;
        return dx * dx + dz * dz;
    }

    /**
     * Re-checks results within a small box around the player every tick. Vanilla fires no
     * client-side event for block changes, so this is what removes the highlight promptly
     * when the player mines a target block; distant changes wait for the staggered rescan.
     */
    private void validateNearPlayer(int playerX, int playerY, int playerZ)
    {
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        int centerX = SectionPos.blockToSectionCoord(playerX);
        int centerZ = SectionPos.blockToSectionCoord(playerZ);

        for (int chunkX = centerX - 1; chunkX <= centerX + 1; chunkX++)
        {
            for (int chunkZ = centerZ - 1; chunkZ <= centerZ + 1; chunkZ++)
            {
                LongArrayList matches = results.get(ChunkPos.asLong(chunkX, chunkZ));
                if (matches == null)
                {
                    continue;
                }

                for (int index = matches.size() - 1; index >= 0; index--)
                {
                    long packed = matches.getLong(index);
                    int x = BlockPos.getX(packed);
                    int y = BlockPos.getY(packed);
                    int z = BlockPos.getZ(packed);
                    if (Math.abs(x - playerX) > VALIDATE_RADIUS
                            || Math.abs(y - playerY) > VALIDATE_RADIUS
                            || Math.abs(z - playerZ) > VALIDATE_RADIUS)
                    {
                        continue;
                    }

                    if (!TargetCatalog.isEnabled(level.getBlockState(cursor.set(x, y, z))))
                    {
                        matches.removeLong(index);
                        resultsRevision++;
                    }
                }
            }
        }
    }

    private void processScanBudget()
    {
        int budget = BLOCKS_PER_TICK;
        while (budget > 0)
        {
            if (activeTask == null)
            {
                ChunkPos next = scanQueue.pollFirst();
                if (next == null)
                {
                    return;
                }

                queuedChunks.remove(next.toLong());
                LevelChunk chunk = getLoadedChunk(next.x, next.z);
                if (chunk == null || !desiredChunks.contains(next.toLong()))
                {
                    continue;
                }
                activeTask = new ScanTask(chunk);
            }

            budget = activeTask.scan(budget);
            if (activeTask.complete())
            {
                LongArrayList previous = results.put(activeTask.chunkKey, activeTask.matches);
                if (previous == null ? !activeTask.matches.isEmpty() : !previous.equals(activeTask.matches))
                {
                    resultsRevision++;
                }
                activeTask.observeBlockEntities();
                activeTask = null;
            }
        }
    }

    private LevelChunk getLoadedChunk(int chunkX, int chunkZ)
    {
        return level == null ? null : level.getChunkSource().getChunk(chunkX, chunkZ, ChunkStatus.FULL, false);
    }

    private void clearScans()
    {
        if (!results.isEmpty())
        {
            resultsRevision++;
        }
        results.clear();
        desiredChunks.clear();
        queuedChunks.clear();
        scanQueue.clear();
        activeTask = null;
        lastDistance = -1;
    }

    private static final class ScanTask
    {
        private final LevelChunk chunk;
        private final long chunkKey;
        private final LongArrayList matches = new LongArrayList();
        private int sectionIndex;
        private int blockIndex;

        private ScanTask(LevelChunk chunk)
        {
            this.chunk = chunk;
            this.chunkKey = chunk.getPos().toLong();
        }

        private int scan(int budget)
        {
            LevelChunkSection[] sections = chunk.getSections();
            while (budget > 0 && sectionIndex < sections.length)
            {
                LevelChunkSection section = sections[sectionIndex];
                if (blockIndex == 0 && (section.hasOnlyAir() || !section.maybeHas(TargetCatalog::isEnabled)))
                {
                    sectionIndex++;
                    budget -= Math.min(budget, SECTION_PALETTE_COST);
                    continue;
                }

                int count = Math.min(budget, LevelChunkSection.SECTION_SIZE - blockIndex);
                int sectionY = SectionPos.sectionToBlockCoord(chunk.getMinSection() + sectionIndex);
                for (int end = blockIndex + count; blockIndex < end; blockIndex++)
                {
                    int localX = blockIndex & 15;
                    int localZ = blockIndex >> 4 & 15;
                    int localY = blockIndex >> 8 & 15;
                    if (TargetCatalog.isEnabled(section.getBlockState(localX, localY, localZ)))
                    {
                        matches.add(BlockPos.asLong(
                                chunk.getPos().getMinBlockX() + localX,
                                sectionY + localY,
                                chunk.getPos().getMinBlockZ() + localZ));
                    }
                }

                budget -= count;
                if (blockIndex == LevelChunkSection.SECTION_SIZE)
                {
                    blockIndex = 0;
                    sectionIndex++;
                }
            }
            return budget;
        }

        private boolean complete()
        {
            return sectionIndex >= chunk.getSections().length;
        }

        private void observeBlockEntities()
        {
            chunk.getBlockEntities().values().forEach(TargetCatalog::observe);
        }
    }
}
