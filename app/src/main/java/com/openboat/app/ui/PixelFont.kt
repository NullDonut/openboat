package com.openboat.app.ui

import android.graphics.Canvas
import android.graphics.Paint

/**
 * A small square-cell pixel font used by the clock preview and the large
 * numbers on the home/health screens. It is drawn entirely with Canvas calls,
 * so the app ships no font files. Cells use rounded squares; at small sizes the
 * result reads as a dot matrix, at large sizes the cells merge into strokes.
 */
internal object PixelFont {

    class Glyph(val columns: Int, val rows: IntArray)

    private val space = Glyph(2, intArrayOf(0, 0, 0, 0, 0, 0, 0))

    private val glyphs: Map<Char, Glyph> = mapOf(
        '0' to Glyph(5, intArrayOf(0b01110, 0b10001, 0b10011, 0b10101, 0b11001, 0b10001, 0b01110)),
        '1' to Glyph(5, intArrayOf(0b00100, 0b01100, 0b00100, 0b00100, 0b00100, 0b00100, 0b01110)),
        '2' to Glyph(5, intArrayOf(0b01110, 0b10001, 0b00001, 0b00010, 0b00100, 0b01000, 0b11111)),
        '3' to Glyph(5, intArrayOf(0b11111, 0b00010, 0b00100, 0b00010, 0b00001, 0b10001, 0b01110)),
        '4' to Glyph(5, intArrayOf(0b00010, 0b00110, 0b01010, 0b10010, 0b11111, 0b00010, 0b00010)),
        '5' to Glyph(5, intArrayOf(0b11111, 0b10000, 0b11110, 0b00001, 0b00001, 0b10001, 0b01110)),
        '6' to Glyph(5, intArrayOf(0b00110, 0b01000, 0b10000, 0b11110, 0b10001, 0b10001, 0b01110)),
        '7' to Glyph(5, intArrayOf(0b11111, 0b00001, 0b00010, 0b00100, 0b01000, 0b01000, 0b01000)),
        '8' to Glyph(5, intArrayOf(0b01110, 0b10001, 0b10001, 0b01110, 0b10001, 0b10001, 0b01110)),
        '9' to Glyph(5, intArrayOf(0b01110, 0b10001, 0b10001, 0b01111, 0b00001, 0b00010, 0b01100)),
        ':' to Glyph(1, intArrayOf(0, 0, 0b1, 0, 0b1, 0, 0)),
        ',' to Glyph(2, intArrayOf(0, 0, 0, 0, 0, 0b10, 0b01)),
        '.' to Glyph(1, intArrayOf(0, 0, 0, 0, 0, 0, 0b1)),
        '-' to Glyph(3, intArrayOf(0, 0, 0, 0b111, 0, 0, 0)),
        ' ' to space,
    )

    private fun glyph(ch: Char): Glyph = glyphs[ch] ?: space

    /** Number of cells across [text], including the one-cell gaps between glyphs. */
    fun columns(text: String): Int {
        if (text.isEmpty()) return 1
        var total = 0
        for (ch in text) total += glyph(ch).columns
        total += text.length - 1
        return if (total < 1) 1 else total
    }

    /**
     * Draws [text] with the top-left of its glyph box at ([left], [top]).
     * Returns the advance width.
     */
    fun draw(
        canvas: Canvas,
        text: String,
        left: Float,
        top: Float,
        pitch: Float,
        color: Int,
        paint: Paint,
        cellFraction: Float = 0.84f,
    ): Float {
        paint.style = Paint.Style.FILL
        paint.color = color
        val cell = pitch * cellFraction
        val inset = (pitch - cell) / 2f
        val corner = cell * 0.30f
        var x = left
        for (ch in text) {
            val g = glyph(ch)
            for (row in 0 until 7) {
                val bits = g.rows[row]
                for (col in 0 until g.columns) {
                    if (((bits shr (g.columns - 1 - col)) and 1) == 1) {
                        val cellLeft = x + col * pitch + inset
                        val cellTop = top + row * pitch + inset
                        canvas.drawRoundRect(
                            cellLeft,
                            cellTop,
                            cellLeft + cell,
                            cellTop + cell,
                            corner,
                            corner,
                            paint,
                        )
                    }
                }
            }
            x += (g.columns + 1) * pitch
        }
        return columns(text) * pitch
    }

    /** Height of [lines] rows of text, including [gapRows] between lines. */
    fun height(lines: Int, pitch: Float, gapRows: Int = 2): Float =
        (7 * lines + (lines - 1) * gapRows) * pitch
}
