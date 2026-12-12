package com.bitzlink

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.View
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/** Relay Map (0.5.3): network-topology view, NOT a GPS map.
 *
 *  Draws the mesh structure on a Canvas: the host node at the
 *  centre, connected members as nodes in a circle around it,
 *  with lines from host to each member. "Me" gets a blue ring.
 *  City labels are coarse "City, Country" only, host + backups
 *  only: the host's city under the centre node, a backup's city
 *  under its node (prefixed BACKUP). Regular members never get
 *  a city label. Safe with empty lists: with no other members
 *  it just shows the host. */
class RelayMapView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private var hostName: String? = null
    private var members: List<String> = emptyList()
    private var myName: String? = null
    private var cities: Map<String, String> = emptyMap()

    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF3A3B3C.toInt()
        strokeWidth = 3f
    }
    private val hostPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF1877F2.toInt()
    }
    private val nodePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF1877F2.toInt()
        style = Paint.Style.STROKE
        strokeWidth = 5f
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textAlign = Paint.Align.CENTER
        typeface = Typeface.DEFAULT_BOLD
    }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF8B98A5.toInt()
        textAlign = Paint.Align.CENTER
    }
    private val hostLabelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF1877F2.toInt()
        textAlign = Paint.Align.CENTER
        typeface = Typeface.DEFAULT_BOLD
    }

    // Same palette as ChatActivity.avatarColor, so a ghost
    // number gets the same colour here as in the chat.
    private val palette = intArrayOf(
        0xFFE57373.toInt(), 0xFF81C784.toInt(),
        0xFF64B5F6.toInt(), 0xFFFFB74D.toInt(),
        0xFFBA68C8.toInt(), 0xFF4DB6AC.toInt(),
        0xFFF06292.toInt(), 0xFF9575CD.toInt())

    private fun dp(v: Float): Float =
        v * resources.displayMetrics.density

    private fun nodeColor(name: String): Int {
        // Math.abs(Int.MIN_VALUE) is still negative — an
        // attacker-chosen name could crash the map. Mask the
        // sign bit instead.
        val idx = (name.hashCode() and Int.MAX_VALUE) % palette.size
        return palette[idx]
    }

    /** Replace the data and redraw. Safe with null/empty lists.
     *  The host is never drawn twice: any host name in the
     *  member list is filtered out here. */
    fun setData(host: String?, members: List<String>?, me: String?,
                cities: Map<String, String>? = null) {
        hostName = host
        this.members = (members ?: emptyList()).filter { it != host }
        myName = me
        this.cities = cities ?: emptyMap()
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val cx = w / 2f
        val cy = h / 2f
        val hostR = dp(46f)
        val nodeR = dp(28f)
        val pad = dp(44f)

        // Host node at the centre.
        canvas.drawCircle(cx, cy, hostR, hostPaint)
        textPaint.textSize = dp(20f)
        canvas.drawText(Ghost.display(hostName), cx, cy + dp(7f),
            textPaint)
        hostLabelPaint.textSize = dp(12f)
        canvas.drawText("HOST", cx, cy + hostR + dp(18f),
            hostLabelPaint)
        // Host city, coarse only, under the HOST label.
        cities[hostName]?.let { city ->
            labelPaint.textSize = dp(12f)
            canvas.drawText(city, cx, cy + hostR + dp(36f),
                labelPaint)
        }

        val list = members
        if (list.isEmpty()) {
            labelPaint.textSize = dp(14f)
            canvas.drawText("No other members yet",
                cx, cy + hostR + dp(44f), labelPaint)
            return
        }

        // Ring radius: fit inside the view, clear of the host.
        val maxR = max(min(w, h) / 2f - nodeR - pad,
            hostR + nodeR + dp(20f))
        // Two rings when there are many members, so nodes do
        // not overlap: 8 on the inner ring, the rest outer.
        val twoRings = list.size > 8
        val innerR = if (twoRings) maxR * 0.55f else maxR
        val outerR = maxR
        val innerCount = if (twoRings) 8 else list.size
        val outerCount = list.size - innerCount

        for (i in list.indices) {
            val onOuter = i >= innerCount
            val ringCount = if (onOuter) outerCount else innerCount
            val ringIndex = if (onOuter) i - innerCount else i
            val r = if (onOuter) outerR else innerR
            if (ringCount <= 0) continue
            val angle = 2.0 * Math.PI * ringIndex / ringCount -
                Math.PI / 2.0
            val nx = (cx + r * cos(angle)).toFloat()
            val ny = (cy + r * sin(angle)).toFloat()
            val who = list[i]
            canvas.drawLine(cx, cy, nx, ny, linePaint)
            nodePaint.color = nodeColor(who)
            canvas.drawCircle(nx, ny, nodeR, nodePaint)
            if (who == myName) {
                canvas.drawCircle(nx, ny, nodeR + dp(4f), ringPaint)
            }
            textPaint.textSize = dp(14f)
            canvas.drawText(Ghost.display(who), nx, ny + dp(5f),
                textPaint)
            var labelY = ny + nodeR + dp(16f)
            if (who == myName) {
                labelPaint.textSize = dp(11f)
                canvas.drawText("you", nx, labelY, labelPaint)
                labelY += dp(14f)
            }
            // Backup city, coarse only. Any member node with a
            // city is a backup by construction: the server only
            // accepts CITY from the host and backups.
            cities[who]?.let { city ->
                labelPaint.textSize = dp(11f)
                canvas.drawText("BACKUP • $city", nx, labelY,
                    labelPaint)
            }
        }
    }
}
