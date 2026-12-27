package org.graphiks.kalligraphie.api

/** An eight-bit, non-premultiplied color used by a portable paint graph. */
public data class GlyphColor(
    /** Red component in the inclusive range `0..255`. */
    public val red: Int,
    /** Green component in the inclusive range `0..255`. */
    public val green: Int,
    /** Blue component in the inclusive range `0..255`. */
    public val blue: Int,
    /** Alpha component in the inclusive range `0..255`. */
    public val alpha: Int = 255,
) {
    init {
        require(red in 0..255) { "red must be between 0 and 255." }
        require(green in 0..255) { "green must be between 0 and 255." }
        require(blue in 0..255) { "blue must be between 0 and 255." }
        require(alpha in 0..255) { "alpha must be between 0 and 255." }
    }
}

/** Composition operation declared by a portable paint graph. */
public enum class GlyphPaintCompositionMode {
    /** Clears source and destination. */
    CLEAR,

    /** Keeps only the source. */
    SOURCE,

    /** Keeps only the destination. */
    DESTINATION,

    /** Paint source over the current destination. */
    SOURCE_OVER,

    /** Paints the destination over the source. */
    DESTINATION_OVER,

    /** Keeps the source where it overlaps the destination. */
    SOURCE_IN,

    /** Keeps the destination where it overlaps the source. */
    DESTINATION_IN,

    /** Keeps the source where it does not overlap the destination. */
    SOURCE_OUT,

    /** Keeps the destination where it does not overlap the source. */
    DESTINATION_OUT,

    /** Paints the source only within the destination. */
    SOURCE_ATOP,

    /** Paints the destination only within the source. */
    DESTINATION_ATOP,

    /** Keeps the non-overlapping portions of source and destination. */
    XOR,

    /** Adds source and destination color components. */
    PLUS,

    /** Applies the screen blend mode. */
    SCREEN,

    /** Applies the overlay blend mode. */
    OVERLAY,

    /** Selects the darker source or destination components. */
    DARKEN,

    /** Selects the lighter source or destination components. */
    LIGHTEN,

    /** Applies the color-dodge blend mode. */
    COLOR_DODGE,

    /** Applies the color-burn blend mode. */
    COLOR_BURN,

    /** Applies the hard-light blend mode. */
    HARD_LIGHT,

    /** Applies the soft-light blend mode. */
    SOFT_LIGHT,

    /** Applies the difference blend mode. */
    DIFFERENCE,

    /** Applies the exclusion blend mode. */
    EXCLUSION,

    /** Multiplies source and destination color components. */
    MULTIPLY,

    /** Uses source hue with destination saturation and luminosity. */
    HSL_HUE,

    /** Uses source saturation with destination hue and luminosity. */
    HSL_SATURATION,

    /** Uses source hue and saturation with destination luminosity. */
    HSL_COLOR,

    /** Uses source luminosity with destination hue and saturation. */
    HSL_LUMINOSITY,
}

/** A finite point in paint-graph design space. */
public data class GlyphPaintPoint(
    /** Horizontal coordinate in design units. */
    public val x: Double,
    /** Vertical coordinate in design units. */
    public val y: Double,
) {
    init {
        require(x.isFinite()) { "x must be finite." }
        require(y.isFinite()) { "y must be finite." }
    }
}

/**
 * A finite design-space affine transform: `x' = xx*x + xy*y + dx`,
 * `y' = yx*x + yy*y + dy`.
 */
public data class GlyphAffineTransform(
    /** Horizontal scale and rotation coefficient. */
    public val xx: Double,
    /** Vertical shear and rotation coefficient. */
    public val yx: Double,
    /** Horizontal shear and rotation coefficient. */
    public val xy: Double,
    /** Vertical scale and rotation coefficient. */
    public val yy: Double,
    /** Horizontal translation in design units. */
    public val dx: Double,
    /** Vertical translation in design units. */
    public val dy: Double,
) {
    init {
        require(xx.isFinite()) { "xx must be finite." }
        require(yx.isFinite()) { "yx must be finite." }
        require(xy.isFinite()) { "xy must be finite." }
        require(yy.isFinite()) { "yy must be finite." }
        require(dx.isFinite()) { "dx must be finite." }
        require(dy.isFinite()) { "dy must be finite." }
    }

    /** Named transforms. */
    public companion object {
        /** The transform that leaves every point unchanged. */
        public val IDENTITY: GlyphAffineTransform = GlyphAffineTransform(1.0, 0.0, 0.0, 1.0, 0.0, 0.0)
    }
}

