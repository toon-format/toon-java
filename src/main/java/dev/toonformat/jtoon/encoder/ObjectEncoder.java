package dev.toonformat.jtoon.encoder;

import dev.toonformat.jtoon.EncodeOptions;
import dev.toonformat.jtoon.KeyFolding;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import static dev.toonformat.jtoon.util.Constants.DOT;
import static dev.toonformat.jtoon.util.Constants.COLON;
import static dev.toonformat.jtoon.util.Constants.SPACE;

/**
 * Handles encoding of JSON objects to TOON format.
 * Recursively encodes nested objects and delegates arrays to ArrayEncoder.
 */
public final class ObjectEncoder {

    private ObjectEncoder() {
        throw new UnsupportedOperationException("Utility class cannot be instantiated");
    }

    /**
     * Encodes an ObjectNode to TOON format.
     *
     * @param value           The ObjectNode to encode
     * @param writer          LineWriter for accumulating output
     * @param depth           Current indentation depth
     * @param options         Encoding options
     * @param rootLiteralKeys optional set of dotted keys at the root level to avoid collisions
     * @param pathPrefix      optional parent dotted path (for absolute collision checks)
     * @param remainingDepth  optional override for the remaining depth
     * @param blockedKeys     contains only keys that have undergone a successful flattening
     */
    public static void encodeObject(final ObjectNode value,
                                     final LineWriter writer,
                                     final int depth,
                                     final EncodeOptions options,
                                     final @Nullable Set<String> rootLiteralKeys,
                                     final @Nullable String pathPrefix,
                                     final @Nullable Integer remainingDepth,
                                     final @Nullable Set<String> blockedKeys) {
        final int effectiveFlattenDepth = remainingDepth != null ? remainingDepth : options.flattenDepth();

        // Single-pass collection: gather sibling keys and optionally dotted keys at root level
        final Set<String> siblings = new LinkedHashSet<>();
        if (depth == 0 && rootLiteralKeys != null) {
            rootLiteralKeys.clear();
            for (final Map.Entry<String, JsonNode> entry : value.properties()) {
                final String key = entry.getKey();
                siblings.add(key);
                if (key.contains(DOT)) {
                    rootLiteralKeys.add(key);
                }
            }
        } else {
            for (final Map.Entry<String, JsonNode> entry : value.properties()) {
                siblings.add(entry.getKey());
            }
        }

        // Encode each field
        for (final Map.Entry<String, JsonNode> entry : value.properties()) {
            encodeKeyValuePair(entry.getKey(), entry.getValue(), writer, depth, options, siblings, rootLiteralKeys,
                               pathPrefix, effectiveFlattenDepth, blockedKeys);
        }
    }

    /**
     * Encodes a key-value pair in an object.
     *
     * @param key             the key name
     * @param value           the value to encode
     * @param writer          the LineWriter for accumulating output
     * @param depth           the current indentation depth
     * @param options         encoding options
     * @param siblings        set of sibling keys for collision detection
     * @param rootLiteralKeys optional set of dotted keys at the root level to avoid collisions
     * @param pathPrefix      optional parent dotted path (for absolute collision checks)
     * @param flattenDepth    optional override for depth limit
     * @param blockedKeys     contains only keys that have undergone a successful flattening
     */
    // Internal encoder-state helper: the parameters are the encoder state threaded
    // through the recursive encode calls. Grouping them into a context object is a
    // separate refactor; see TooManyParameters in gradle/errorprone.gradle.
    @SuppressWarnings("TooManyParameters")
    public static void encodeKeyValuePair(final String key,
                                            final JsonNode value,
                                            final LineWriter writer,
                                            final int depth,
                                            final EncodeOptions options,
                                            final Set<String> siblings,
                                            final @Nullable Set<String> rootLiteralKeys,
                                            final @Nullable String pathPrefix,
                                            final @Nullable Integer flattenDepth,
                                            final @Nullable Set<String> blockedKeys
    ) {
        if (key == null) {
            return;
        }
        final String encodedKey = PrimitiveEncoder.encodeKey(key);
        final String currentPath = pathPrefix != null ? pathPrefix + DOT + key : key;
        final int effectiveFlattenDepth = flattenDepth != null && flattenDepth > 0
                ? flattenDepth
                : options.flattenDepth();
        final int remainingDepth = effectiveFlattenDepth - depth;
        EncodeOptions currentOptions = options;

        if (shouldTryFlatten(key, siblings, blockedKeys, remainingDepth, currentOptions)) {
            currentOptions = tryFlatten(key, value, writer, depth, currentOptions, rootLiteralKeys, pathPrefix,
                                        blockedKeys, remainingDepth, siblings);
            if (currentOptions == null) {
                return;
            }
        }

        dispatchValueEncoding(encodedKey, currentPath, key, value, writer, depth, currentOptions,
                              rootLiteralKeys, effectiveFlattenDepth, blockedKeys);
    }

