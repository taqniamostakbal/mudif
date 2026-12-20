package com.bolm.mudif.ui.games

import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.content.res.ResourcesCompat
import com.bolm.mudif.R

/**
 * Shared Mudif game-surface design system: brand purple #593BFE,
 * Cairo everywhere, one spacing scale (4/8/12/16/24), 20dp cards,
 * 14dp buttons, pill chips, real vector icons for every action
 * and state, press states on every tappable surface.
 *
 * Used by the PC library and the engine-components screens so
 * the two programmatic UIs stop drifting apart. Dark mode gets
 * its own surfaces; purple stays purple day and night.
 */
object MudifGameUi {

    val PURPLE: Int = Color.parseColor("#593BFE")
    val PURPLE_DARK: Int = Color.parseColor("#4527D6")
    val PURPLE_DEEP: Int = Color.parseColor("#3D2BB5")
    val ON_PURPLE_SOFT: Int = Color.parseColor("#E6E6FF")
    val GREEN: Int = Color.parseColor("#12805C")
    val GREEN_BG: Int = Color.parseColor("#E2F5EC")
    val RED: Int = Color.parseColor("#B3261E")
    val RED_BG: Int = Color.parseColor("#FDECEA")
    val AMBER: Int = Color.parseColor("#8A5A00")
    val AMBER_BG: Int = Color.parseColor("#FFF3D6")

    fun night(context: Context): Boolean =
        (context.resources.configuration.uiMode and
            Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES

    fun screenBg(context: Context): Int =
        if (night(context)) Color.parseColor("#120E24")
        else Color.parseColor("#F7F6FF")

    fun cardBg(context: Context): Int =
        if (night(context)) Color.parseColor("#1D1738")
        else Color.WHITE

    fun cardStroke(context: Context): Int =
        if (night(context)) Color.parseColor("#352B63")
        else Color.parseColor("#E5E0FF")

    fun textMain(context: Context): Int =
        if (night(context)) Color.WHITE else Color.parseColor("#241B4D")

    fun textSoft(context: Context): Int =
        if (night(context)) Color.parseColor("#CFC8F5")
        else Color.parseColor("#4A4370")

    fun chipBg(context: Context): Int =
        if (night(context)) Color.parseColor("#2A2154")
        else Color.parseColor("#F0EEFF")

    fun dp(context: Context, value: Int): Int =
        (value * context.resources.displayMetrics.density).toInt()

    fun cairo(context: Context): Typeface? =
        runCatching { ResourcesCompat.getFont(context, R.font.cairo) }
            .getOrNull()

    fun rounded(
        context: Context,
        fill: Int,
        radiusDp: Int,
        stroke: Int? = null,
        strokeDp: Int = 1
    ): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(context, radiusDp).toFloat()
        setColor(fill)
        if (stroke != null) setStroke(dp(context, strokeDp), stroke)
    }

    /** Pressed = darker fill, disabled = washed out. No dead look. */
    fun pressable(
        context: Context,
        fill: Int,
        pressedFill: Int,
        radiusDp: Int,
        stroke: Int? = null
    ): StateListDrawable = StateListDrawable().apply {
        addState(
            intArrayOf(android.R.attr.state_pressed),
            rounded(context, pressedFill, radiusDp, stroke)
        )
        addState(
            intArrayOf(-android.R.attr.state_enabled),
            rounded(
                context,
                Color.argb(90, Color.red(fill), Color.green(fill), Color.blue(fill)),
                radiusDp, stroke
            )
        )
        addState(intArrayOf(), rounded(context, fill, radiusDp, stroke))
    }

