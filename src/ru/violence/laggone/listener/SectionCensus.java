package ru.violence.laggone.listener;

import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;

import java.util.Arrays;

/**
 * One chunk's entities counted by section for the move check of {@link EntitySectionLimiter}: the entities the section
 * limit counts (those that are not sensitive), and the entities of each type a custom limit names, by section and in
 * the whole chunk.
 */
final class SectionCensus {
    private final int minSection;
    private final int[] limited;
    private final int[][] typed;
    private final int[] typedInChunk;
    /**
     * Sections below or above the world's height, each counted on its own as inside the world: the section limit,
     * then each custom type. A creature levitated millions of blocks up stands in such a section; sizing the arrays to
     * reach it cost tens of megabytes a chunk every tick. Null until a census meets one.
     */
    private Int2ObjectOpenHashMap<int[]> outside;

    SectionCensus(int minSection, int sections, int types) {
        this.minSection = minSection;
        this.limited = new int[sections];
        this.typed = new int[types][sections];
        this.typedInChunk = new int[types];
    }

    /**
     * @param type the entity's custom type index, or -1 if no custom limit names its type
     */
    void add(int section, boolean limitedEntity, int type, int delta) {
        int i = index(section);
        if (i >= 0) {
            if (limitedEntity) this.limited[i] += delta;
            if (type >= 0) this.typed[type][i] += delta;
        } else {
            int[] counts = outsideCounts(section);
            if (limitedEntity) counts[0] += delta;
            if (type >= 0) counts[1 + type] += delta;
        }
        if (type >= 0) this.typedInChunk[type] += delta;
    }

    int limited(int section) {
        int i = index(section);
        if (i >= 0) return this.limited[i];
        int[] counts = this.outside == null ? null : this.outside.get(section);
        return counts == null ? 0 : counts[0];
    }

    int typed(int type, int section) {
        int i = index(section);
        if (i >= 0) return this.typed[type][i];
        int[] counts = this.outside == null ? null : this.outside.get(section);
        return counts == null ? 0 : counts[1 + type];
    }

    int typedInChunk(int type) {
        return this.typedInChunk[type];
    }

    // The array index of a section inside the world's height, or -1 for one below or above it
    private int index(int section) {
        long i = (long) section - this.minSection;
        return i >= 0 && i < this.limited.length ? (int) i : -1;
    }

    private int[] outsideCounts(int section) {
        if (this.outside == null) this.outside = new Int2ObjectOpenHashMap<>();
        int[] counts = this.outside.get(section);
        if (counts == null) {
            counts = new int[1 + this.typed.length];
            this.outside.put(section, counts);
        }
        return counts;
    }

    @Override
    public String toString() {
        return "SectionCensus{minSection=" + this.minSection + ", limited=" + Arrays.toString(this.limited)
                + ", outside=" + (this.outside == null ? "{}" : this.outside.keySet()) + "}";
    }
}