    /**
     * Returns whether the flattening preconditions hold: a positive
     * remaining depth, sibling collisions, unblocked key, non-null block
     * set and a SAFE flatten strategy.
     */
    private static boolean shouldTryFlatten(final String key,
            final Set<String> siblings, final @Nullable Set<String> blockedKeys,
            final int remainingDepth, final EncodeOptions options) {
        return remainingDepth > 0
            && !siblings.isEmpty()
            && blockedKeys != null
            && !blockedKeys.contains(key)
            && KeyFolding.SAFE == options.flatten();
    }

    /**
     * Attempts to fold the key chain and flatten the folded object.
     *
     * @return the changed EncodeOptions, null when encoding was completed
     *         by flattening, or the unchanged options when folding failed
     */
    private static @Nullable EncodeOptions tryFlatten(final String key, final JsonNode value,
            final LineWriter writer, final int depth, final EncodeOptions options,
            final @Nullable Set<String> rootLiteralKeys, final @Nullable String pathPrefix,
            final @Nullable Set<String> blockedKeys, final int remainingDepth, final Set<String> siblings) {
        if (blockedKeys == null) {
            return options;
        }
        final Flatten.FoldResult foldResult = Flatten.tryFoldKeyChain(key, value, siblings, rootLiteralKeys,
                                                                      pathPrefix, remainingDepth);
        if (foldResult == null) {
            return options;
        }
        return flatten(key, foldResult, writer, depth, options, rootLiteralKeys, pathPrefix, blockedKeys,
                       remainingDepth);
    }

    /**
     * Dispatches the value encoding by node type: primitive, array or
     * object (with keyed-tabular detection).
     */
    private static void dispatchValueEncoding(final String encodedKey, final String currentPath,
            final String key, final JsonNode value, final LineWriter writer, final int depth,
            final EncodeOptions options, final @Nullable Set<String> rootLiteralKeys,
            final int effectiveFlattenDepth, final @Nullable Set<String> blockedKeys) {
        if (value.isValueNode()) {
            writer.push(depth, encodedKey + COLON + SPACE
                + PrimitiveEncoder.encodePrimitive(value, options.delimiter().toString()));
        }
        if (value.isArray()) {
            ArrayEncoder.encodeArray(key, (ArrayNode) value, writer, depth, options);
        }
        if (value.isObject()) {
            final ObjectNode objValue = (ObjectNode) value;
            final List<TabularField> keyedFields = KeyedObjectEncoder.detectKeyedFields(objValue);
            if (!keyedFields.isEmpty()) {
                KeyedObjectEncoder.encodeKeyedTabularObject(key, objValue, keyedFields, writer, depth, options);
                return;
            }
            writer.push(depth, encodedKey + COLON);
            if (!objValue.isEmpty()) {
                encodeObject(objValue, writer, depth + 1, options, rootLiteralKeys, currentPath,
                             effectiveFlattenDepth, blockedKeys);
            }
        }
    }