/** Extension behavior outside a color line's declared stops. */
public enum class GlyphPaintExtendMode {
    /** Extends the nearest endpoint color. */
    PAD,

    /** Repeats the color line in the same direction. */
    REPEAT,

    /** Repeats the color line while alternating its direction. */
    REFLECT,
}

/** RGB interpolation space used between the stops of a portable gradient. */
public enum class GlyphPaintInterpolationSpace {
    /** Interpolates RGB components in linear-light sRGB. */
    LINEAR_SRGB,

    /** Interpolates RGB components directly in the sRGB transfer space. */
    SRGB,
}

/** Alpha treatment used while interpolating the stops of a portable gradient. */
public enum class GlyphPaintAlphaInterpolationMode {
    /** Premultiplies RGB by each stop's effective alpha before interpolation. */
    PREMULTIPLIED,

    /** Interpolates non-premultiplied RGB and alpha separately before later compositing. */
    UNPREMULTIPLIED,
}

/** One finite color stop in a portable paint color line. */
public data class GlyphPaintColorStop(
    /** Position along the color line. */
    public val offset: Double,
    /** Non-premultiplied stop color. */
    public val color: GlyphColor,
    /** Additional stop opacity in the inclusive range `0.0..1.0`. */
    public val opacity: Double,
) {
    init {
        require(offset.isFinite()) { "offset must be finite." }
        require(opacity.isFinite() && opacity in 0.0..1.0) { "opacity must be finite and between 0 and 1." }
    }
}

/**
 * Immutable ordered stops, following [OpenType color lines](https://learn.microsoft.com/en-us/typography/opentype/spec/colr#color-lines).
 * Extension behavior and interpolation semantics are explicit consumer capabilities.
 *
 * Empty lines paint transparent black; one stop supplies its effective color everywhere.
 * At duplicate offsets, the first stop applies below the offset and the last at/above it.
 * A zero-span line with REPEAT or REFLECT paints nothing; PAD retains the duplicate-stop rule.
 */
public class GlyphPaintColorLine(
    /** Extension behavior outside the first and last stop. */
    public val extendMode: GlyphPaintExtendMode,
    colorStops: List<GlyphPaintColorStop>,
    /**
     * RGB space in which stop components are interpolated.
     *
     * [GlyphColor] remains an eight-bit, non-premultiplied sRGB literal. Consumers first convert
     * those literals to the declared space and then apply [alphaInterpolationMode].
     */
    public val interpolationSpace: GlyphPaintInterpolationSpace = GlyphPaintInterpolationSpace.LINEAR_SRGB,
    /**
     * Alpha treatment applied during interpolation.
     *
     * Effective alpha is `color.alpha / 255.0 * opacity`, where `color.alpha` is
     * [GlyphColor.alpha] and `opacity` is [GlyphPaintColorStop.opacity]. [GlyphPaintAlphaInterpolationMode.PREMULTIPLIED]
     * multiplies RGB by effective alpha before interpolation. [GlyphPaintAlphaInterpolationMode.UNPREMULTIPLIED]
     * interpolates RGB and effective alpha separately; consumers premultiply the interpolated RGB
     * only when required for subsequent compositing. The default preserves historical COLR
     * semantics.
     */
    public val alphaInterpolationMode: GlyphPaintAlphaInterpolationMode =
        GlyphPaintAlphaInterpolationMode.PREMULTIPLIED,
) {
    /** Immutable stops in stable non-decreasing offset order. */
    public val colorStops: List<GlyphPaintColorStop> = colorStops.immutableListSnapshot()

    init {
        require(this.colorStops.zipWithNext().all { (left, right) -> left.offset <= right.offset }) {
            "Color stops must be in non-decreasing offset order."
        }
    }

    /** Compares color-line values in stable stop order. */
    override fun equals(other: Any?): Boolean =
        other is GlyphPaintColorLine &&
            extendMode == other.extendMode &&
            colorStops == other.colorStops &&
            interpolationSpace == other.interpolationSpace &&
            alphaInterpolationMode == other.alphaInterpolationMode

    /** Returns a hash derived from all color-line interpolation semantics. */
    override fun hashCode(): Int =
        31 * (31 * (31 * extendMode.hashCode() + colorStops.hashCode()) + interpolationSpace.hashCode()) +
            alphaInterpolationMode.hashCode()

    /** Returns a diagnostic representation of this color line. */
    override fun toString(): String =
        "GlyphPaintColorLine(extendMode=$extendMode, colorStops=$colorStops, " +
            "interpolationSpace=$interpolationSpace, alphaInterpolationMode=$alphaInterpolationMode)"
}

