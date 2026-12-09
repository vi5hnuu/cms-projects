package com.example.collab;

/**
 * Operational transformation on plain text, for comparison with {@link CrdtDoc}; the server doesn't use it.
 * Edits carry positions, so a concurrent edit must be rewritten (transformed) before it is applied.
 * With a central server only TP1 is needed: apply(apply(s, a), transform(b, a)) equals
 * apply(apply(s, b), transform(a, b)). OtTest checks that on random pairs.
 */
public final class Ot {
    private Ot() {}

    public sealed interface Edit {}

    /** Insert text at pos; site breaks ties between inserts at the same position (smaller site first). */
    public record Insert(int pos, String text, String site) implements Edit {}

    /** Delete the one character at pos. */
    public record Delete(int pos) implements Edit {}

    /** What a delete becomes when the other edit already deleted the same character. */
    public record Noop() implements Edit {}

    public static String apply(String doc, Edit e) {
        return switch (e) {
            case Insert i -> doc.substring(0, i.pos()) + i.text() + doc.substring(i.pos());
            case Delete d -> doc.substring(0, d.pos()) + doc.substring(d.pos() + 1);
            case Noop n -> doc;
        };
    }

    /** Rewrites op so it can be applied after other; both were made on the same text. */
    public static Edit transform(Edit op, Edit other) {
        return switch (op) {
            case Noop n -> n;
            case Insert a -> switch (other) {
                case Insert b when b.pos() < a.pos() || (b.pos() == a.pos() && b.site().compareTo(a.site()) < 0) ->
                        new Insert(a.pos() + b.text().length(), a.text(), a.site());
                case Delete b when b.pos() < a.pos() -> new Insert(a.pos() - 1, a.text(), a.site());
                default -> a;
            };
            case Delete a -> switch (other) {
                case Insert b when b.pos() <= a.pos() -> new Delete(a.pos() + b.text().length());
                case Delete b when b.pos() < a.pos() -> new Delete(a.pos() - 1);
                case Delete b when b.pos() == a.pos() -> new Noop();
                default -> a;
            };
        };
    }
}
