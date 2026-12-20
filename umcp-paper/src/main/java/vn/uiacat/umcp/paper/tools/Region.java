package vn.uiacat.umcp.paper.tools;

import java.util.ArrayList;
import java.util.List;

/**
 * An axis-aligned box of block coordinates (both corners inclusive), with the arithmetic {@code fill_blocks} needs:
 * an overflow-safe volume, the chunks it touches, and a cursor that walks it bottom-up so the work can be split into
 * per-tick batches. Pure Java: no Minecraft types.
 */
public final class Region {
    public final int minX;
    public final int minY;
    public final int minZ;
    public final int maxX;
    public final int maxY;
    public final int maxZ;

    private Region(int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {
        this.minX = minX;
        this.minY = minY;
        this.minZ = minZ;
        this.maxX = maxX;
        this.maxY = maxY;
        this.maxZ = maxZ;
    }

    /** The box between two corners given in any order. */
    public static Region of(int x1, int y1, int z1, int x2, int y2, int z2) {
        return new Region(Math.min(x1, x2), Math.min(y1, y2), Math.min(z1, z2),
                Math.max(x1, x2), Math.max(y1, y2), Math.max(z1, z2));
    }

    public long sizeX() {
        return (long) maxX - minX + 1;
    }

    public long sizeY() {
        return (long) maxY - minY + 1;
    }

    public long sizeZ() {
        return (long) maxZ - minZ + 1;
    }

    /** Number of blocks, or {@link Long#MAX_VALUE} if it does not fit in a long. */
    public long volume() {
        try {
            return Math.multiplyExact(Math.multiplyExact(sizeX(), sizeY()), sizeZ());
        } catch (ArithmeticException e) {
            return Long.MAX_VALUE;
        }
    }

    public boolean contains(int x, int y, int z) {
        return x >= minX && x <= maxX && y >= minY && y <= maxY && z >= minZ && z <= maxZ;
    }

    /** Number of chunk columns the box touches (chunks are 16x16 blocks; negative coordinates floor correctly). */
    public long chunkCount() {
        long cx = ((long) (maxX >> 4)) - (minX >> 4) + 1;
        long cz = ((long) (maxZ >> 4)) - (minZ >> 4) + 1;
        return cx * cz;
    }

    /** The chunk columns as {x, z} pairs, at most {@code limit} of them. */
    public List<int[]> chunks(int limit) {
        List<int[]> out = new ArrayList<>();
        for (int cx = minX >> 4; cx <= (maxX >> 4); cx++) {
            for (int cz = minZ >> 4; cz <= (maxZ >> 4); cz++) {
                if (out.size() >= limit) {
                    return out;
                }
                out.add(new int[] {cx, cz});
            }
        }
        return out;
    }

    /** Walks the box bottom layer first, then row by row (z), x fastest. */
    public Cursor cursor() {
        return new Cursor(this);
    }

    public static final class Cursor {
        private final Region region;
        private int x;
        private int y;
        private int z;
        private boolean started;
        private boolean done;

        private Cursor(Region region) {
            this.region = region;
        }

        public int x() {
            return x;
        }

        public int y() {
            return y;
        }

        public int z() {
            return z;
        }

        /** Moves to the next block; false once the box is exhausted. */
        public boolean advance() {
            if (done) {
                return false;
            }
            if (!started) {
                started = true;
                x = region.minX;
                y = region.minY;
                z = region.minZ;
                return true;
            }
            if (x < region.maxX) {
                x++;
                return true;
            }
            x = region.minX;
            if (z < region.maxZ) {
                z++;
                return true;
            }
            z = region.minZ;
            if (y < region.maxY) {
                y++;
                return true;
            }
            done = true;
            return false;
        }
    }
}
