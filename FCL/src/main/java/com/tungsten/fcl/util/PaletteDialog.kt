package com.tungsten.fcl.util

import android.app.Dialog
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.edit
import com.tungsten.fcl.R
import com.tungsten.fcllibrary.component.theme.ThemeEngine

/**
 * 棍木启动器 · 液态玻璃调色板：进入 App 时弹出选择主色，支持「以后不再显示」。
 */
object PaletteDialog {
    private const val PREF_PROMPT = "gunmu_palette_prompt"

    private data class Palette(val nameRes: Int, val light: Int, val dark: Int)

    private val palettes = listOf(
        Palette(R.string.palette_ember, 0xFFE06A1F.toInt(), 0xFFF07A2A.toInt()),
        Palette(R.string.palette_blue, 0xFF3B6EF6.toInt(), 0xFF5B8CFF.toInt()),
        Palette(R.string.palette_teal, 0xFF0E9F8E.toInt(), 0xFF1FC7B3.toInt()),
        Palette(R.string.palette_purple, 0xFF7C4DFF.toInt(), 0xFF9E7BFF.toInt()),
        Palette(R.string.palette_pink, 0xFFE0457B.toInt(), 0xFFFF6B9E.toInt()),
        Palette(R.string.palette_green, 0xFF12A150.toInt(), 0xFF22C55E.toInt()),
    )

    @JvmStatic
    fun show(context: Context) {
        show(context, null)
    }

    @JvmStatic
    fun show(context: Context, onDone: (() -> Unit)?) {
        val ctx = context
        val dialog = Dialog(ctx)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dialog.setContentView(R.layout.dialog_palette)
        dialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        val width = (ctx.resources.displayMetrics.widthPixels * 0.56f).toInt().coerceAtLeast(480)
        dialog.window?.setLayout(width, ViewGroup.LayoutParams.WRAP_CONTENT)

        val rows = dialog.findViewById<LinearLayout>(R.id.palette_rows)
        val never = dialog.findViewById<CheckBox>(R.id.palette_never)
        never.isChecked = !ctx.getSharedPreferences("launcher", Context.MODE_PRIVATE)
            .getBoolean(PREF_PROMPT, true)

        var index = 0
        while (index < palettes.size) {
            val row = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                )
            }
            for (i in 0 until 3) {
                val p = palettes.getOrNull(index + i) ?: break
                val cell = LinearLayout(ctx).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                }
                val swatch = View(ctx)
                val size = (ctx.resources.displayMetrics.density * 54f).toInt()
                val lp = LinearLayout.LayoutParams(size, size)
                swatch.layoutParams = lp
                swatch.background = GradientDrawable(
                    GradientDrawable.Orientation.TL_BR, intArrayOf(p.light, p.dark)
                ).apply {
                    shape = GradientDrawable.OVAL
                    setStroke((ctx.resources.displayMetrics.density * 1.5f).toInt(), 0x66FFFFFF)
                }
                val name = TextView(ctx).apply {
                    text = ctx.getString(p.nameRes)
                    setTextColor(0xE6FFFFFF.toInt())
                    textSize = 12f
                    gravity = Gravity.CENTER
                    setPadding(0, (ctx.resources.displayMetrics.density * 5f).toInt(), 0, 0)
                }
                cell.addView(swatch)
                cell.addView(name)
                cell.setOnClickListener {
                    applyPalette(ctx, p)
                    dialog.dismiss()
                }
                row.addView(cell)
            }
            rows.addView(row)
            index += 3
        }

        dialog.findViewById<TextView>(R.id.palette_done).setOnClickListener { dialog.dismiss() }
        dialog.setOnDismissListener {
            ctx.getSharedPreferences("launcher", Context.MODE_PRIVATE).edit {
                putBoolean(PREF_PROMPT, !never.isChecked)
            }
            onDone?.invoke()
        }
        try {
            dialog.show()
        } catch (_: Exception) {
            onDone?.invoke()
        }
    }

    private fun applyPalette(ctx: Context, p: Palette) {
        try {
            ThemeEngine.getInstance().applyAndSave(ctx, p.light)
            ThemeEngine.getInstance().applyAndSaveDark(ctx, p.dark)
            android.widget.Toast.makeText(ctx, R.string.palette_applied, android.widget.Toast.LENGTH_SHORT).show()
        } catch (_: Exception) {
        }
    }
}
