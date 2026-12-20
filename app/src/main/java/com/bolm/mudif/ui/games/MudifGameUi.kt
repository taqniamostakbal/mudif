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

    // Sample A (light clean) tokens, verbatim from styles.css.
    val PURPLE: Int = Color.parseColor("#593BFE")
    val PURPLE_2: Int = Color.parseColor("#7A5CFF")
    val PURPLE_DARK: Int = Color.parseColor("#4527D6")
    val PURPLE_DEEP: Int = Color.parseColor("#3B1FD6")
    val ON_PURPLE_SOFT: Int = Color.parseColor("#EFEAFF")
    val GREEN: Int = Color.parseColor("#5EEAD4")
    val GREEN_BG: Int = Color.parseColor("#12352A")
    val RED: Int = Color.parseColor("#FDA4AF")
    val RED_SOLID: Int = Color.parseColor("#E5484D")
    val RED_BG: Int = Color.parseColor("#3D1620")
    val RED_LINE: Int = Color.parseColor("#FBD3D0")
    val AMBER: Int = Color.parseColor("#FCD34D")
    val AMBER_BG: Int = Color.parseColor("#3A2A10")

    fun night(context: Context): Boolean =
        (context.resources.configuration.uiMode and
            Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES

    // Dark premium reference concept in Mudif purple/plum.
    fun screenBg(context: Context): Int = Color.parseColor("#160A12")
    fun cardBg(context: Context): Int = Color.parseColor("#2A1422")
    fun cardStroke(context: Context): Int = Color.parseColor("#45263A")
    fun textMain(context: Context): Int = Color.WHITE
    fun textSoft(context: Context): Int = Color.parseColor("#E7C9D8")
    fun chipBg(context: Context): Int = Color.parseColor("#3A1B2E")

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
        tint: Int = Color.WHITE,
        tileDp: Int = 56,
        iconDp: Int = 30
    ): LinearLayout = LinearLayout(context).apply {
        gravity = Gravity.CENTER
        background = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(PURPLE_2, PURPLE, PURPLE_DEEP)).apply { cornerRadius = dp(context, 16).toFloat() }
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

    /** Sample A header: gradient brand tile, ink title, muted sub. */
    fun header(
        context: Context,
        iconRes: Int,
        title: String,
        subtitle: String
    ): LinearLayout {
        val header = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            setPadding(dp(context, 16), dp(context, 14), dp(context, 16), dp(context, 4))
        }
        val top = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val tile = LinearLayout(context).apply {
            gravity = Gravity.CENTER
            background = GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                intArrayOf(PURPLE_2, PURPLE, PURPLE_DEEP)
            ).apply { cornerRadius = dp(context, 16).toFloat() }
            elevation = dp(context, 4).toFloat()
            layoutParams = LinearLayout.LayoutParams(
                dp(context, 48), dp(context, 48)
            ).apply { marginEnd = dp(context, 12) }
            addView(icon(context, iconRes, Color.WHITE, 27))
        }
        top.addView(tile)
        val texts = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        }
        texts.addView(TextView(context).apply {
            gravity = Gravity.START
            text = title
            textSize = 23f
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            typeface = cairo(context)
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(textMain(context))
            includeFontPadding = false
        })
        texts.addView(body(context, subtitle, 13f, textSoft(context)).apply {
            gravity = Gravity.START
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(0, dp(context, 3), 0, 0)
        })
        top.addView(texts)
        header.addView(top)
        return header
    }

    /** The one card shape: 20dp radius, hairline stroke, 16dp pad. */
    fun card(context: Context): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        layoutDirection = View.LAYOUT_DIRECTION_RTL
        background = rounded(context, cardBg(context), 28, cardStroke(context))
        elevation = dp(context, 6).toFloat()
        setPadding(dp(context, 18), dp(context, 18), dp(context, 18), dp(context, 18))
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply {
            bottomMargin = dp(context, 16)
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
        background = rounded(context, bg, 11)
        setPadding(dp(context, 8), dp(context, 8), dp(context, 8), dp(context, 8))
        layoutParams = LinearLayout.LayoutParams(-2, -2).apply {
            marginEnd = dp(context, 8)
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
                listOf(chipBg(context), cardStroke(context), Color.WHITE, cardStroke(context))
            ButtonKind.DANGER ->
                listOf(RED_BG, Color.parseColor("#F9D7D4"), RED, null)
            ButtonKind.ON_PURPLE ->
                listOf(Color.WHITE, ON_PURPLE_SOFT, PURPLE, null)
        }
        @Suppress("UNCHECKED_CAST")
        val strokeColor = stroke as Int?
        return Button(context).apply {
            text = label
            textSize = 15f
            typeface = cairo(context)
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(fg as Int)
            isAllCaps = false
            minHeight = dp(context, 54)
            minimumHeight = dp(context, 54)
            background = pressable(
                context, fill as Int, pressed as Int, 999, strokeColor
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
            context, cardBg(context), chipBg(context), 22, cardStroke(context)
        )
        elevation = dp(context, 2).toFloat()
        setPadding(dp(context, 2), dp(context, 9), dp(context, 2), dp(context, 7))
        layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply {
            marginEnd = dp(context, 8)
        }
        addView(LinearLayout(context).apply {
            gravity = Gravity.CENTER
            background = rounded(
                context, if (danger) RED_BG else chipBg(context), 12
            )
            layoutParams = LinearLayout.LayoutParams(dp(context, 36), dp(context, 36))
            addView(icon(
                context, iconRes, if (danger) RED_SOLID else Color.WHITE, 20
            ))
        })
        addView(TextView(context).apply {
            text = label
            textSize = 11.5f
            maxLines = 1
            gravity = Gravity.CENTER
            typeface = cairo(context)
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(if (danger) RED else textMain(context))
            setPadding(0, dp(context, 5), 0, 0)
            includeFontPadding = false
        })
        isClickable = true
        isFocusable = true
        setOnClickListener { onClick() }
        tactile(this)
    }

    /** Sample A info row: tint icon tile, label, value at end. */
    fun infoRow(
        context: Context,
        iconRes: Int,
        label: String,
        value: String
    ): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(context, 13), dp(context, 4), dp(context, 13), dp(context, 4))
        minimumHeight = dp(context, 41)
        addView(iconTile(context, iconRes, Color.WHITE, 40, 22).apply {
            (layoutParams as LinearLayout.LayoutParams).marginEnd = dp(context, 11)
        })
        addView(TextView(context).apply {
            text = label
            textSize = 13.5f
            typeface = cairo(context)
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(textMain(context))
            includeFontPadding = false
        })
        addView(TextView(context).apply {
            gravity = Gravity.END
            text = value
            textSize = 12.5f
            maxLines = 2
            typeface = cairo(context)
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(textSoft(context))
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        })
        addView(icon(context, R.drawable.ic_g_chevron, textSoft(context), 16))
    }

    /** Bordered info list container from sample A. */
    fun infoList(context: Context): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        background = rounded(context, cardBg(context), 24, cardStroke(context))
        elevation = dp(context, 2).toFloat()
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply {
            topMargin = dp(context, 10)
        }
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
            background = rounded(context, bg, 16, if (kind == BannerKind.BLOCKED) RED_LINE else null)
            setPadding(dp(context, 12), dp(context, 10), dp(context, 12), dp(context, 10))
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply {
                topMargin = dp(context, 12)
            }
            addView(LinearLayout(context).apply {
                gravity = Gravity.CENTER
                background = rounded(
                    context,
                    if (kind == BannerKind.BLOCKED) RED_SOLID else fg, 13
                )
                elevation = dp(context, 3).toFloat()
                layoutParams = LinearLayout.LayoutParams(
                    dp(context, 40), dp(context, 40)
                ).apply { marginEnd = dp(context, 11) }
                addView(icon(context, iconRes, Color.WHITE, 22))
            })
            val texts = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
            }
            texts.addView(TextView(context).apply {
                text = title
                textSize = 15f
                typeface = cairo(context)
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(fg)
                includeFontPadding = false
            })
            if (detail.isNotBlank()) {
                texts.addView(body(context, detail, 12f, textMain(context)).apply {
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
        background = rounded(context, cardBg(context), 28, cardStroke(context))
        elevation = dp(context, 6).toFloat()
        setPadding(dp(context, 24), dp(context, 28), dp(context, 24), dp(context, 28))
        addView(iconTile(context, iconRes, Color.WHITE, 72, 38))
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

    /** Compact stat tile for 2-column grids inside cards. */
    fun statTile(
        context: Context,
        iconRes: Int,
        label: String,
        value: String
    ): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        background = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(PURPLE_2, PURPLE, PURPLE_DEEP)).apply { cornerRadius = dp(context, 16).toFloat() }
        setPadding(dp(context, 12), dp(context, 10), dp(context, 12), dp(context, 10))
        layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply {
            marginEnd = dp(context, 8)
            bottomMargin = dp(context, 8)
        }
        val top = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        top.addView(icon(context, iconRes, Color.parseColor("#C4B5FD"), 18).apply {
            (layoutParams as LinearLayout.LayoutParams).marginEnd = dp(context, 6)
        })
        top.addView(TextView(context).apply {
            text = label
            textSize = 11.5f
            typeface = cairo(context)
            setTextColor(textSoft(context))
            includeFontPadding = false
        })
        addView(top)
        addView(TextView(context).apply {
            text = value
            textSize = 13f
            maxLines = 2
            typeface = cairo(context)
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(textMain(context))
            setPadding(0, dp(context, 4), 0, 0)
            includeFontPadding = false
        })
    }
}