/** Kind of affine transform a [GlyphPaintNode.Transform] applies, as its paint format declares it. */
public enum class GlyphPaintTransformKind {
    /** A translation. */
    TRANSLATE,

    /** A scale, uniform or not, around the origin or around a center. */
    SCALE,

    /** A skew, around the origin or around a center. */
    SKEW,

    /** A rotation, around the origin or around a center. */
    ROTATE,

    /** A general affine matrix, or a transform with no declared kind. */
    AFFINE,
}

/** Stroke line cap of a stroked portable path. */
public enum class GlyphPaintStrokeLineCap {
    /** The stroke ends exactly at the endpoint, with a flat edge. */
    BUTT,

    /** The stroke extends beyond the endpoint by half the stroke width, with a semicircular edge. */
    ROUND,

    /** The stroke extends beyond the endpoint by half the stroke width, with a flat edge. */
    SQUARE,
}

/** Stroke line join of a stroked portable path. */
public enum class GlyphPaintStrokeLineJoin {
    /** The outer edges of the joined segments extend to a single point, limited by the miter limit. */
    MITER,

    /** The outer edges of the joined segments are connected by a circular arc. */
    ROUND,

    /** The outer edges of the joined segments are connected by a straight line. */
    BEVEL,
}

/**
 * One immutable node in a portable glyph paint graph.
 *
 * References are zero-based indexes in [GlyphPaintIR.nodes]. Constructors retain only immutable
 * values; [GlyphPaintIR] validates every reference and cycle before exposing the graph.
 */
public sealed interface GlyphPaintNode {
    /** Child node indexes in deterministic paint order. */
    public val children: List<Int>

    /** Paints one complete portable outline with a solid color. */
    public data class SolidOutline(
        /** Outline to paint. */
        public val outline: GlyphOutlineIR,
        /** Color applied to the outline. */
        public val color: GlyphColor,
    ) : GlyphPaintNode {
        override val children: List<Int> = emptyList()
    }

    /** Paints one resolved portable path with a solid color. */
    public data class Path(
        /** Path geometry to paint. */
        public val path: GlyphPaintPath,
        /** Color applied to the path. */
        public val color: GlyphColor,
    ) : GlyphPaintNode {
        override val children: List<Int> = emptyList()
    }

    /**
     * Strokes one resolved portable path with a solid color.
     *
     * The stroke is centered on the path geometry: half the width lies on each side. The consumer
     * applies [lineCap] at open contour endpoints, [lineJoin] at interior vertices, and [miterLimit]
     * when [lineJoin] is [GlyphPaintStrokeLineJoin.MITER]. Requires paint schema 4 or later.
     */
    public data class StrokePath(
        /** Path geometry to stroke. */
        public val path: GlyphPaintPath,
        /** Non-premultiplied stroke color. */
        public val color: GlyphColor,
        /** Stroke width in design units; must be finite and positive. */
        public val width: Double,
        /** Additional stroke opacity in the inclusive range `0.0..1.0`. */
        public val opacity: Double = 1.0,
        /** Cap applied at open contour endpoints. */
        public val lineCap: GlyphPaintStrokeLineCap = GlyphPaintStrokeLineCap.BUTT,
        /** Join applied at interior vertices. */
        public val lineJoin: GlyphPaintStrokeLineJoin = GlyphPaintStrokeLineJoin.MITER,
        /** Maximum miter length as a multiple of [width]; must be finite and at least 1. */
        public val miterLimit: Double = 4.0,
    ) : GlyphPaintNode {
        override val children: List<Int> = emptyList()

        init {
            require(width.isFinite() && width > 0.0) { "width must be finite and positive." }
            require(opacity.isFinite() && opacity in 0.0..1.0) { "opacity must be finite and between 0 and 1." }
            require(miterLimit.isFinite() && miterLimit >= 1.0) { "miterLimit must be finite and at least 1." }
        }
    }

