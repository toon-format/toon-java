package dev.toonformat.jtoon.encoder;

import dev.toonformat.jtoon.util.StringEscaper;
import dev.toonformat.jtoon.util.StringValidator;
import org.jspecify.annotations.Nullable;
import tools.jackson.core.io.NumberOutput;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.NumericNode;
import java.math.BigDecimal;
import java.util.Collection;
import java.util.List;
import static dev.toonformat.jtoon.util.Constants.NULL_LITERAL;
import static dev.toonformat.jtoon.util.Constants.DOUBLE_QUOTE;

/**
 * Encodes primitive values and object keys for TOON format.
 * Delegates validation to StringValidator, escaping to StringEscaper,
 * and header formatting to HeaderFormatter.
 */
public final class PrimitiveEncoder {

    private static final int INITIAL_BUFFER_SIZE = 128;

    private PrimitiveEncoder() {
        throw new UnsupportedOperationException("Utility class cannot be instantiated");
    }

    /**
     * Encodes a primitive JsonNode value.
     *
     * @param value     the primitive value to encode
     * @param delimiter the delimiter to use (for string validation)
     * @return the encoded string representation
     */
    public static String encodePrimitive(final JsonNode value, final String delimiter) {
        return encodePrimitive(value, delimiter, false);
    }

    /**
     * Encodes a primitive JsonNode, applying the §7.2 quoting rules for the
     * given position.
     *
     * @param value         the primitive value to encode
     * @param delimiter     the delimiter to use (for string validation)
     * @param rootPrimitive whether the value sits in root primitive position (§5)
     * @return the encoded string representation
     */
    private static String encodePrimitive(final JsonNode value, final String delimiter,
            final boolean rootPrimitive) {
        return switch (value.getNodeType()) {
            case BOOLEAN -> String.valueOf(value.asBoolean());
            case NUMBER -> encodeNumber(value);
            case STRING -> encodeStringLiteral(value.asString(), delimiter, rootPrimitive);
            default -> NULL_LITERAL;
        };
    }

    /**
     * Encodes a primitive in root primitive position (§5), where the quoting
     * rules of §7.2 apply with the additional root-only constraints.
     *
     * @param value     the primitive root value to encode
     * @param delimiter the delimiter to use (for string validation)
     * @return the encoded string representation
     */
    public static String encodeRootPrimitive(final JsonNode value, final String delimiter) {
        return encodePrimitive(value, delimiter, true);
    }

    /**
     * Encodes a number JsonNode to plain decimal format (no scientific notation).
     * Ensures LLM-safe output by converting all numbers to plain decimal
     * representation.
     */
    private static String encodeNumber(final JsonNode value) {
        if (value.isIntegralNumber()) {
            return value.asString();
        }

        // Records and other objects are converted by Jackson, which keeps
        // NaN and the infinities. TOON has no such numbers (spec §3).
        if (value instanceof NumericNode number && number.isNaN()) {
            return NULL_LITERAL;
        }

        // Preserve exact BigDecimal precision (spec §4.2) — do not round-trip
        // through Double for high-precision values.
        if (value.isBigDecimal()) {
            return stripTrailingZeros(value.decimalValue().toPlainString());
        }

        // Use Jackson's Schubfach-based number output for shortest round-trip
        // digits on Java 17 (spec §4.2). Double.toString only delivers shortest
        // digits from JDK 19+ (JDK-4511638).
        final BigDecimal decimal = new BigDecimal(NumberOutput.toString(value.doubleValue()));
        final String plainString = decimal.toPlainString();

        // Strip trailing zeros but preserve the number's mathematical value
        final String stripped = stripTrailingZeros(plainString);

        // Per spec §2: -0 MUST be normalized to 0
        if ("-0".equals(stripped)) {
            return "0";
        }

        return stripped;
    }

