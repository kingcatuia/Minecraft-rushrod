package vn.uiacat.umcp.paper.tools;

import java.util.LinkedHashSet;
import java.util.Set;
import vn.uiacat.umcp.paper.PaperSettings;

/**
 * Blocks and items AI tools may never place or hand out, whoever the AI is working for. The base list
 * holds what can run commands or edit structure data (a command block is a way to run commands as the console, so
 * letting an AI create one would defeat every other limit). {@code tools.denied-blocks} / {@code tools.denied-items}
 * add to it; nothing in the configuration can remove from it.
 */
public final class BlockPolicy {
    /** Namespace-less keys. Names that do not exist in a given Minecraft version are harmless. */
    public static final Set<String> BASE_DENIED = Set.of(
            "command_block", "chain_command_block", "repeating_command_block", "command_block_minecart",
            "structure_block", "jigsaw", "debug_stick", "test_block", "test_instance_block");

    private final Set<String> blocks;
    private final Set<String> items;

    public BlockPolicy(Set<String> extraBlocks, Set<String> extraItems) {
        this.blocks = union(extraBlocks);
        this.items = union(extraItems);
    }

    private static Set<String> union(Set<String> extra) {
        Set<String> all = new LinkedHashSet<>(BASE_DENIED);
        if (extra != null) {
            all.addAll(extra);
        }
        return Set.copyOf(all);
    }

    public boolean blockDenied(String key) {
        return blocks.contains(PaperSettings.normalizeKey(key));
    }

    public boolean itemDenied(String key) {
        return items.contains(PaperSettings.normalizeKey(key));
    }
}