    /** Supplies an unbounded solid paint for a surrounding paint operation. */
    public data class Solid(
        /** Non-premultiplied paint color. */
        public val color: GlyphColor,
        /** Additional paint opacity in the inclusive range `0.0..1.0`. */
        public val opacity: Double,
    ) : GlyphPaintNode {
        override val children: List<Int> = emptyList()

        init {
            require(opacity.isFinite() && opacity in 0.0..1.0) { "opacity must be finite and between 0 and 1." }
        }
    }

    /** Supplies a linear gradient defined by three design-space points. */
    public data class LinearGradient(
        /** Ordered colors and extension behavior. */
        public val colorLine: GlyphPaintColorLine,
        /** Start point of the gradient axis. */
        public val p0: GlyphPaintPoint,
        /** End point of the gradient axis. */
        public val p1: GlyphPaintPoint,
        /** Point defining the color-projection direction, parallel to the line from [p0] to this point. */
        public val p2: GlyphPaintPoint,
    ) : GlyphPaintNode {
        override val children: List<Int> = emptyList()
    }

    /**
     * Supplies a radial gradient between two circles in the node's local design space.
     *
     * Color-line offset zero corresponds to the circle ([c0], [radius0]) and offset one to
     * ([c1], [radius1]); intermediate offsets follow the interpolated family of circles and
     * [colorLine] defines extension outside that interval. Equal centers with equal radii define
     * no drawable radial interval and therefore paint no ink. A surrounding [Transform] can map
     * the local circles to ellipses in the parent coordinate space.
     */
    public data class RadialGradient(
        /** Ordered colors and extension behavior. */
        public val colorLine: GlyphPaintColorLine,
        /** Center of the first circle. */
        public val c0: GlyphPaintPoint,
        /** Non-negative radius of the first circle. */
        public val radius0: Double,
        /** Center of the second circle. */
        public val c1: GlyphPaintPoint,
        /** Non-negative radius of the second circle. */
        public val radius1: Double,
    ) : GlyphPaintNode {
        override val children: List<Int> = emptyList()

        init {
            require(radius0.isFinite() && radius0 >= 0.0) { "radius0 must be finite and non-negative." }
            require(radius1.isFinite() && radius1 >= 0.0) { "radius1 must be finite and non-negative." }
        }
    }

    /**
     * Supplies an [OpenType sweep gradient](https://learn.microsoft.com/en-us/typography/opentype/spec/colr#sweep-gradients).
     *
     * Zero degrees points along positive x; positive angles turn counter-clockwise in y-up font
     * design space. Start/end angles map color-line offsets 0/1 respectively. Reversed endpoints
     * preserve clockwise color progression; consumers must not sort or swap them.
     */
    public data class SweepGradient(
        /** Ordered colors and extension behavior. */
        public val colorLine: GlyphPaintColorLine,
        /** Center of the sweep. */
        public val center: GlyphPaintPoint,
        /** Finite starting angle in degrees. */
        public val startAngleDegrees: Double,
        /** Finite ending angle in degrees. */
        public val endAngleDegrees: Double,
    ) : GlyphPaintNode {
        override val children: List<Int> = emptyList()

        init {
            require(startAngleDegrees.isFinite()) { "startAngleDegrees must be finite." }
            require(endAngleDegrees.isFinite()) { "endAngleDegrees must be finite." }
        }
    }

    /** Restricts a child paint to one portable glyph outline. */
    public data class GlyphClip(
        /** Outline used as the clip shape. */
        public val outline: GlyphOutlineIR,
        /** Child paint node index. */
        public val paint: Int,
    ) : GlyphPaintNode {
        override val children: List<Int> = listOf(paint)
    }