    /** Tactile press: slight shrink while touched, springs back. */
    fun tactile(view: View) {
        view.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN ->
                    v.animate().scaleX(0.97f).scaleY(0.97f).setDuration(70).start()
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL ->
                    v.animate().scaleX(1f).scaleY(1f).setDuration(120).start()
            }
            false
        }
    }

    fun icon(
        context: Context,
        res: Int,
        tint: Int,
        sizeDp: Int = 22
    ): ImageView = ImageView(context).apply {
        setImageResource(res)
        setColorFilter(tint)
        layoutParams = LinearLayout.LayoutParams(
            dp(context, sizeDp), dp(context, sizeDp)
        )
    }

    /** Icon in a soft purple tile: the card anchor. */
    fun iconTile(
        context: Context,
        res: Int,
        tint: Int = PURPLE,
        tileDp: Int = 48,
        iconDp: Int = 26
    ): LinearLayout = LinearLayout(context).apply {
        gravity = Gravity.CENTER
        background = rounded(context, chipBg(context), 14)
        layoutParams = LinearLayout.LayoutParams(
            dp(context, tileDp), dp(context, tileDp)
        )
        addView(icon(context, res, tint, iconDp))
    }

    fun title(context: Context, text: String, sizeSp: Float = 19f): TextView =
        TextView(context).apply {
            this.text = text
            textSize = sizeSp
            typeface = cairo(context)
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(textMain(context))
            includeFontPadding = false
        }

    fun body(
        context: Context,
        text: String,
        sizeSp: Float = 13.5f,
        color: Int = textSoft(context)
    ): TextView = TextView(context).apply {
        this.text = text
        textSize = sizeSp
        typeface = cairo(context)
        setTextColor(color)
        setLineSpacing(0f, 1.25f)
    }

    /** Purple gradient header with icon tile, title, subtitle. */
    fun header(
        context: Context,
        iconRes: Int,
        title: String,
        subtitle: String
    ): LinearLayout {
        val header = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            background = GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                intArrayOf(PURPLE, PURPLE_DEEP)
            )
            setPadding(dp(context, 20), dp(context, 22), dp(context, 20), dp(context, 18))
        }
        val top = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val tile = LinearLayout(context).apply {
            gravity = Gravity.CENTER
            background = rounded(
                context, Color.argb(46, 255, 255, 255), 14
            )
            layoutParams = LinearLayout.LayoutParams(
                dp(context, 52), dp(context, 52)
            ).apply { marginEnd = dp(context, 14) }
            addView(icon(context, iconRes, Color.WHITE, 30))
        }
        top.addView(tile)
        val texts = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        }
        texts.addView(TextView(context).apply {
            text = title
            textSize = 24f
            typeface = cairo(context)
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.WHITE)
            includeFontPadding = false
        })
        texts.addView(body(context, subtitle, 13.5f, ON_PURPLE_SOFT).apply {
            setPadding(0, dp(context, 4), 0, 0)
        })
        top.addView(texts)
        header.addView(top)
        return header
    }

    /** The one card shape: 20dp radius, hairline stroke, 16dp pad. */
    fun card(context: Context): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        layoutDirection = View.LAYOUT_DIRECTION_RTL
        background = rounded(context, cardBg(context), 20, cardStroke(context))
        elevation = dp(context, 2).toFloat()
        setPadding(dp(context, 16), dp(context, 16), dp(context, 16), dp(context, 16))
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply {
            bottomMargin = dp(context, 12)
        }
    }

    /** Pill chip: icon + short label, state colours by caller. */
    fun chip(
        context: Context,
        text: String,
        iconRes: Int? = null,
        fg: Int = PURPLE,
        bg: Int = chipBg(context)
    ): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        background = rounded(context, bg, 999)
        setPadding(dp(context, 10), dp(context, 5), dp(context, 10), dp(context, 5))
        layoutParams = LinearLayout.LayoutParams(-2, -2).apply {
            marginEnd = dp(context, 6)
            bottomMargin = dp(context, 6)
        }
        if (iconRes != null) {
            addView(icon(context, iconRes, fg, 14).apply {
                (layoutParams as LinearLayout.LayoutParams).marginEnd =
                    dp(context, 5)
            })
        }
        addView(TextView(context).apply {
            this.text = text
            textSize = 12f
            typeface = cairo(context)
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(fg)
            includeFontPadding = false
        })
    }

    enum class ButtonKind { PRIMARY, SECONDARY, DANGER, ON_PURPLE }

    fun button(
        context: Context,
        label: String,
        iconRes: Int?,
        kind: ButtonKind,
        onClick: () -> Unit
    ): Button {
        val (fill, pressed, fg, stroke) = when (kind) {
            ButtonKind.PRIMARY ->
                listOf(PURPLE, PURPLE_DARK, Color.WHITE, null)
            ButtonKind.SECONDARY ->
                listOf(chipBg(context), cardStroke(context), PURPLE, cardStroke(context))
            ButtonKind.DANGER ->
                listOf(RED_BG, Color.parseColor("#F9D7D4"), RED, null)
            ButtonKind.ON_PURPLE ->
                listOf(Color.WHITE, ON_PURPLE_SOFT, PURPLE, null)
        }
        @Suppress("UNCHECKED_CAST")
        val strokeColor = stroke as Int?
        return Button(context).apply {
            text = label
            textSize = 14.5f
            typeface = cairo(context)
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(fg as Int)
            isAllCaps = false
            minHeight = dp(context, 48)
            background = pressable(
                context, fill as Int, pressed as Int, 14, strokeColor
            )
            if (iconRes != null) {
                val drawable = ContextCompat.getDrawable(context, iconRes)
                    ?.mutate()
                drawable?.setTint(fg)
                val size = dp(context, 20)
                drawable?.setBounds(0, 0, size, size)
                setCompoundDrawablesRelative(drawable, null, null, null)
                compoundDrawablePadding = dp(context, 7)
            }
            setPadding(dp(context, 14), dp(context, 10), dp(context, 14), dp(context, 10))
            setOnClickListener { onClick() }
            tactile(this)
        }
    }

    /** Small labelled icon action for secondary rows. */
    fun smallAction(
        context: Context,
        label: String,
        iconRes: Int,
        danger: Boolean = false,
        onClick: () -> Unit
    ): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
        background = pressable(
            context,
            if (danger) RED_BG else chipBg(context),
            if (danger) Color.parseColor("#F9D7D4") else cardStroke(context),
            14
        )
        setPadding(dp(context, 6), dp(context, 10), dp(context, 6), dp(context, 8))
        layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply {
            marginEnd = dp(context, 8)
        }
        addView(icon(
            context, iconRes, if (danger) RED else PURPLE, 22
        ))
        addView(TextView(context).apply {
            text = label
            textSize = 11.5f
            gravity = Gravity.CENTER
            typeface = cairo(context)
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(if (danger) RED else textMain(context))
            setPadding(0, dp(context, 4), 0, 0)
            includeFontPadding = false
        })
        isClickable = true
        isFocusable = true
        setOnClickListener { onClick() }
        tactile(this)
    }

    /** Icon + label + value row; replaces stacked paragraphs. */
    fun infoRow(
        context: Context,
        iconRes: Int,
        label: String,
        value: String
    ): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(0, dp(context, 5), 0, dp(context, 5))
        addView(icon(context, iconRes, PURPLE, 18).apply {
            (layoutParams as LinearLayout.LayoutParams).marginEnd = dp(context, 9)
        })
        addView(TextView(context).apply {
            text = label
            textSize = 13f
            typeface = cairo(context)
            setTextColor(textSoft(context))
            layoutParams = LinearLayout.LayoutParams(
                dp(context, 104), -2
            )
        })
        addView(TextView(context).apply {
            text = value
            textSize = 13f
            typeface = cairo(context)
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(textMain(context))
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        })
    }

    enum class BannerKind { OK, WARN, BLOCKED, INFO }

    /** State banner: tinted surface, state icon, title + detail. */
    fun banner(
        context: Context,
        kind: BannerKind,
        title: String,
        detail: String
    ): LinearLayout {
        val (fg, bg, iconRes) = when (kind) {
            BannerKind.OK -> Triple(GREEN, GREEN_BG, R.drawable.ic_g_check)
            BannerKind.WARN -> Triple(AMBER, AMBER_BG, R.drawable.ic_g_alert)
            BannerKind.BLOCKED -> Triple(RED, RED_BG, R.drawable.ic_g_shield)
            BannerKind.INFO -> Triple(PURPLE, chipBg(context), R.drawable.ic_g_clock)
        }
        return LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = rounded(context, bg, 16)
            setPadding(dp(context, 14), dp(context, 12), dp(context, 14), dp(context, 12))
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply {
                topMargin = dp(context, 12)
            }
            addView(icon(context, iconRes, fg, 24).apply {
                (layoutParams as LinearLayout.LayoutParams).marginEnd =
                    dp(context, 11)
            })
            val texts = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
            }
            texts.addView(TextView(context).apply {
                text = title
                textSize = 14.5f
                typeface = cairo(context)
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(fg)
                includeFontPadding = false
            })
            if (detail.isNotBlank()) {
                texts.addView(body(context, detail, 12.5f, textSoft(context)).apply {
                    setPadding(0, dp(context, 3), 0, 0)
                })
            }
            addView(texts)
        }
    }

    /** Empty / loading / error state with icon and optional action. */
    fun emptyState(
        context: Context,
        iconRes: Int,
        title: String,
        detail: String,
        actionLabel: String? = null,
        onAction: (() -> Unit)? = null
    ): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
        setPadding(dp(context, 28), dp(context, 44), dp(context, 28), dp(context, 44))
        addView(iconTile(context, iconRes, PURPLE, 76, 40))
        addView(title(context, title, 18f).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(context, 16), 0, 0)
        })
        addView(body(context, detail, 13.5f).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(context, 6), 0, 0)
        })
        if (actionLabel != null && onAction != null) {
            addView(button(
                context, actionLabel, R.drawable.ic_g_plus,
                ButtonKind.PRIMARY, onAction
            ).apply {
                layoutParams = LinearLayout.LayoutParams(-2, -2).apply {
                    topMargin = dp(context, 18)
                }
            })
        }
    }
}