    /**
     * Strips trailing zeros from decimal numbers while preserving single zero after
     * decimal point.
     * Examples: "1.500" -> "1.5", "1.0" -> "1", "0.000001" -> "0.000001"
     */
    private static String stripTrailingZeros(final String value) {
        final int dotIndex = value.indexOf('.');
        if (dotIndex < 0) {
            return value;
        }

        int lastNonZero = value.length() - 1;
        while (lastNonZero > dotIndex && value.charAt(lastNonZero) == '0') {
            lastNonZero--;
        }

        if (lastNonZero == dotIndex) {
            return value.substring(0, dotIndex);
        }

        return value.substring(0, lastNonZero + 1);
    }

    /**
     * Encodes a string literal, quoting if necessary.
     * Delegates validation to StringValidator and escaping to StringEscaper.
     *
     * @param value     the string value to encode
     * @param delimiter the delimiter to use (for validation)
     * @return the encoded string, quoted if necessary
     */
    static String encodeStringLiteral(final String value, final String delimiter) {
        return encodeStringLiteral(value, delimiter, false);
    }

    /**
     * Encodes a string literal, quoting if necessary.
     * Delegates validation to StringValidator and escaping to StringEscaper.
     *
     * @param value         the string value to encode
     * @param delimiter     the delimiter to use (for validation)
     * @param rootPrimitive whether the value sits in root primitive position (§5)
     * @return the encoded string, quoted if necessary
     */
    static String encodeStringLiteral(final String value, final String delimiter, final boolean rootPrimitive) {
        requireScalarValues(value);
        final boolean safeUnquoted = rootPrimitive
            ? StringValidator.isSafeUnquotedRootPrimitive(value, delimiter)
            : StringValidator.isSafeUnquoted(value, delimiter);
        if (safeUnquoted) {
            return value;
        }

        return DOUBLE_QUOTE + StringEscaper.escape(value) + DOUBLE_QUOTE;
    }

    /**
     * Encodes an object key, quoting if necessary.
     * Delegates validation to StringValidator and escaping to StringEscaper.
     *
     * @param key the key to encode
     * @return the encoded key, quoted if necessary
     */
    public static String encodeKey(final String key) {
        requireScalarValues(key);
        if (StringValidator.isValidUnquotedKey(key)) {
            return key;
        }

        return DOUBLE_QUOTE + StringEscaper.escape(key) + DOUBLE_QUOTE;
    }

    /**
     * Rejects strings containing an unpaired surrogate, which TOON cannot
     * represent (§3).
     *
     * @param value the key or string value to check
     * @throws IllegalArgumentException if the string contains an unpaired surrogate
     */
    static void requireScalarValues(final String value) {
        int index = 0;
        while (index < value.length()) {
            final int codePoint = value.codePointAt(index);
            if (Character.getType(codePoint) == Character.SURROGATE) {
                throw new IllegalArgumentException(String.format(
                    "Cannot encode string containing an unpaired surrogate U+%04X at index %d", codePoint, index));
            }
            index += Character.charCount(codePoint);
        }
    }

    /**
     * Joins encoded primitive values with the specified delimiter.
     *
     * @param values    the list of primitive values to join
     * @param delimiter the delimiter to use between values
     * @return the joined string of encoded values
     */
    public static String joinEncodedValues(final Collection<JsonNode> values, final String delimiter) {
        if (values == null || values.isEmpty()) {
            return "";
        }

        final StringBuilder stringBuilder = new StringBuilder(INITIAL_BUFFER_SIZE);
        boolean first = true;
        for (final JsonNode node : values) {
            if (node == null) {
                continue;
            }
            if (!first) {
                stringBuilder.append(delimiter);
            }
            first = false;
            stringBuilder.append(encodePrimitive(node, delimiter));
        }
        return stringBuilder.toString();
    }

    /**
     * Formats a header for arrays and tables.
     * Delegates to HeaderFormatter for implementation.
     *
     * @param length       Array length
     * @param key          Optional key prefix
     * @param fields       Optional header fields for tabular format
     * @param delimiter    The delimiter being used
     * @return Formatted header string
     */
    public static String formatHeader(
        final int length,
        @Nullable final String key,
        @Nullable final List<TabularField> fields,
        final String delimiter) {
        return HeaderFormatter.format(length, key, fields, delimiter);
    }
}