    /**
     * Extract to flatten methode for better maintenance.
     *
     * @param key             the key name
     * @param foldResult      the result of the folding
     * @param writer          the LineWriter for accumulating output
     * @param depth           the current indentation depth
     * @param options         encoding options
     * @param rootLiteralKeys optional set of dotted keys at the root level to avoid collisions
     * @param pathPrefix      optional parent dotted path (for absolute collision checks)
     * @param blockedKeys     contains only keys that have undergone a successful flattening
     * @param remainingDepth  the depth that remind to the limit
     * @return EncodeOptions changes for Case 2
     */
    private static @Nullable EncodeOptions flatten(final String key,
                                          final Flatten.FoldResult foldResult,
                                          final LineWriter writer,
                                          final int depth,
                                          final EncodeOptions options,
                                          final @Nullable Set<String> rootLiteralKeys,
                                          final @Nullable String pathPrefix,
                                          final Set<String> blockedKeys,
                                          final int remainingDepth) {
        final String foldedKey = foldResult.foldedKey();
        EncodeOptions currentOptions = options;

        // prevent second folding pass
        blockedKeys.add(key);
        blockedKeys.add(foldedKey);

        final String encodedFoldedKey = PrimitiveEncoder.encodeKey(foldedKey);
        final JsonNode remainder = foldResult.remainder();

        // Case 1: Fully folded to a leaf value
        if (remainder == null) {
            handleFullyFoldedLeaf(foldResult, writer, depth, currentOptions, encodedFoldedKey);
            return null;
        }

        // Case 2: Partially folded with a tail object
        if (remainder.isObject()) {
            writer.push(depth, indentedLine(depth, encodedFoldedKey + COLON, currentOptions.indent()));

            final String foldedPath = pathPrefix != null ? String.join(DOT, pathPrefix, foldedKey) : foldedKey;
            int newRemainingDepth = remainingDepth - foldResult.segmentCount();

            if (newRemainingDepth <= 0) {
                // Pass "-1" if remainingDepth is exhausted and set the encoding in the option to false.
                // to encode normally without flattening
                newRemainingDepth = -1;
                currentOptions = new EncodeOptions(currentOptions.indent(), currentOptions.delimiter(),
                                                   KeyFolding.OFF,
                                                   currentOptions.flattenDepth());
            }

            encodeObject((ObjectNode) remainder, writer, depth + 1, currentOptions, rootLiteralKeys, foldedPath,
                         newRemainingDepth, blockedKeys);
            return null;
        }

        return currentOptions;
    }

    private static void handleFullyFoldedLeaf(final Flatten.FoldResult foldResult,
                                              final LineWriter writer,
                                              final int depth,
                                              final EncodeOptions options,
                                              final String encodedFoldedKey) {
        final JsonNode leaf = foldResult.leafValue();

        if (leaf == null) {
            return;
        }

        // Primitive
        if (leaf.isValueNode()) {
            writer.push(depth,
                indentedLine(depth,
                    encodedFoldedKey + COLON + SPACE
                        + PrimitiveEncoder.encodePrimitive(leaf, options.delimiter().toString()),
                    options.indent()));
            return;
        }

        // Array
        if (leaf.isArray()) {
            ArrayEncoder.encodeArray(foldResult.foldedKey(), (ArrayNode) leaf, writer, depth, options);
            return;
        }

        // Object
        if (leaf.isObject()) {
            writer.push(depth, indentedLine(depth, encodedFoldedKey + COLON, options.indent()));
            if (!leaf.isEmpty()) {
                encodeObject((ObjectNode) leaf, writer, depth + 1, options, null, null, null, null);
            }
        }
    }

    private static String indentedLine(final int depth, final String content, final int indentSize) {
        return "%s%s".formatted(" ".repeat(indentSize * depth), content);
    }
}
