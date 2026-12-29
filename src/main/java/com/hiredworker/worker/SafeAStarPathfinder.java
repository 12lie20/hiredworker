package com.hiredworker.worker;

import net.minecraft.util.math.BlockPos;

import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Fully thread-isolated A* pathfinder operating strictly on an immutable WorldSnapshot.
 * Features:
 * - 2-block VoxelShape clearance checks.
 * - Forbids diagonal corner-cutting between walls.
 * - Stops within reach (3.5-4.0 blocks) when requested.
 * - Partial Path Stitching: if maxNodes is hit, returns path to the closest node reached.
 */
public final class SafeAStarPathfinder {
    private static final int MAX_NODES = 2400;
    private static final int MAX_DROP = 3;
    private static final int[][] DIRECTIONS = {
            {1, 0}, {-1, 0}, {0, 1}, {0, -1},
            {1, 1}, {1, -1}, {-1, 1}, {-1, -1}
    };

    private static final ExecutorService EXECUTOR = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "hiredworker-pathfinder");
        t.setDaemon(true);
        return t;
    });

    private SafeAStarPathfinder() {
    }

    public record PathResult(List<BlockPos> nodes, boolean partial, boolean foundGoal) {
        public static final PathResult EMPTY = new PathResult(Collections.emptyList(), false, false);

        public boolean isEmpty() {
            return nodes.isEmpty();
        }
    }

    public static CompletableFuture<PathResult> findPathAsync(
            WorldSnapshot snapshot, BlockPos start, BlockPos goal, double acceptRadius) {
        final BlockPos immutableStart = start.toImmutable();
        final BlockPos immutableGoal = goal.toImmutable();
        return CompletableFuture.supplyAsync(
                () -> compute(snapshot, immutableStart, immutableGoal, acceptRadius),
                EXECUTOR
        );
    }

    private static PathResult compute(WorldSnapshot snapshot, BlockPos start, BlockPos goal, double acceptRadius) {
        if (!snapshot.inBounds(start.getX(), start.getY(), start.getZ())) {
            return PathResult.EMPTY;
        }
        double acceptSq = acceptRadius * acceptRadius;

        PriorityQueue<Node> open = new PriorityQueue<>(Comparator.comparingDouble(n -> n.f));
        Map<Long, Node> allNodes = new HashMap<>();
        Set<Long> closed = new HashSet<>();

        Node startNode = new Node(start.getX(), start.getY(), start.getZ(), 0.0, heuristic(start, goal), null);
        open.add(startNode);
        allNodes.put(pack(start.getX(), start.getY(), start.getZ()), startNode);

        Node bestPartial = startNode;
        double bestH = startNode.h;
        int expanded = 0;

        while (!open.isEmpty() && expanded < MAX_NODES) {
            Node current = open.poll();
            long cKey = pack(current.x, current.y, current.z);
            if (!closed.add(cKey)) {
                continue;
            }
            expanded++;

            double distSq = distSq(current.x, current.y, current.z, goal.getX(), goal.getY(), goal.getZ());
            if (distSq <= acceptSq) {
                return new PathResult(reconstruct(current), false, true);
            }
            if (current.h < bestH) {
                bestH = current.h;
                bestPartial = current;
            }

            for (int[] d : DIRECTIONS) {
                int dx = d[0];
                int dz = d[1];
                boolean diagonal = dx != 0 && dz != 0;

                // Prevent diagonal corner-cutting between two walls.
                if (diagonal) {
                    if (!snapshot.isSafeForStep(current.x + dx, current.y, current.z)
                            || !snapshot.isSafeForStep(current.x, current.y, current.z + dz)) {
                        continue;
                    }
                }

                int nx = current.x + dx;
                int nz = current.z + dz;
                int ny = findStepY(snapshot, current.x, current.y, current.z, nx, nz);
                if (ny == Integer.MIN_VALUE) {
                    continue;
                }
                if (snapshot.isHazard(nx, ny, nz) || snapshot.isHazard(nx, ny + 1, nz)
                        || snapshot.isHazard(nx, ny - 1, nz)) {
                    continue;
                }

                long nKey = pack(nx, ny, nz);
                if (closed.contains(nKey)) {
                    continue;
                }

                double moveCost = diagonal ? 1.414 : 1.0;
                if (ny > current.y) {
                    moveCost += 0.5;
                } else if (ny < current.y) {
                    moveCost += 0.25 * (current.y - ny);
                }
                if (snapshot.get(nx, ny, nz) == WorldSnapshot.WATER) {
                    moveCost += 1.5;
                }
                if (snapshot.get(nx, ny, nz) == WorldSnapshot.FOLIAGE) {
                    moveCost += 2.0;
                }
                if (snapshot.get(nx, ny + 1, nz) == WorldSnapshot.FOLIAGE) {
                    moveCost += 2.0;
                }

                double g = current.g + moveCost;
                Node existing = allNodes.get(nKey);
                if (existing != null && g >= existing.g) {
                    continue;
                }
                double h = heuristic(nx, ny, nz, goal.getX(), goal.getY(), goal.getZ());
                Node next = new Node(nx, ny, nz, g, h, current);
                allNodes.put(nKey, next);
                open.add(next);
            }
        }

        // Partial Path Stitching: return progress toward the closest node reached.
        if (bestPartial != startNode) {
            return new PathResult(reconstruct(bestPartial), true, false);
        }
        return PathResult.EMPTY;
    }

    private static int findStepY(WorldSnapshot snapshot, int cx, int cy, int cz, int nx, int nz) {
        // Walk flat
        if (snapshot.canStandAt(nx, cy, nz)) {
            return cy;
        }
        // Step up 1 block (needs headroom above current position)
        if (snapshot.isPassableBody(cx, cy + 2, cz) && snapshot.canStandAt(nx, cy + 1, nz)) {
            return cy + 1;
        }
        // Step/drop down safely up to MAX_DROP blocks
        for (int drop = 1; drop <= MAX_DROP; drop++) {
            int ty = cy - drop;
            // Ensure vertical shaft above landing spot is clear
            boolean shaftClear = true;
            for (int sy = cy; sy > ty; sy--) {
                if (!snapshot.isPassableBody(nx, sy, nz)) {
                    shaftClear = false;
                    break;
                }
            }
            if (!shaftClear) {
                break;
            }
            if (snapshot.canStandAt(nx, ty, nz)) {
                return ty;
            }
        }
        return Integer.MIN_VALUE;
    }

    private static List<BlockPos> reconstruct(Node end) {
        if (end.parent == null) {
            return Collections.emptyList();
        }
        List<BlockPos> path = new ArrayList<>();
        Node curr = end;
        while (curr != null) {
            path.add(new BlockPos(curr.x, curr.y, curr.z));
            curr = curr.parent;
        }
        Collections.reverse(path);
        // Drop the start node itself so index 0 is the next step to walk toward.
        if (path.size() > 1) {
            path.remove(0);
        }
        return path;
    }

    private static double heuristic(BlockPos a, BlockPos b) {
        return heuristic(a.getX(), a.getY(), a.getZ(), b.getX(), b.getY(), b.getZ());
    }

    private static double heuristic(int ax, int ay, int az, int bx, int by, int bz) {
        double dx = ax - bx;
        double dy = (ay - by) * 1.1;
        double dz = az - bz;
        return Math.sqrt(dx * dx + dy * dy + dz * dz);
    }

    private static double distSq(int ax, int ay, int az, int bx, int by, int bz) {
        double dx = ax - bx;
        double dy = ay - by;
        double dz = az - bz;
        return dx * dx + dy * dy + dz * dz;
    }

    private static long pack(int x, int y, int z) {
        return BlockPos.asLong(x, y, z);
    }

    private static final class Node {
        final int x, y, z;
        final double g;
        final double h;
        final double f;
        final Node parent;

        Node(int x, int y, int z, double g, double h, Node parent) {
            this.x = x;
            this.y = y;
            this.z = z;
            this.g = g;
            this.h = h;
            this.f = g + h;
            this.parent = parent;
        }
    }
}
