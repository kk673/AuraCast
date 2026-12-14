package com.auradevices.mirror

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.content.res.Resources
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.graphics.drawable.RippleDrawable
import android.graphics.drawable.StateListDrawable
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import kotlin.math.roundToInt

internal fun Context.dp(value: Int): Int = (resources.displayMetrics.density * value).roundToInt()

internal fun Context.surface(color: Int, radius: Int, stroke: Int? = null, strokeWidth: Int = 1) =
    GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radius).toFloat()
        if (stroke != null) setStroke(dp(strokeWidth), stroke)
    }

internal fun Context.mirrorCard() = LinearLayout(this).apply {
    orientation = LinearLayout.VERTICAL
    background = surface(getColor(R.color.mirror_surface), 26)
    setPadding(dp(16), dp(14), dp(16), dp(14))
}

private fun Context.platformRow(title: String, description: String, resource: Int, action: () -> Unit) =
    LinearLayout(this).apply {
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = dp(72)
        setPadding(dp(16), dp(10), dp(16), dp(10))
        val fill = context.getColor(R.color.mirror_surface)
        background = RippleDrawable(ColorStateList.valueOf(0x22000000), StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_focused),
                context.surface(fill, 20, context.getColor(R.color.mirror_accent), 2))
            addState(intArrayOf(), context.surface(fill, 20))
        }, null)
        addView(ImageView(context).apply {
            setImageResource(resource)
            setColorFilter(context.getColor(R.color.mirror_accent))
        }, LinearLayout.LayoutParams(dp(24), dp(24)))
        addView(LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            addView(context.mirrorText(title, 18f, 24f, medium = true))
            addView(context.mirrorText(description, 14f, 20f, R.color.mirror_secondary))
        }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(16) })
        addView(context.mirrorText("›", 24f, 28f, R.color.mirror_secondary))
        contentDescription = "$title. $description"
        isFocusable = true
        setOnClickListener { action() }
        accessibilityDelegate = object : View.AccessibilityDelegate() {
            override fun onInitializeAccessibilityNodeInfo(host: View, info: android.view.accessibility.AccessibilityNodeInfo) {
                super.onInitializeAccessibilityNodeInfo(host, info)
                info.className = Button::class.java.name
            }
        }
    }

internal fun Context.mirrorText(
    value: String,
    size: Float,
    line: Float,
    color: Int = R.color.mirror_text,
    medium: Boolean = false,
) = TextView(this).apply {
    text = value
    textSize = size
    setLineHeight(android.util.TypedValue.COMPLEX_UNIT_SP, line)
    setTextColor(context.getColor(color))
    if (medium) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
}

internal fun Context.mirrorButton(title: String, accent: Boolean = false, action: () -> Unit) =
    Button(this).apply {
        text = title
        textSize = 16f
        setLineHeight(android.util.TypedValue.COMPLEX_UNIT_SP, 22f)
        setAllCaps(false)
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        minHeight = resources.getDimensionPixelSize(R.dimen.mirror_action_height)
        setPadding(dp(16), dp(8), dp(16), dp(8))
        setTextColor(context.getColor(if (accent) R.color.mirror_on_accent else R.color.mirror_text))
        val fill = context.getColor(if (accent) R.color.mirror_accent else R.color.mirror_neutral)
        val focus = context.getColor(if (accent) R.color.mirror_on_accent else R.color.mirror_accent)
        val states = StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_focused), context.surface(fill, 18, focus, 2))
            addState(intArrayOf(), context.surface(fill, 18))
        }
        background = RippleDrawable(ColorStateList.valueOf(0x22000000), states, null)
        setOnClickListener { action() }
    }

internal fun Resources.mirrorBarHeight(): Int {
    val height = getDimensionPixelSize(R.dimen.mirror_compact_button_height)
    if (configuration.fontScale <= 1.2f) return height
    val twoLines = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 36f, displayMetrics).roundToInt()
    return maxOf(height, twoLines + getDimensionPixelSize(R.dimen.mirror_video_control_gap) * 2)
}

