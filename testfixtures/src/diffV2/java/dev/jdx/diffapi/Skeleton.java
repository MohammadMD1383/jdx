package dev.jdx.diffapi;

/**
 * Target for {@code ABSTRACT_METHOD_ADDED} (issue #346): v2 adds one more abstract
 * method to a class anyone could already extend.
 */
public abstract class Skeleton {

    /** Abstract on both sides. */
    public abstract String alwaysAbstract();

    /** New here: a subclass compiled against v1 has no implementation. */
    public abstract String alsoAbstract();
}