    /** Restricts a child paint to the fill region of one portable path. */
    public data class PathClip(
        /** Path whose fill region clips the child paint. */
        public val path: GlyphPaintPath,
        /** Child paint node index. */
        public val paint: Int,
    ) : GlyphPaintNode {
        override val children: List<Int> = listOf(paint)
    }

    /**
     * Applies an affine transform to one child paint.
     *
     * [matrix] maps coordinates from the child paint's local design space into the coordinate
     * space of this node's parent. Consumers may use an inverse mapping when the matrix is
     * invertible, but the representation does not require one. [kind] tells which kind of
     * transform the source declared; the variable and around-center variants carry the kind of
     * their shape, and a transform built by hand defaults to the affine matrix.
     */
    public data class Transform(
        /** Child paint node index. */
        public val paint: Int,
        /** Affine transform applied to the child. */
        public val matrix: GlyphAffineTransform,
        /** Kind of transform, as declared by the source. */
        public val kind: GlyphPaintTransformKind = GlyphPaintTransformKind.AFFINE,
    ) : GlyphPaintNode {
        override val children: List<Int> = listOf(paint)
    }

    /** Composites a source paint with a backdrop paint. */
    public data class Composite(
        /** Source paint node index. */
        public val source: Int,
        /** Backdrop paint node index. */
        public val backdrop: Int,
        /** Composition operation applied to the two paints. */
        public val mode: GlyphPaintCompositionMode,
    ) : GlyphPaintNode {
        override val children: List<Int> = listOf(backdrop, source).immutableListSnapshot()
    }

    /**
     * Groups child nodes in source order with one explicitly declared composition operation.
     * An empty group means no paint and is structurally bounded; it is valid in schema 2 and later.
     */
    public class Group(
        children: List<Int>,
        /** Composition operation applied while painting the group. */
        public val compositionMode: GlyphPaintCompositionMode = GlyphPaintCompositionMode.SOURCE_OVER,
    ) : GlyphPaintNode {
        override val children: List<Int> = children.immutableListSnapshot()

        override fun equals(other: Any?): Boolean =
            other is Group && children == other.children && compositionMode == other.compositionMode

        override fun hashCode(): Int = 31 * children.hashCode() + compositionMode.hashCode()

        override fun toString(): String = "Group(children=$children, compositionMode=$compositionMode)"
    }
}

/** What produced a [GlyphPaintIR]: how the paint of its glyph is defined in the font. */
public enum class GlyphPaintOrigin {
    /** A COLR version 1 base glyph paint graph. */
    COLR_V1,

    /**
     * A COLR version 0 layer stack: from a version 0 table, or from the legacy records of a version 1
     * table.
     */
    LEGACY_LAYERS,

    /**
     * The glyph's own outline painted as one solid layer: a glyph without a color definition, or the
     * outline fallback of the SVG-in-OpenType route.
     */
    OUTLINE,

    /** An SVG-in-OpenType document. */
    SVG,
}

/**
 * Complete immutable portable paint graph for one glyph.
 *
 * The graph contains no SVG source, external reference, native object, or renderer state. It
 * validates node indexes and rejects reference cycles during construction, so consumers cannot
 * discover an unsupported cyclic subgraph after a provider certifies this representation.
 * Schema 1 rejects empty groups; later schemas allow them to represent no paint. Schema 3 is the
 * first schema that can carry sRGB gradient interpolation, unpremultiplied gradient alpha
 * interpolation, or [GlyphPaintNode.PathClip]. Schema 4 adds [GlyphPaintNode.StrokePath].
 */