internal class MirrorBarAction(
    context: Context,
    title: String,
    resource: Int,
    danger: Boolean = false,
    private val iconOnly: Boolean = false,
    action: () -> Unit,
) : LinearLayout(context) {
    private val iconSize = resources.getDimensionPixelSize(R.dimen.mirror_compact_icon_size)
    private val iconGap = context.dp(4)
    private val colors = ColorStateList(
        arrayOf(intArrayOf(android.R.attr.state_selected), intArrayOf()),
        intArrayOf(context.getColor(R.color.mirror_accent),
            context.getColor(if (danger) R.color.mirror_error else R.color.mirror_text)),
    )
    private val icon = ImageView(context).apply {
        setImageResource(resource)
        imageTintList = colors
        isDuplicateParentStateEnabled = true
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    private val label = context.mirrorText(title, 13f, 18f, medium = true).apply {
        gravity = Gravity.CENTER
        visibility = if (iconOnly) View.GONE else View.VISIBLE
        maxLines = if (resources.configuration.fontScale > 1.2f) 2 else 1
        setTextColor(colors)
        isDuplicateParentStateEnabled = true
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    init {
        gravity = Gravity.CENTER
        setPadding(context.dp(2), 0, context.dp(2), 0)
        addView(icon, LayoutParams(iconSize, iconSize).apply { if (!iconOnly) marginEnd = iconGap })
        addView(label, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        val states = StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_focused), context.surface(
                context.getColor(R.color.mirror_neutral), 8, context.getColor(R.color.mirror_accent), 2))
            addState(intArrayOf(android.R.attr.state_selected), context.surface(context.getColor(R.color.mirror_neutral), 8))
            addState(intArrayOf(), context.surface(Color.TRANSPARENT, 8))
        }
        background = RippleDrawable(ColorStateList.valueOf(0x22000000), states, null)
        contentDescription = title
        isFocusable = true
        setOnClickListener { action() }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val available = MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight
        val inlineWidth = iconSize + iconGap + label.paint.measureText(label.text.toString())
        icon.visibility = if (iconOnly || available >= inlineWidth) View.VISIBLE else View.GONE
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    override fun getAccessibilityClassName(): CharSequence = Button::class.java.name

    fun setActionIcon(resource: Int) = icon.setImageResource(resource)
}

internal fun Context.mirrorIcon(label: String, resource: Int, compact: Boolean = false, action: () -> Unit): ImageButton =
    ImageButton(this).apply {
        val dark = Color.rgb(37, 41, 50)
        val blue = Color.rgb(0, 114, 222)
        val ring = Color.rgb(189, 215, 255)
        val touchSize = resources.getDimensionPixelSize(R.dimen.mirror_action_height)
        val touchHeight = if (compact) resources.getDimensionPixelSize(R.dimen.mirror_compact_button_height) else touchSize
        val faceSize = resources.getDimensionPixelSize(if (compact) R.dimen.mirror_icon_size else R.dimen.mirror_icon_face)
        val iconSize = resources.getDimensionPixelSize(if (compact) R.dimen.mirror_compact_icon_size else R.dimen.mirror_icon_size)
        val faceInset = (touchSize - faceSize) / 2
        val faceInsetVertical = (touchHeight - faceSize) / 2
        val iconInset = (touchSize - iconSize) / 2
        val iconInsetVertical = (touchHeight - iconSize) / 2
        fun face(color: Int, border: Int, line: Int) =
            InsetDrawable(context.surface(color, if (compact) 12 else 28, border, line),
                faceInset, faceInsetVertical, faceInset, faceInsetVertical)
        background = StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_focused, android.R.attr.state_selected), face(blue, ring, 2))
            addState(intArrayOf(android.R.attr.state_focused), face(dark, ring, 2))
            addState(intArrayOf(android.R.attr.state_selected), face(blue, Color.WHITE, 1))
            addState(intArrayOf(), face(dark, Color.WHITE, 1))
        }
        contentDescription = label
        tooltipText = label
        scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
        setPadding(iconInset, iconInsetVertical, iconInset, iconInsetVertical)
        setImageResource(resource)
        setOnClickListener { action() }
    }

