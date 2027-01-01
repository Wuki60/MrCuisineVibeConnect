package app.toque.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.view.View

/**
 * The coloured symbol of an ingredient in the rail layout: a small drawing of what it is (a tomato, a
 * pepper mill, a bottle of oil), in the hues of the thing itself. Which one an ingredient gets is found
 * from its name by [IngredientIcons].
 *
 * A symbol ([Kind]) is a drawing ([Art]) and one to three hues ([Tint]): the same onion is yellow or
 * red, the same bottle holds oil or vinegar. A drawing is made of layers on a 24 × 24 grid, separated
 * by "|". A layer is a style, the number of its hue when it is not the first, and a path:
 *
 *  - styles: B a pale face under a line of the same hue, F the face alone, L the line alone, D a shape
 *    filled with the line's hue, M with a hue between the two, W a white patch, H a white line (a glint);
 *  - paths: M, L, C, Q and Z as in SVG, with absolute coordinates; O cx cy r is a circle, E cx cy rx ry
 *    an ellipse, R x y w h r a rectangle with round corners.
 */
class IngredientIcon(c: Context, kind: Kind) : View(c) {
    var kind: Kind = kind
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        strokeWidth = LINE
    }

    override fun onDraw(canvas: Canvas) {
        val side = minOf(width, height).toFloat()
        if (side <= 0f) return
        canvas.save()
        canvas.translate((width - side) / 2f, (height - side) / 2f)
        canvas.scale(side / GRID, side / GRID)
        val tints = kind.tints
        for (layer in kind.art.layers) {
            val tint = tints[minOf(layer.tint, tints.size - 1)]
            when (layer.style) {
                'B' -> {
                    fill(canvas, layer.path, tint.fill)
                    line(canvas, layer.path, tint.line)
                }
                'F' -> fill(canvas, layer.path, tint.fill)
                'L' -> line(canvas, layer.path, tint.line)
                'D' -> fill(canvas, layer.path, tint.line)
                'M' -> fill(canvas, layer.path, tint.middle)
                'W' -> fill(canvas, layer.path, PATCH)
                else -> line(canvas, layer.path, GLINT)
            }
        }
        canvas.restore()
    }

    private fun fill(canvas: Canvas, path: Path, color: Int) {
        paint.style = Paint.Style.FILL
        paint.color = color
        canvas.drawPath(path, paint)
    }

    private fun line(canvas: Canvas, path: Path, color: Int) {
        paint.style = Paint.Style.STROKE
        paint.color = color
        canvas.drawPath(path, paint)
    }

    /** A hue: the darker [line] and the pale [fill] it surrounds. */
    enum class Tint(val line: Int, val fill: Int) {
        RED(0xFFC4453A.toInt(), 0xFFF8D2CC.toInt()),
        ORANGE(0xFFD4772A.toInt(), 0xFFFBDDBF.toInt()),
        AMBER(0xFFB5822A.toInt(), 0xFFF7E3B6.toInt()),
        YELLOW(0xFFBF9319.toInt(), 0xFFFBEBAE.toInt()),
        LIME(0xFF7E9A2B.toInt(), 0xFFE7F0BC.toInt()),
        GREEN(0xFF4C9744.toInt(), 0xFFD3ECCB.toInt()),
        BROWN(0xFF95673C.toInt(), 0xFFEAD8C2.toInt()),
        RUST(0xFFA5502F.toInt(), 0xFFF2CFBC.toInt()),
        BLUE(0xFF3E7FB5.toInt(), 0xFFD2E5F4.toInt()),
        SLATE(0xFF5F7F98.toInt(), 0xFFDCE7EF.toInt()),
        PURPLE(0xFF8556A6.toInt(), 0xFFE4D5EF.toInt()),
        WINE(0xFF9B3F5E.toInt(), 0xFFF0CAD6.toInt()),
        PINK(0xFFCC6088.toInt(), 0xFFF8D5E0.toInt()),
        GREY(0xFF74808D.toInt(), 0xFFF1F4F6.toInt()),
        CREAM(0xFFA58F6E.toInt(), 0xFFF8F1E0.toInt()),
        DARK(0xFF5B4636.toInt(), 0xFFD3C3B4.toInt());

        /** Between the two, for a shape inside a face (the holes of a cheese). */
        val middle: Int = mix(fill, line, 0.38f)
    }

    class Layer(val style: Char, val tint: Int, val path: Path)

    enum class Art(private val data: String) {
        TOMATO("B E 12 13.6 8 7|" +
            "B2 M12 7.4 C10.4 5.6 8.4 5.6 7.2 6.6 C8.6 7.6 10.4 8 12 7.4 C13.6 8 15.4 7.6 16.8 6.6 C15.6 5.6 13.6 5.6 12 7.4 Z|" +
            "L2 M12 7.2 L12.4 4|H M7 12.4 C7.3 11 8.1 10 9.2 9.6"),
        CARROT("B M15.4 7.6 C17.4 9.4 16.8 11.6 14.8 13.6 L6.4 20.6 C5.2 21.5 3.5 20 4.3 18.8 L10.6 9.4 C12.2 7.2 13.9 6.2 15.4 7.6 Z|" +
            "L M9.4 13.2 L10.9 14.5|L M7.4 16.4 L8.7 17.5|L M12.4 10.4 L13.6 11.4|L2 M15.6 7.4 L19 4.2|L2 M15.6 7.4 L20.2 7.6|" +
            "L2 M15.6 7.4 L15.6 2.8"),
        ONION("B M12 4.2 C12.5 7 18.6 9 18.6 14 C18.6 18 15.6 20.4 12 20.4 C8.4 20.4 5.4 18 5.4 14 C5.4 9 11.5 7 12 4.2 Z|" +
            "L M12 8.4 C9.6 11.4 9.4 16.4 11 20.2|L M12 8.4 C14.4 11.4 14.6 16.4 13 20.2|L M10.6 20.6 L10.2 22|L M12 20.6 L12 22.2|" +
            "L M13.4 20.6 L13.8 22"),
        GARLIC("B M12 5 C12 8 6 10 6 15 C6 18.4 8.6 20.6 12 20.6 C15.4 20.6 18 18.4 18 15 C18 10 12 8 12 5 Z|" +
            "L M12 9.4 C10.4 12.6 10.4 17.4 12 20.6|L M12 9.4 C13.6 12.6 13.6 17.4 12 20.6|L M12 5 L12.6 2.6"),
        POTATO("B M6 9 C8.5 5.4 14.6 4.8 18 7.4 C21 9.9 20.6 15.6 17 18.3 C13.4 21 7.4 20.4 5 16.5 C3.6 14.2 4.2 11.3 6 9 Z|" +
            "D O 10 10.4 0.75|D O 14.6 13.6 0.75|D O 9 15.6 0.75|D O 15.4 9 0.6"),
        PEPPER("B M8.4 8 C5.8 8 4.4 10.6 5 13.6 C5.6 17.2 7 20.6 9.6 20.6 C10.6 20.6 11.2 19.9 12 19.9 C12.8 19.9 13.4 20.6 14.4 20.6 C17 20.6 18.4 17.2 19 13.6 C19.6 10.6 18.2 8 15.6 8 C14.2 8 13.2 8.8 12 8.8 C10.8 8.8 9.8 8 8.4 8 Z|" +
            "L M9.4 11.4 C9.1 14 9.5 17 10.4 19.4|L2 M12 8.8 C12 6.6 12.6 5 14.6 4"),
        CHILI("B M17.4 6.6 C19.8 8.4 18.8 13.2 15 16.6 C11.4 19.8 7 20.8 3.8 19.8 C8 18.6 11 16.2 12.8 13 C14.2 10.6 14.6 7.2 17.4 6.6 Z|" +
            "L2 M17.4 6.6 C17.8 5 19 4 20.6 3.4|H M15.6 9.6 C15.2 11.6 14.4 13.2 13.4 14.6"),
        CUCUMBER("B M4.6 16.2 L16.2 4.6 C17.6 3.2 20.8 6.4 19.4 7.8 L7.8 19.4 C6.4 20.8 3.2 17.6 4.6 16.2 Z|D O 8.6 14.6 0.6|" +
            "D O 11.4 12.6 0.6|D O 13.6 9.4 0.6|D O 16.4 7.6 0.6"),
        EGGPLANT("B M13 7.8 C10.4 9.6 5.4 11.6 5.4 16.2 C5.4 19.2 8 21 11 21 C16.2 21 18.8 15 17.2 9.6 Z|" +
            "B2 M12.4 8 C13.6 6.2 16.6 6.6 17.8 10 C16.4 9.5 15.4 9.7 14.6 10.4 C14.2 9.1 13.5 8.3 12.4 8 Z|L2 M16 7.2 L18 4|" +
            "H M8 15.4 C8.2 13.8 9.4 12.6 10.8 12"),
        PUMPKIN("B E 12 14.2 8.6 6.4|L M12 7.8 C9.4 10.2 9.4 18.2 12 20.6|L M12 7.8 C14.6 10.2 14.6 18.2 12 20.6|" +
            "B2 M10.9 8 L11.3 5.2 C11.5 4.2 13.5 4.2 13.5 5.4 L13.1 8 Z"),
        BROCCOLI("B M10 12 L10.4 19.6 C10.5 20.7 13.5 20.7 13.6 19.6 L14 12 Z|" +
            "B M6.6 12.6 C3.8 12.6 3.4 8.8 6.4 8.4 C6.6 5.2 10.4 4.4 12 6.6 C13.6 4.4 17.4 5.2 17.6 8.4 C20.6 8.8 20.2 12.6 17.4 12.6 Z|" +
            "L M9.4 9.6 C10 8.8 11 8.6 11.8 9|L M13.6 8.6 C14.4 8 15.4 8.2 16 8.8"),
        LETTUCE("B M12 20.6 C6.4 20.6 4 16.6 4.4 11.4 C6.4 12 7.6 12.8 8.4 14.2 C8 10 9.4 6.4 12 3.8 C14.6 6.4 16 10 15.6 14.2 C16.4 12.8 17.6 12 19.6 11.4 C20 16.6 17.6 20.6 12 20.6 Z|" +
            "L M12 9 L12 20.2|L M12 15 L9.4 12.6|L M12 15 L14.6 12.6"),
        LEAF("B M4.4 19.6 C4.4 11 9 4.4 19.6 4.4 C19.6 15 13 19.6 4.4 19.6 Z|L M4.4 19.6 L15.4 8.6|L M8.6 15.4 L8.6 11.4|" +
            "L M8.6 15.4 L12.6 15.4|L M11.8 12.2 L11.8 8.6|L M11.8 12.2 L15.4 12.2"),
        LEEK("B2 M5 18.8 L11.4 12.4 L13.6 14.6 L7.2 21 C6 22.1 3.9 20 5 18.8 Z|" +
            "B M11.4 12.4 L17.2 4 L18.4 5 L14.8 10.4 L19.8 6.4 L20.6 7.6 L13.6 14.6 Z|L2 M6.2 19.8 L5 21"),
        CELERY("B M9 21 C8 16 7 12 6.6 8.8 L9 8.2 C9.6 12 10.6 16 11.4 21 Z|" +
            "B M15 21 C16 16 17 12 17.4 8.8 L15 8.2 C14.4 12 13.4 16 12.6 21 Z|B M10.8 21 L10.8 7.8 L13.2 7.8 L13.2 21 Z|" +
            "B2 M7.8 8.6 C5.4 7.6 5 5 6.6 3.4 C8.4 4.2 9.2 6.6 7.8 8.6 Z|" +
            "B2 M12 7.8 C10.2 6.2 10.6 3.4 12 2.4 C13.4 3.4 13.8 6.2 12 7.8 Z|" +
            "B2 M16.2 8.6 C18.6 7.6 19 5 17.4 3.4 C15.6 4.2 14.8 6.6 16.2 8.6 Z"),
        BEET("B M12 21.6 C11 19.6 6 18 6 13.6 C6 10.6 8.6 8.6 12 8.6 C15.4 8.6 18 10.6 18 13.6 C18 18 13 19.6 12 21.6 Z|" +
            "B2 M12 8.4 C9.4 7.2 8.4 5.2 9 3 C10.8 3.6 12 5.6 12 8.4 Z|" +
            "B2 M12 8.4 C14.6 7.2 15.6 5.2 15 3 C13.2 3.6 12 5.6 12 8.4 Z"),
        ASPARAGUS("B M7.4 21 L7.4 8.6 C7.4 6.2 8.4 4.4 9.2 3 C10 4.4 11 6.2 11 8.6 L11 21 Z|" +
            "B M13 21 L13 10.6 C13 8.2 14 6.4 14.8 5 C15.6 6.4 16.6 8.2 16.6 10.6 L16.6 21 Z|L M7.6 12 L9.2 13.4 L10.8 12|" +
            "L M7.6 16.4 L9.2 17.8 L10.8 16.4|L M13.2 14 L14.8 15.4 L16.4 14|L M13.2 18.2 L14.8 19.6 L16.4 18.2"),
        MUSHROOM("B2 M9.6 13 L9 19.2 C9 20.8 15 20.8 15 19.2 L14.4 13 Z|" +
            "B M3.4 12.6 C3.4 7 7.4 4 12 4 C16.6 4 20.6 7 20.6 12.6 C20.6 13.8 3.4 13.8 3.4 12.6 Z|W O 9 8.6 1.1|W O 14.6 7.6 0.9|" +
            "W O 15.4 10.8 0.7"),
        CORN("B2 M7.6 12 C5 13 4.4 17.6 6 21 C8.6 21 11 20 12 19 C9.4 18.4 8 16 7.6 12 Z|" +
            "B2 M16.4 12 C19 13 19.6 17.6 18 21 C15.4 21 13 20 12 19 C14.6 18.4 16 16 16.4 12 Z|" +
            "B M12 3.4 C15 3.4 16.6 7.4 16.6 12 C16.6 16 15 19 12 19 C9 19 7.4 16 7.4 12 C7.4 7.4 9 3.4 12 3.4 Z|" +
            "L M9.2 6.4 L14.8 6.4|L M7.8 9.8 L16.2 9.8|L M7.6 13.2 L16.4 13.2|L M12 3.6 L12 16.4"),
        PEAPOD("B M3.4 9 C8 13.4 15 15 21 12.4 C18 19.2 8.4 19.6 3.4 9 Z|B O 9 13.4 1.7|B O 12.9 14.9 1.7|B O 16.7 14.5 1.5"),
        BEAN("B M7 6 C3 9 4 17 9 19.6 C13 21.6 18 19.6 19.6 15.6 C20.6 12.8 18.6 10.4 16 11.4 C14 12.2 12.8 11.6 12.4 9.6 C11.9 6.2 9.4 4.2 7 6 Z|" +
            "H M7.4 9 C6.6 11 6.8 13.4 7.8 15.2"),
        SEEDS("B E 7.4 8.4 1.7 2.5|B E 13 6.4 1.7 2.5|B E 17.2 11.6 1.7 2.5|B E 10.6 14 1.7 2.5|B E 15.6 17.6 1.7 2.5|" +
            "B E 6.6 18 1.7 2.5"),
        AVOCADO("B M12 3.4 C15 3.4 18.6 11 18.6 15 C18.6 18.6 15.6 21 12 21 C8.4 21 5.4 18.6 5.4 15 C5.4 11 9 3.4 12 3.4 Z|" +
            "B2 O 12 15 3.1"),
        OLIVE("B O 8.6 14.6 4.6|B O 15.8 10.4 4.4|D2 O 8.6 13 1.1|D2 O 15.8 9 1.1"),
        GINGER("B M5 14.4 C4 12.4 5.6 10.4 7.6 11 C8 8.4 11 7.4 12.6 9.4 C13.6 7 17 7.2 17.4 10 C19.8 10 20.8 12.6 19.2 14.2 C20.2 16.4 18 18.4 16 17.2 C14.8 19.2 11.8 19 11.2 16.8 C9 18 5.8 17 5 14.4 Z|" +
            "L M8 13 L9.2 14|L M14 11.4 L15.2 12.4|L M13 15 L14 15.8"),
        APPLE("B M12 8 C10.4 6.2 6 6.2 5 10.6 C4 15 7 20.8 9.8 20.8 C10.8 20.8 11.3 20.2 12 20.2 C12.7 20.2 13.2 20.8 14.2 20.8 C17 20.8 20 15 19 10.6 C18 6.2 13.6 6.2 12 8 Z|" +
            "L3 M12 8 C12 6.4 12.4 5 13.4 3.8|B2 M13.4 5.8 C14.4 3.6 16.6 3.2 17.8 3.6 C17.4 5.6 15.6 6.8 13.4 5.8 Z|" +
            "H M7.2 12.6 C7.2 11 7.8 9.8 8.8 9.2"),
        PEAR("B M12 5.4 C13.6 5.4 14.4 7 14.6 9 C14.9 11.6 18 12.8 18 16.2 C18 19.4 15.2 21 12 21 C8.8 21 6 19.4 6 16.2 C6 12.8 9.1 11.6 9.4 9 C9.6 7 10.4 5.4 12 5.4 Z|" +
            "L3 M12 5.4 L12.8 2.8|H M8.4 16.6 C8.4 15 9.2 13.8 10.2 13.2"),
        BANANA("B M5 7 C6 13 11 17.4 19.4 15.4 C20.3 15.2 20.9 16.3 20.2 17 C15 22 5.4 19 3.5 8 C3.4 7 4.8 6.2 5 7 Z|" +
            "L M4.3 7.2 L3.9 5|L M6.4 12.6 C8.6 16.4 13 18.2 17.6 17.4"),
        LEMON("B M3.8 12 C5 11.4 5.4 10.6 6 9.6 C7.6 6.8 10 5.4 12.6 5.4 C15.6 5.4 18 7.6 19 10.4 C19.4 11.4 19.6 11.8 20.6 12.4 C19.6 13 19.4 13.6 19 14.4 C17.8 17.2 15.2 19 12.2 19 C9.6 19 7.4 17.6 6 15 C5.4 14 5 13 3.8 12 Z|" +
            "D O 10 10 0.5|D O 13 13.6 0.5|D O 15.2 9.6 0.5|D O 9.4 14 0.5"),
        ORANGE("B O 12 13.2 7.6|B2 M12 5.6 C13 3.4 15.4 3 16.8 3.6 C16.2 5.4 14.4 6.6 12 5.6 Z|D O 9.4 12 0.5|D O 14 15.8 0.5|" +
            "D O 14.6 10.6 0.5|D O 10.4 16.4 0.5"),
        STRAWBERRY("B M12 21 C8 18.6 5 14.6 5.4 10.6 C5.8 8.2 8 7.4 12 7.4 C16 7.4 18.2 8.2 18.6 10.6 C19 14.6 16 18.6 12 21 Z|" +
            "D O 9.4 11.4 0.55|D O 14.6 11.4 0.55|D O 12 14.4 0.55|D O 9.8 16 0.5|D O 14.2 16 0.5|" +
            "B2 M12 7.8 C10 5.2 8 5.6 6.6 6.4 C8 7.8 9.6 8.6 12 7.8 C14.4 8.6 16 7.8 17.4 6.4 C16 5.6 14 5.2 12 7.8 Z|" +
            "L2 M12 7.4 L12 4"),
        BERRIES("B O 12 8.4 4.1|B O 8.2 14.6 4.3|B O 15.8 14.8 4.3|D O 12 7 0.8|D O 8.2 13.2 0.8|D O 15.8 13.4 0.8"),
        CHERRY("L2 M8 12.6 C8.6 9 11 6 14 4|L2 M16.6 11.2 C16.2 8.6 15.2 6 14 4|" +
            "B2 M14 4 C15.6 2.8 18.2 3.4 19.2 5 C17.4 6.2 15.2 5.8 14 4 Z|B O 8 16.6 4.1|B O 16.6 15.2 4.1|" +
            "H M5.8 16 C6 15 6.6 14.4 7.4 14.2"),
        GRAPES("L2 M12 7 L12 3.6 L14.6 2.8|B O 8 9.6 2.5|B O 12 9.6 2.5|B O 16 9.6 2.5|B O 10 13.2 2.5|B O 14 13.2 2.5|" +
            "B O 12 16.8 2.5"),
        PEACH("B M12 7 C8 5.4 4.4 9 4.4 13 C4.4 17.6 8 21 12 21 C16 21 19.6 17.6 19.6 13 C19.6 9 16 5.4 12 7 Z|" +
            "L M12 7 C10.4 10 10.4 15 12 18.6|B2 M12 7 C12.6 4.4 14.8 3 17.2 3.4 C16.8 5.8 15 7.4 12 7 Z"),
        PINEAPPLE("B E 12 15.2 5.6 6.2|L M8 12.2 L15.4 19.4|L M16 12.2 L8.6 19.4|L M6.6 15.6 L11 20.4|L M17.4 15.6 L13 20.4|" +
            "B2 M12 9 C10 7.6 8.4 5.6 8.4 3.4 C10 4.2 11 5 11.4 6 C11.5 4.4 11.6 3 12 2 C12.4 3 12.5 4.4 12.6 6 C13 5 14 4.2 15.6 3.4 C15.6 5.6 14 7.6 12 9 Z"),
        MELON("B2 M3 8.6 C3 15.6 7.4 19.6 12 19.6 C16.6 19.6 21 15.6 21 8.6 Z|" +
            "B M5.4 8.6 C5.4 14 8.6 17.2 12 17.2 C15.4 17.2 18.6 14 18.6 8.6 Z|D3 O 9.4 11.4 0.6|D3 O 12 13.6 0.6|" +
            "D3 O 14.6 11.4 0.6"),
        COCONUT("B O 12 12.4 8.3|B2 O 12 12.4 5.7|M O 12 12.4 2.6"),
        MANGO("B M6 9.4 C8.4 5 15 4.4 18.2 8.4 C21 12 19.4 18 14.6 19.8 C9.6 21.6 4.6 18.4 4.6 13.6 C4.6 12 5.2 10.6 6 9.4 Z|" +
            "L3 M7 8.2 L5.6 6|B2 M5.6 6 C5.2 3.8 6.8 2.6 8.8 2.8 C9 4.8 7.6 6.2 5.6 6 Z|H M8 14.6 C8.2 12.6 9.4 11 11 10.2"),
        KIWI("B O 12 12.4 8.3|B2 O 12 12.4 6.2|W O 12 12.4 1.9|D3 O 12 8.6 0.55|D3 O 15.3 10.5 0.55|D3 O 15.3 14.3 0.55|" +
            "D3 O 12 16.2 0.55|D3 O 8.7 14.3 0.55|D3 O 8.7 10.5 0.55"),
        STEAK("B M6.4 6.6 C10 4 17 5 19.2 9 C21 12.4 19 17 15.6 18.6 C12 20.2 6.4 19.4 5 15.6 C3.8 12.6 4.4 8 6.4 6.6 Z|" +
            "L2 M8.4 9.8 C10.4 8.6 13.4 8.8 15 10.6|B2 O 13.6 14.2 1.9"),
        DRUMSTICK("L2 M10 15.2 L6.6 18.6|B2 O 5.6 19.4 1.8|" +
            "B M13 3.8 C17 3.8 20.2 7 20.2 10.8 C20.2 14.4 17.4 16.8 14.2 16.2 C12.8 16 11.6 15.6 10.6 16.2 L8.8 14.4 C9.6 13.2 9 12 8.6 10.6 C7.8 7.2 9.8 3.8 13 3.8 Z|" +
            "H M12 6.4 C13.6 6 15.6 6.8 16.8 8.2"),
        BACON("B M3.4 9 C6 6.4 8.6 11.6 12 9 C15.4 6.4 18 11.6 20.6 9 L20.6 15.2 C18 17.8 15.4 12.6 12 15.2 C8.6 17.8 6 12.6 3.4 15.2 Z|" +
            "L2 M3.4 12.1 C6 9.5 8.6 14.7 12 12.1 C15.4 9.5 18 14.7 20.6 12.1"),
        SAUSAGE("B M5.4 8.6 C4 10 4.4 15 9 18 C13 20.6 17.6 20 19 18.6 C20.6 17 19.2 14.4 17.2 15.2 C15.2 16 12.6 15.6 10.6 13.8 C8.8 12.2 8.6 10.6 8.4 9.4 C8 7.4 6.4 7.4 5.4 8.6 Z|" +
            "L M5.6 8.4 L4.2 7|L M19.2 18.6 L20.6 20|H M7 11.6 C7.6 13.6 9 15.2 10.8 16.2"),
        FISH("B M3 12 C6 7.4 12 6.4 16 9.6 L20.6 6.4 L19.6 12 L20.6 17.6 L16 14.4 C12 17.6 6 16.6 3 12 Z|D O 7 11 0.85|" +
            "L M10.2 9.2 C11.2 11 11.2 13 10.2 14.8"),
        SHRIMP("L M17.4 6 L20.6 4|L M17.4 6 L21 6.8|B M12.4 18 L15.6 19.8 L15 16.6 L12 15.2 Z|" +
            "B M17.4 6 C13 4 7.4 6.4 6.4 11.6 C5.8 15.2 8.6 18.4 12.4 18 L12 15.2 C10.4 15.2 9.2 13.8 9.6 12 C10.2 9.4 13.6 8.4 16 9.6 Z|" +
            "L M8.4 8.8 L10.8 10.4|L M6.6 12.6 L9.6 12.6|L M8 16 L10.2 14.4|D O 15.2 7.4 0.6"),
        SHELL("B M12 20.4 L4.4 11 C4.4 6.4 8 3.8 12 3.8 C16 3.8 19.6 6.4 19.6 11 Z|L M12 20 L8 6|L M12 20 L12 4.2|L M12 20 L16 6"),
        EGG("B M12 3.4 C15.6 3.4 18.6 9.4 18.6 14 C18.6 18 15.6 20.8 12 20.8 C8.4 20.8 5.4 18 5.4 14 C5.4 9.4 8.4 3.4 12 3.4 Z|" +
            "H M8.4 13 C8.4 10.6 9.4 8.4 10.8 7"),
        MILK("B M7 9 L9.6 5.4 L14.4 5.4 L17 9 L17 20.6 L7 20.6 Z|B M9.6 5.4 L9.6 3.4 L14.4 3.4 L14.4 5.4 Z|L M7 9 L17 9|" +
            "B2 M12 11.4 C13.6 13.4 14.4 14.6 14.4 15.6 C14.4 17 13.4 18 12 18 C10.6 18 9.6 17 9.6 15.6 C9.6 14.6 10.4 13.4 12 11.4 Z"),
        CREAM("B M12 3.8 C13.6 6 16 6.8 16 9 C18.6 9.6 19.6 12 18.4 13.8 C20.4 15.4 19.6 18.8 17 19.2 L7 19.2 C4.4 18.8 3.6 15.4 5.6 13.8 C4.4 12 5.4 9.6 8 9 C8 6.8 10.4 6 12 3.8 Z|" +
            "L M8.2 14 C10.6 15.2 13.4 15.2 15.8 14|L M9.6 9.6 C11 10.4 13 10.4 14.4 9.6"),
        YOGURT("B M6.6 8.4 L17.4 8.4 L16.2 20 C16.1 20.7 7.9 20.7 7.8 20 Z|F2 M7.1 12.6 L16.9 12.6 L16.5 16.4 L7.5 16.4 Z|" +
            "L M6.6 8.4 L17.4 8.4 L16.2 20 C16.1 20.7 7.9 20.7 7.8 20 Z|B R 5.4 5.6 13.2 2.8 0.8"),
        BUTTER("B M4.6 10.4 L9.4 12.6 L9.4 18.4 L4.6 16.2 Z|B M9.4 12.6 L19.6 9.8 L19.6 15.6 L9.4 18.4 Z|" +
            "B M4.6 10.4 L14.8 7.6 L19.6 9.8 L9.4 12.6 Z|H M7 9.9 L14.6 7.9"),
        CHEESE("B M3.4 13.6 L20.6 10.4 L20.6 18.4 L3.4 18.4 Z|B M3.4 13.6 L14 6.4 L20.6 10.4 Z|M O 8.6 16 1.2|M O 15.2 14.4 1.5|" +
            "M O 12.4 17 0.8"),
        FLOUR("B M7.6 7.6 C6 10 5 13.6 5 16.6 C5 19 6.6 20.6 9 20.6 L15 20.6 C17.4 20.6 19 19 19 16.6 C19 13.6 18 10 16.4 7.6 Z|" +
            "B M8 7.6 L7 4.4 C9 5.2 10.4 3.8 12 3.8 C13.6 3.8 15 5.2 17 4.4 L16 7.6 Z|L2 M12 18 L12 11.4|L2 M12 13.2 L10 11.6|" +
            "L2 M12 13.2 L14 11.6|L2 M12 15.6 L10 14|L2 M12 15.6 L14 14"),
        GRAIN("L M12 21.6 L12 9|B M12 8.6 C10.8 7.2 10.8 5 12 3 C13.2 5 13.2 7.2 12 8.6 Z|" +
            "B M11.6 12.4 C9.6 12.2 8.2 10.8 8 8.6 C10 8.8 11.4 10.2 11.6 12.4 Z|" +
            "B M12.4 12.4 C14.4 12.2 15.8 10.8 16 8.6 C14 8.8 12.6 10.2 12.4 12.4 Z|" +
            "B M11.6 16.8 C9.6 16.6 8.2 15.2 8 13 C10 13.2 11.4 14.6 11.6 16.8 Z|" +
            "B M12.4 16.8 C14.4 16.6 15.8 15.2 16 13 C14 13.2 12.6 14.6 12.4 16.8 Z"),
        RICE("B2 M5.4 12 C6 8 9 6 12 6 C15 6 18 8 18.6 12 Z|L2 M9.4 9.6 L10.6 10.1|L2 M13 8.4 L14.2 8.9|L2 M11.6 10.9 L12.8 11.3|" +
            "B M3.4 12 L20.6 12 C20.6 16.6 17.6 19.4 14.6 19.8 L14.6 21 L9.4 21 L9.4 19.8 C6.4 19.4 3.4 16.6 3.4 12 Z"),
        PASTA("B M4 7 L10.4 10.4 L13.6 10.4 L20 7 L20 17 L13.6 13.6 L10.4 13.6 L4 17 Z|L M10.4 10.4 L10.4 13.6|" +
            "L M13.6 10.4 L13.6 13.6|L M6.4 10 L6.4 14|L M17.6 10 L17.6 14"),
        BREAD("B M4 11.6 C4 8 7.4 6.4 12 6.4 C16.6 6.4 20 8 20 11.6 C20 13 19 13.8 18.4 14 L18.4 18.6 C18.4 19.5 5.6 19.5 5.6 18.6 L5.6 14 C5 13.8 4 13 4 11.6 Z|" +
            "L M8.6 9.4 L10 11.8|L M12 9 L13.4 11.4|L M15.4 9.4 L16.6 11.4"),
        SACHET("B R 6.4 4.4 11.2 15.6 1.4|L M6.4 7.4 L17.6 7.4|B2 O 12 13.6 2.7"),
        ROLLINGPIN("L M7.6 16.4 L4.4 19.6|L M16.4 7.6 L19.6 4.4|" +
            "B M7.4 13.6 L13.6 7.4 C14.4 6.6 17.4 9.6 16.6 10.4 L10.4 16.6 C9.6 17.4 6.6 14.4 7.4 13.6 Z"),
        CHOCOLATE("B R 5 4.4 14 15.2 1.6|L M12 4.4 L12 19.6|L M5 9.4 L19 9.4|L M5 14.6 L19 14.6"),
        SUGAR("B M12 6.4 L16 4.8 L20 6.4 L20 11 L16 12.6 L12 11 Z|L M12 6.4 L16 8 L20 6.4|L M16 8 L16 12.6|" +
            "B M4.4 12.6 L9.4 10.6 L14.4 12.6 L14.4 18.2 L9.4 20.2 L4.4 18.2 Z|L M4.4 12.6 L9.4 14.6 L14.4 12.6|" +
            "L M9.4 14.6 L9.4 20.2"),
        JAR("B M7 9.2 L17 9.2 C18 10 18.6 11 18.6 12.6 L18.6 19 C18.6 20.7 5.4 20.7 5.4 19 L5.4 12.6 C5.4 11 6 10 7 9.2 Z|" +
            "B2 R 6.4 5 11.2 4.2 1|W R 8.4 12.6 7.2 4.6 0.8"),
        BOTTLE("B M10 3.4 L14 3.4 L14 7.6 C16.6 9 17.6 10.6 17.6 13 L17.6 19.6 C17.6 20.7 6.4 20.7 6.4 19.6 L6.4 13 C6.4 10.6 7.4 9 10 7.6 Z|" +
            "D M10 3.4 L14 3.4 L14 5.4 L10 5.4 Z|W R 8.6 12.4 6.8 5 0.8"),
        SPICE("B M6 12 C8 8.4 10 6.4 12 6.4 C14 6.4 16 8.4 18 12 Z|" +
            "B2 M4 12 L20 12 C20 16.6 16.6 19.6 12 19.6 C7.4 19.6 4 16.6 4 12 Z"),
        COOKIE("B O 12 12 8.4|D2 O 9 9.2 1.15|D2 O 14.4 8.4 0.95|D2 O 15.6 13.4 1.15|D2 O 10.2 15.2 1.05|D2 O 12.4 11.8 0.85"),
        CANDY("B M7.6 11 L3.4 8 L3.4 16 L7.6 13 Z|B M16.4 11 L20.6 8 L20.6 16 L16.4 13 Z|B O 12 12 4.6|" +
            "L M10 12 C10 10.4 14 10.4 14 12 C14 13.6 11.6 13.6 11.6 12.4"),
        SALT("B M8.4 9 L15.6 9 L16.6 20 C16.6 20.8 7.4 20.8 7.4 20 Z|B M9 9 C9 5.4 15 5.4 15 9 Z|D O 10.8 7.5 0.5|D O 12 6.7 0.5|" +
            "D O 13.2 7.5 0.5|L M9 13.4 L15 13.4"),
        PEPPERMILL("B O 12 4 1.4|" +
            "B M9.6 20.6 L9 14 C9 12.6 10.6 12 10.6 10.6 C9 9.8 9 7.6 10.6 7 C10.2 5.2 13.8 5.2 13.4 7 C15 7.6 15 9.8 13.4 10.6 C13.4 12 15 12.6 15 14 L14.4 20.6 Z|" +
            "L M9.2 16.6 L14.8 16.6"),
        NUTMEG("B E 12 12.4 6.6 8.2|L M9 7 C10.6 10 10.6 15 9 18|L M15 7 C13.4 10 13.4 15 15 18|L M12 4.4 L12 20.4"),
        CINNAMON("B M4.8 16.6 L16.6 4.8 C17.6 3.8 20.2 6.4 19.2 7.4 L7.4 19.2 C6.4 20.2 3.8 17.6 4.8 16.6 Z|L M6.2 18 L18 6.2|" +
            "L M4.8 16.6 C5.8 15.6 8.4 18.2 7.4 19.2"),
        VANILLA("B M9.4 20.8 C13 17 16.6 12 19.6 5.4 C20.1 4.4 21.7 5 21.2 6 C18.4 12.8 14.8 18 11 22 C10.3 22.7 8.8 21.6 9.4 20.8 Z|" +
            "B2 O 8 4.9 2.1|B2 O 10.95 7.04 2.1|B2 O 9.82 10.5 2.1|B2 O 6.18 10.5 2.1|B2 O 5.05 7.04 2.1|M3 O 8 8 1.5"),
        CLOVE("B M10.8 11.4 L13.2 11.4 L12.7 20.8 C12.6 21.7 11.4 21.7 11.3 20.8 Z|B M7.6 9.2 L10.4 7.6 L11 11.4 Z|" +
            "B M16.4 9.2 L13.6 7.6 L13 11.4 Z|B O 12 6.2 2.7"),
        HERB("L M12 21.4 L12 10|B M12 11 C9.4 9 9.4 5.4 12 3 C14.6 5.4 14.6 9 12 11 Z|" +
            "B M11.4 16.2 C8.4 16.6 6 14.6 5 11.6 C8 11.2 10.6 13 11.4 16.2 Z|" +
            "B M12.6 16.2 C15.6 16.6 18 14.6 19 11.6 C16 11.2 13.4 13 12.6 16.2 Z"),
        SPRIG("L M6 20.6 C10 16 14 10 17 3.4|L M8.6 17.4 L5.4 15.4|L M8.6 17.4 L11 20|L M11 14 L7.6 12.4|L M11 14 L13.8 16.2|" +
            "L M13.4 10.4 L10 9|L M13.4 10.4 L16.2 12.4|L M15.4 6.8 L12.4 5.4|L M15.4 6.8 L18.2 8.4"),
        CHIVES("B M5 21 L6.6 4.4 L8.2 4.6 L7.4 21 Z|B M9.4 21 L9.8 3 L11.4 3 L11.6 21 Z|B M13.2 21 L13.4 3.4 L15 3.6 L15.4 21 Z|" +
            "B M17.2 21 L16.6 5 L18.2 4.8 L19.4 21 Z|L2 M4.6 15.4 L19.6 15.4"),
        TUBE("B M7.4 3.6 L16.6 3.6 L15.4 15.4 L8.6 15.4 Z|L M7.6 5.8 L16.4 5.8|B M8.6 15.4 L15.4 15.4 L13.8 18 L10.2 18 Z|" +
            "B2 R 9.8 18 4.4 3 0.8|W O 12 10.6 2.3"),
        CAN("F M5.4 6.6 C5.4 9.4 18.6 9.4 18.6 6.6 L18.6 18.6 C18.6 21.4 5.4 21.4 5.4 18.6 Z|" +
            "F2 M5.4 11.2 C5.4 13.6 18.6 13.6 18.6 11.2 L18.6 15.8 C18.6 18.2 5.4 18.2 5.4 15.8 Z|" +
            "L M5.4 6.6 C5.4 9.4 18.6 9.4 18.6 6.6 L18.6 18.6 C18.6 21.4 5.4 21.4 5.4 18.6 Z|B E 12 6.6 6.6 2.4"),
        DROP("B M12 3.4 C15.6 8 18 11 18 14.6 C18 18 15.3 20.8 12 20.8 C8.7 20.8 6 18 6 14.6 C6 11 8.4 8 12 3.4 Z|" +
            "H M9 15 C9.2 16.6 10.2 17.8 11.6 18.2"),
        BROTH("L M9 7.6 C8 6.6 10 5.6 9 4|L M12.5 7.6 C11.5 6.6 13.5 5.6 12.5 4|L M16 7.6 C15 6.6 17 5.6 16 4|" +
            "B2 M3.4 11.6 L20.6 11.6 C20.6 16.6 17 19.8 12 19.8 C7 19.8 3.4 16.6 3.4 11.6 Z|B E 12 11.6 8.6 2"),
        WINE("F M7.1 8 L16.9 8 C16.4 11.2 14.6 13 12 13 C9.4 13 7.6 11.2 7.1 8 Z|" +
            "L M7 3.8 L17 3.8 C17.6 9.4 15.6 13 12 13 C8.4 13 6.4 9.4 7 3.8 Z|L M12 13 L12 19.6|L M8.4 19.8 L15.6 19.8"),
        GLASS("F M7 9 L17 9 L16 20 C16 20.7 8 20.7 8 20 Z|L M6.4 4.4 L8 20 C8 20.7 16 20.7 16 20 L17.6 4.4 Z|L2 M12.6 12 L15.6 2.4"),
        BEER("F M7.2 9 L16.8 9 L16 20 C16 20.7 8 20.7 8 20 Z|L M6.6 7 L8 20 C8 20.7 16 20.7 16 20 L17.4 7|" +
            "B2 M5.6 6.8 C5.6 4.6 8 3.8 9.4 4.8 C10.4 3 13.6 3 14.6 4.8 C16 3.8 18.4 4.6 18.4 6.8 C18.4 8.8 5.6 8.8 5.6 6.8 Z"),
        CUP("L M8.4 5.8 C7.6 5 9.2 4 8.4 3|L M12 5.8 C11.2 5 12.8 4 12 3|" +
            "B M5 8.4 L16 8.4 L15.2 16.6 C15 18.6 13.4 19.6 10.6 19.6 C7.6 19.6 6 18.6 5.8 16.6 Z|" +
            "L M16 10.4 C19.6 10 19.6 15.6 15.4 15.2|M E 10.5 8.6 5 0.9"),
        ICE("B M12 3.4 L19.6 7.6 L19.6 16.2 L12 20.6 L4.4 16.2 L4.4 7.6 Z|L M4.4 7.6 L12 11.8 L19.6 7.6|L M12 11.8 L12 20.6|" +
            "H M7 11.4 L7 14.4"),
        NUT("B M12 21 C7.4 21 5 17 5.4 12.6 C7.4 10.6 16.6 10.6 18.6 12.6 C19 17 16.6 21 12 21 Z|" +
            "B2 M4.4 11.6 C4.4 7.4 8 5.4 12 5.4 C16 5.4 19.6 7.4 19.6 11.6 C19.6 13 4.4 13 4.4 11.6 Z|L2 M12 5.4 L12 3.4"),
        ALMOND("B M12 3.4 C16 7.4 18 11.4 18 15 C18 18.6 15.4 20.8 12 20.8 C8.6 20.8 6 18.6 6 15 C6 11.4 8 7.4 12 3.4 Z|" +
            "L M12 8.4 L12 17|L M9.6 12 L9.6 16.6|L M14.4 12 L14.4 16.6"),
        PEANUT("B M12 3 C15.4 3 17 5.6 16.4 8.4 C16 10.2 15.6 11 16.4 12.6 C18.2 16.2 16.4 21 12 21 C7.6 21 5.8 16.2 7.6 12.6 C8.4 11 8 10.2 7.6 8.4 C7 5.6 8.6 3 12 3 Z|" +
            "L M10 6.4 L10 8.8|L M14 6.4 L14 8.8|L M12 5.4 L12 7.8|L M10 14.6 L10 17.6|L M14 14.6 L14 17.6|L M12 13.8 L12 18.6"),
        PAN("B M14.8 9 L20.2 3.6 L21.6 5 L16.2 10.4 Z|B O 10 13.4 6.8|L O 10 13.4 4.4"),
        BOWL("B M3.4 11 L20.6 11 C20.6 16 17 19.6 12 19.6 C7 19.6 3.4 16 3.4 11 Z|L M9 21.4 L15 21.4|L M14 11 L19.4 4.4");

        /** Read at the first use: most drawings are never shown in a session. */
        val layers: List<Layer> by lazy { data.split('|').map { layer(it) } }
    }

    enum class Kind(val art: Art, vararg val tints: Tint) {
        TOMATO(Art.TOMATO, Tint.RED, Tint.GREEN), CARROT(Art.CARROT, Tint.ORANGE, Tint.GREEN), PARSNIP(Art.CARROT, Tint.CREAM, Tint.GREEN),
        ONION(Art.ONION, Tint.AMBER), RED_ONION(Art.ONION, Tint.PURPLE), SHALLOT(Art.ONION, Tint.RUST), GARLIC(Art.GARLIC, Tint.CREAM),
        POTATO(Art.POTATO, Tint.BROWN), SWEET_POTATO(Art.POTATO, Tint.ORANGE), PEPPER(Art.PEPPER, Tint.RED, Tint.GREEN),
        PEPPER_GREEN(Art.PEPPER, Tint.GREEN, Tint.GREEN), PEPPER_YELLOW(Art.PEPPER, Tint.YELLOW, Tint.GREEN), CHILI(Art.CHILI, Tint.RED, Tint.GREEN),
        CUCUMBER(Art.CUCUMBER, Tint.GREEN), ZUCCHINI(Art.CUCUMBER, Tint.LIME), EGGPLANT(Art.EGGPLANT, Tint.PURPLE, Tint.GREEN),
        PUMPKIN(Art.PUMPKIN, Tint.ORANGE, Tint.GREEN), BROCCOLI(Art.BROCCOLI, Tint.GREEN), CAULIFLOWER(Art.BROCCOLI, Tint.CREAM),
        LETTUCE(Art.LETTUCE, Tint.GREEN), CABBAGE(Art.LETTUCE, Tint.LIME), RED_CABBAGE(Art.LETTUCE, Tint.PURPLE), SPINACH(Art.LEAF, Tint.GREEN),
        LEEK(Art.LEEK, Tint.GREEN, Tint.CREAM), CELERY(Art.CELERY, Tint.LIME, Tint.GREEN), CELERIAC(Art.BEET, Tint.CREAM, Tint.GREEN),
        ASPARAGUS(Art.ASPARAGUS, Tint.GREEN), MUSHROOM(Art.MUSHROOM, Tint.BROWN, Tint.CREAM), CORN(Art.CORN, Tint.YELLOW, Tint.GREEN),
        PEAS(Art.PEAPOD, Tint.GREEN), BEANS(Art.BEAN, Tint.RUST), CHICKPEAS(Art.BEAN, Tint.AMBER), LENTILS(Art.SEEDS, Tint.RUST),
        AVOCADO(Art.AVOCADO, Tint.GREEN, Tint.BROWN), OLIVE(Art.OLIVE, Tint.GREEN, Tint.RED), BEET(Art.BEET, Tint.PURPLE, Tint.GREEN),
        RADISH(Art.BEET, Tint.PINK, Tint.GREEN), GINGER(Art.GINGER, Tint.AMBER), VEGETABLE(Art.BEET, Tint.ORANGE, Tint.GREEN),
        APPLE(Art.APPLE, Tint.RED, Tint.GREEN, Tint.BROWN), PEAR(Art.PEAR, Tint.LIME, Tint.GREEN, Tint.BROWN), BANANA(Art.BANANA, Tint.YELLOW),
        LEMON(Art.LEMON, Tint.YELLOW), LIME(Art.LEMON, Tint.GREEN), ORANGE(Art.ORANGE, Tint.ORANGE, Tint.GREEN),
        STRAWBERRY(Art.STRAWBERRY, Tint.RED, Tint.GREEN), RASPBERRY(Art.BERRIES, Tint.PINK), BLUEBERRY(Art.BERRIES, Tint.BLUE),
        CHERRY(Art.CHERRY, Tint.RED, Tint.GREEN), GRAPES(Art.GRAPES, Tint.PURPLE, Tint.GREEN), RAISINS(Art.GRAPES, Tint.BROWN, Tint.BROWN),
        PEACH(Art.PEACH, Tint.ORANGE, Tint.GREEN), PLUM(Art.PEACH, Tint.PURPLE, Tint.GREEN), PINEAPPLE(Art.PINEAPPLE, Tint.YELLOW, Tint.GREEN),
        MELON(Art.MELON, Tint.RED, Tint.GREEN, Tint.DARK), COCONUT(Art.COCONUT, Tint.BROWN, Tint.CREAM),
        MANGO(Art.MANGO, Tint.ORANGE, Tint.GREEN, Tint.BROWN), KIWI(Art.KIWI, Tint.BROWN, Tint.GREEN, Tint.DARK),
        RHUBARB(Art.CELERY, Tint.PINK, Tint.GREEN), FRUIT(Art.APPLE, Tint.LIME, Tint.GREEN, Tint.BROWN), MEAT(Art.STEAK, Tint.RED, Tint.CREAM),
        HAM(Art.STEAK, Tint.PINK, Tint.CREAM), POULTRY(Art.DRUMSTICK, Tint.AMBER, Tint.CREAM), BACON(Art.BACON, Tint.PINK, Tint.CREAM),
        SAUSAGE(Art.SAUSAGE, Tint.RUST), FISH(Art.FISH, Tint.BLUE), SALMON(Art.FISH, Tint.PINK), SHRIMP(Art.SHRIMP, Tint.PINK),
        SHELLFISH(Art.SHELL, Tint.SLATE), EGG(Art.EGG, Tint.CREAM), MILK(Art.MILK, Tint.GREY, Tint.BLUE), CREAM(Art.CREAM, Tint.CREAM),
        YOGURT(Art.YOGURT, Tint.GREY, Tint.BLUE), BUTTER(Art.BUTTER, Tint.YELLOW), CHEESE(Art.CHEESE, Tint.YELLOW),
        SOFT_CHEESE(Art.CHEESE, Tint.CREAM), TOFU(Art.BUTTER, Tint.CREAM), FLOUR(Art.FLOUR, Tint.CREAM, Tint.AMBER),
        STARCH(Art.FLOUR, Tint.GREY, Tint.SLATE), GRAIN(Art.GRAIN, Tint.AMBER), RICE(Art.RICE, Tint.BLUE, Tint.GREY), PASTA(Art.PASTA, Tint.YELLOW),
        BREAD(Art.BREAD, Tint.BROWN), BAKING(Art.SACHET, Tint.GREY, Tint.AMBER), YEAST(Art.SACHET, Tint.CREAM, Tint.BROWN),
        DOUGH(Art.ROLLINGPIN, Tint.BROWN), GELATINE(Art.CHOCOLATE, Tint.GREY), SUGAR(Art.SUGAR, Tint.GREY), BROWN_SUGAR(Art.SUGAR, Tint.BROWN),
        HONEY(Art.JAR, Tint.AMBER, Tint.GREY), SYRUP(Art.BOTTLE, Tint.AMBER), JAM(Art.JAR, Tint.RED, Tint.GREY),
        CHOCOLATE(Art.CHOCOLATE, Tint.BROWN), WHITE_CHOCOLATE(Art.CHOCOLATE, Tint.CREAM), COCOA(Art.SPICE, Tint.DARK, Tint.BROWN),
        COOKIE(Art.COOKIE, Tint.AMBER, Tint.DARK), SWEET(Art.CANDY, Tint.PINK), SALT(Art.SALT, Tint.SLATE), PEPPERCORN(Art.PEPPERMILL, Tint.DARK),
        PAPRIKA(Art.SPICE, Tint.RED, Tint.BROWN), CURRY(Art.SPICE, Tint.YELLOW, Tint.BROWN), SPICE(Art.SPICE, Tint.RUST, Tint.BROWN),
        NUTMEG(Art.NUTMEG, Tint.BROWN), CINNAMON(Art.CINNAMON, Tint.BROWN), VANILLA(Art.VANILLA, Tint.DARK, Tint.CREAM, Tint.YELLOW),
        CLOVE(Art.CLOVE, Tint.DARK), HERB(Art.HERB, Tint.GREEN), SPRIG(Art.SPRIG, Tint.GREEN), BAY(Art.LEAF, Tint.LIME),
        CHIVES(Art.CHIVES, Tint.GREEN, Tint.CREAM), OIL(Art.BOTTLE, Tint.YELLOW), OLIVE_OIL(Art.BOTTLE, Tint.LIME), VINEGAR(Art.BOTTLE, Tint.PURPLE),
        SAUCE(Art.BOTTLE, Tint.DARK), KETCHUP(Art.BOTTLE, Tint.RED), SPIRIT(Art.BOTTLE, Tint.BROWN), MUSTARD(Art.JAR, Tint.YELLOW, Tint.GREY),
        MAYO(Art.JAR, Tint.CREAM, Tint.GREY), PESTO(Art.JAR, Tint.GREEN, Tint.GREY), TOMATO_PASTE(Art.TUBE, Tint.RED, Tint.GREY),
        CANNED_TOMATO(Art.CAN, Tint.GREY, Tint.RED), CAN(Art.CAN, Tint.GREY, Tint.SLATE), WATER(Art.DROP, Tint.BLUE),
        BROTH(Art.BROTH, Tint.AMBER, Tint.SLATE), WINE(Art.WINE, Tint.WINE), WHITE_WINE(Art.WINE, Tint.YELLOW),
        JUICE(Art.GLASS, Tint.ORANGE, Tint.RED), DRINK(Art.BEER, Tint.AMBER, Tint.CREAM), COFFEE(Art.CUP, Tint.BROWN), ICE(Art.ICE, Tint.BLUE),
        NUT(Art.NUT, Tint.BROWN, Tint.DARK), ALMOND(Art.ALMOND, Tint.BROWN), PISTACHIO(Art.ALMOND, Tint.LIME), PEANUT(Art.PEANUT, Tint.AMBER),
        SEEDS(Art.SEEDS, Tint.AMBER), PINE_NUTS(Art.SEEDS, Tint.CREAM), TOOL(Art.PAN, Tint.SLATE), OTHER(Art.BOWL, Tint.GREY);
    }

    companion object {
        /** The side of the symbol beside an ingredient in a list, in screen units: about the height of a line of its text. */
        const val SIZE = 26
        /** The same beside the larger text of the ingredients card. */
        const val SIZE_LARGE = 30

        private const val GRID = 24f
        private const val LINE = 1.3f
        private const val PATCH = 0xCCFFFFFF.toInt()
        private const val GLINT = 0xD9FFFFFF.toInt()

        private fun mix(a: Int, b: Int, t: Float): Int {
            fun channel(shift: Int): Int {
                val x = (a shr shift) and 0xFF
                val y = (b shr shift) and 0xFF
                return (x + (y - x) * t + 0.5f).toInt() shl shift
            }
            return 0xFF000000.toInt() or channel(16) or channel(8) or channel(0)
        }

        /** "B2 M12 7 L…" : the style, the hue (1 when absent) and the path. */
        internal fun layer(text: String): Layer {
            val space = text.indexOf(' ')
            val tint = if (space > 1) text[1] - '1' else 0
            return Layer(text[0], tint, path(text.substring(space + 1)))
        }

        internal fun path(text: String): Path {
            val path = Path()
            val n = FloatArray(6)
            var i = 0
            while (i < text.length) {
                val command = text[i]
                if (command == ' ') {
                    i++
                    continue
                }
                i++
                val count = when (command) {
                    'M', 'L' -> 2
                    'C' -> 6
                    'Q', 'E' -> 4
                    'O' -> 3
                    'R' -> 5
                    'Z' -> 0
                    else -> throw IllegalArgumentException("path: $text")
                }
                for (k in 0 until count) {
                    while (i < text.length && text[i] == ' ') i++
                    val start = i
                    while (i < text.length && text[i] != ' ') i++
                    n[k] = text.substring(start, i).toFloat()
                }
                when (command) {
                    'M' -> path.moveTo(n[0], n[1])
                    'L' -> path.lineTo(n[0], n[1])
                    'C' -> path.cubicTo(n[0], n[1], n[2], n[3], n[4], n[5])
                    'Q' -> path.quadTo(n[0], n[1], n[2], n[3])
                    'O' -> path.addCircle(n[0], n[1], n[2], Path.Direction.CW)
                    'E' -> path.addOval(n[0] - n[2], n[1] - n[3], n[0] + n[2], n[1] + n[3], Path.Direction.CW)
                    'R' -> path.addRoundRect(n[0], n[1], n[0] + n[2], n[1] + n[3], n[4], n[4], Path.Direction.CW)
                    else -> path.close()
                }
            }
            return path
        }
    }
}