public class GlyphPaintIR(
    /** Version of the graph schema. */
    public val schemaVersion: Int,
    /** Root node index in [nodes]. */
    public val rootNode: Int,
    nodes: List<GlyphPaintNode>,
    /** Optional finite design-space bounds that clip the root result. */
    public val clipBounds: DesignBounds? = null,
    /** What produced the graph; see [GlyphPaintOrigin]. A graph built by hand defaults to the version 1 origin. */
    public val origin: GlyphPaintOrigin = GlyphPaintOrigin.COLR_V1,
) {
    /** Immutable graph nodes in stable index order. */
    public val nodes: List<GlyphPaintNode> = nodes.immutableListSnapshot()

    init {
        require(schemaVersion > 0) { "schemaVersion must be positive." }
        require(this.nodes.isNotEmpty()) { "A paint graph must contain at least one node." }
        require(rootNode in this.nodes.indices) { "rootNode must identify a graph node." }
        this.nodes.forEachIndexed { index, node ->
            require(schemaVersion != 1 || node !is GlyphPaintNode.Group || node.children.isNotEmpty()) {
                "A schema 1 paint group must contain at least one child."
            }
            require(schemaVersion >= 3 || node !is GlyphPaintNode.PathClip) {
                "PathClip requires paint schema 3 or later."
            }
            require(schemaVersion >= 4 || node !is GlyphPaintNode.StrokePath) {
                "StrokePath requires paint schema 4 or later."
            }
            require(schemaVersion >= 3 || node.gradientInterpolationSpace() != GlyphPaintInterpolationSpace.SRGB) {
                "sRGB gradient interpolation requires paint schema 3 or later."
            }
            require(
                schemaVersion >= 3 ||
                    node.gradientAlphaInterpolationMode() != GlyphPaintAlphaInterpolationMode.UNPREMULTIPLIED,
            ) {
                "Unpremultiplied gradient alpha interpolation requires paint schema 3 or later."
            }
            require(node.children.all { child -> child in this.nodes.indices }) {
                "Paint node $index references a node outside the graph."
            }
        }
        validateAcyclic()
    }

    private fun validateAcyclic() {
        val state = ByteArray(nodes.size)
        val nextChild = IntArray(nodes.size)
        val stack = ArrayDeque<Int>()

        nodes.indices.forEach { start ->
            if (state[start] != UNVISITED) return@forEach
            state[start] = VISITING
            stack.addLast(start)
            while (stack.isNotEmpty()) {
                val current = stack.last()
                val children = nodes[current].children
                val childIndex = nextChild[current]
                if (childIndex == children.size) {
                    state[current] = VISITED
                    stack.removeLast()
                    continue
                }
                nextChild[current] = childIndex + 1
                val child = children[childIndex]
                when (state[child]) {
                    UNVISITED -> {
                        state[child] = VISITING
                        stack.addLast(child)
                    }
                    VISITING -> require(false) { "Paint graph contains a reference cycle." }
                }
            }
        }
    }

    override fun equals(other: Any?): Boolean =
        other is GlyphPaintIR &&
            schemaVersion == other.schemaVersion &&
            rootNode == other.rootNode &&
            nodes == other.nodes &&
            clipBounds == other.clipBounds &&
            origin == other.origin

    override fun hashCode(): Int {
        var result = 31 * (31 * schemaVersion + rootNode) + nodes.hashCode()
        result = 31 * result + (clipBounds?.hashCode() ?: 0)
        return 31 * result + origin.hashCode()
    }

    override fun toString(): String =
        "GlyphPaintIR(schemaVersion=$schemaVersion, rootNode=$rootNode, nodes=$nodes, clipBounds=$clipBounds, origin=$origin)"
}

private fun GlyphPaintNode.gradientInterpolationSpace(): GlyphPaintInterpolationSpace? = when (this) {
    is GlyphPaintNode.LinearGradient -> colorLine.interpolationSpace
    is GlyphPaintNode.RadialGradient -> colorLine.interpolationSpace
    is GlyphPaintNode.SweepGradient -> colorLine.interpolationSpace
    else -> null
}

private fun GlyphPaintNode.gradientAlphaInterpolationMode(): GlyphPaintAlphaInterpolationMode? = when (this) {
    is GlyphPaintNode.LinearGradient -> colorLine.alphaInterpolationMode
    is GlyphPaintNode.RadialGradient -> colorLine.alphaInterpolationMode
    is GlyphPaintNode.SweepGradient -> colorLine.alphaInterpolationMode
    else -> null
}

private const val UNVISITED: Byte = 0
private const val VISITING: Byte = 1
private const val VISITED: Byte = 2