internal class ConnectionPane(context: Context, title: String, description: String) : ScrollView(context) {
    val heading = context.mirrorText(title, 32f, 40f).apply {
        typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
        isAccessibilityHeading = true
    }
    val message = context.mirrorText(description, 16f, 24f, R.color.mirror_secondary)
    val actions = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }

    init {
        isFillViewport = true
        setBackgroundColor(context.getColor(R.color.mirror_background))
        val inset = if (resources.configuration.screenWidthDp < 360) context.dp(16)
            else resources.getDimensionPixelSize(R.dimen.mirror_page_inset)
        setOnApplyWindowInsetsListener { view, insets ->
            val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            view.setPadding(inset + bars.left, inset + bars.top, inset + bars.right, inset + bars.bottom)
            insets
        }
        setPadding(inset, inset, inset, inset)
        val body = object : LinearLayout(context) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val width = minOf(MeasureSpec.getSize(widthMeasureSpec),
                    resources.getDimensionPixelSize(R.dimen.mirror_page_max_width))
                super.onMeasure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), heightMeasureSpec)
            }
        }.apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val header = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            minimumHeight = context.dp(88)
            heading.gravity = Gravity.CENTER
            message.gravity = Gravity.CENTER
            message.visibility = if (description.isBlank()) View.GONE else View.VISIBLE
            addView(heading, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
            addView(message, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = context.dp(8)
            })
        }
        body.addView(header, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        body.addView(actions, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            topMargin = context.dp(16)
        })
        addView(body, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER_HORIZONTAL))
    }

    fun addAction(view: View, gap: Int = 8) {
        actions.addView(view, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            if (actions.childCount > 0) topMargin = context.dp(gap)
        })
    }
}

internal class LauncherActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pane = ConnectionPane(this, AuraCastIdentity.BRAND, "AURA에 폰·태블릿 화면을 띄우고 바로 조작하세요.")
        val sources = mirrorCard().apply {
            setPadding(dp(4), dp(4), dp(4), dp(4))
            addView(platformRow("Android", "송신 앱에서 화면 공유", R.drawable.ic_mirror_phone) {
                startActivity(Intent(this@LauncherActivity, AndroidMirrorActivity::class.java))
            }, LinearLayout.LayoutParams(-1, -2))
            addView(View(this@LauncherActivity).apply {
                setBackgroundColor(getColor(R.color.mirror_divider))
            }, LinearLayout.LayoutParams(-1, dp(1)).apply {
                marginStart = dp(16)
                marginEnd = dp(16)
            })
            addView(platformRow("iPhone · iPad", "제어 센터에서 AirPlay", R.drawable.ic_mirror_airplay) {
                startActivity(Intent(this@LauncherActivity, AirPlayActivity::class.java))
            }, LinearLayout.LayoutParams(-1, -2))
        }
        pane.addAction(sources)
        pane.addVerificationLauncher(this)
        setContentView(pane)
    }
}

/** Keeps the decoder surface attached while the waiting screen and controls change. */
internal class MirrorScreen(
    activity: Activity,
    title: String,
    description: String,
    video: View,
) : FrameLayout(activity) {
    val videoCornerInset = resources.getDimensionPixelSize(R.dimen.mirror_video_corner_inset)
    val picture = MirrorPicture(activity, videoCornerInset, video)
    val waiting = ConnectionPane(activity, title, description)
    val controls = FrameLayout(activity)

    init {
        addView(picture, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(waiting, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(controls, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        controls.visibility = GONE
    }

    fun showVideo(visible: Boolean) {
        waiting.visibility = if (visible) GONE else VISIBLE
        controls.visibility = if (visible) VISIBLE else GONE
    }
}
