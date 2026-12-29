package com.finvault.mobile.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CreditCard
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.finvault.mobile.data.AllocationItem
import com.finvault.mobile.data.AssetType
import com.finvault.mobile.data.CreditCardCycle
import com.finvault.mobile.data.MonthlyPoint
import com.finvault.mobile.data.formatCompactINR
import com.finvault.mobile.data.formatINR
import com.finvault.mobile.data.humanizeCode
import com.finvault.mobile.ui.theme.Amber500
import com.finvault.mobile.ui.theme.Emerald500
import com.finvault.mobile.ui.theme.Rose500

@Composable
fun AllocationDonutChart(
    items: List<AllocationItem>,
    modifier: Modifier = Modifier,
) {
    val total = items.sumOf { it.currentValue }.coerceAtLeast(1.0)
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        Box(
            modifier = Modifier.size(148.dp),
            contentAlignment = Alignment.Center,
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val stroke = 24.dp.toPx()
                val inset = stroke / 2f
                var startAngle = -90f
                items.forEach { item ->
                    val sweep = ((item.currentValue / total) * 360.0).toFloat()
                    val colorLong = AssetType.entries.find { it.name == item.assetType }?.colorHex ?: 0xFF64748B
                    drawArc(
                        color = Color(colorLong),
                        startAngle = startAngle,
                        sweepAngle = (sweep - 2f).coerceAtLeast(1f),
                        useCenter = false,
                        topLeft = Offset(inset, inset),
                        size = Size(size.width - stroke, size.height - stroke),
                        style = Stroke(width = stroke, cap = StrokeCap.Butt),
                    )
                    startAngle += sweep
                }
            }
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    "Total",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    formatCompactINR(total),
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                )
            }
        }
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items.forEach { item ->
                val colorLong = AssetType.entries.find { it.name == item.assetType }?.colorHex ?: 0xFF64748B
                val pct = (item.currentValue / total) * 100.0
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            modifier = Modifier
                                .size(10.dp)
                                .clip(CircleShape)
                                .background(Color(colorLong))
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(item.assetType, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Medium)
                    }
                    Text(
                        "${"%.0f".format(pct)}%",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
fun HoldingsBarChart(
    items: List<Pair<String, Double>>,
    modifier: Modifier = Modifier,
) {
    val maxVal = (items.maxOfOrNull { it.second } ?: 1.0).coerceAtLeast(1.0)
    Column(modifier = modifier.fillMaxWidth()) {
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(140.dp)
        ) {
            val count = items.size.coerceAtLeast(1)
            val gap = 16.dp.toPx()
            val barWidth = ((size.width - gap * (count + 1)) / count).coerceAtLeast(12f)
            items.forEachIndexed { idx, (_, value) ->
                val frac = (value / maxVal).toFloat().coerceIn(0f, 1f)
                val barHeight = (size.height - 8.dp.toPx()) * frac
                val x = gap + idx * (barWidth + gap)
                val y = size.height - barHeight
                drawRoundRect(
                    color = Color(0xFF10B981),
                    topLeft = Offset(x, y),
                    size = Size(barWidth, barHeight.coerceAtLeast(4f)),
                    cornerRadius = androidx.compose.ui.geometry.CornerRadius(10f, 10f),
                )
            }
        }
        Spacer(Modifier.height(6.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceEvenly,
        ) {
            items.forEach { (label, _) ->
                Text(
                    label,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
fun MonthlyCashflowLineChart(
    points: List<MonthlyPoint>,
    modifier: Modifier = Modifier,
) {
    if (points.isEmpty()) {
        Box(modifier = modifier.fillMaxWidth().height(150.dp), contentAlignment = Alignment.Center) {
            Text(
                "No cashflow data yet.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        return
    }
    val visible = if (points.size > 12) points.takeLast(12) else points
    val maxVal = visible.maxOf { maxOf(it.income, it.spend) }.coerceAtLeast(1.0)
    val labelIndices = remember(visible.size) {
        when {
            visible.size <= 4 -> visible.indices.toList()
            else -> listOf(
                0,
                visible.lastIndex / 3,
                (visible.lastIndex * 2) / 3,
                visible.lastIndex,
            ).distinct()
        }
    }
    Column(modifier = modifier.fillMaxWidth()) {
        if (points.size > 12) {
            Text(
                "Showing last 12 months of ${points.size}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(4.dp))
        }
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(150.dp)
                .padding(horizontal = 8.dp, vertical = 8.dp)
        ) {
            val stepX = if (visible.size <= 1) 0f else size.width / (visible.size - 1)
            val incomePath = Path()
            val spendPath = Path()

            for (i in 0..3) {
                val y = size.height * (i / 3f)
                drawLine(
                    color = Color(0x3364748B),
                    start = Offset(0f, y),
                    end = Offset(size.width, y),
                    strokeWidth = 1.dp.toPx(),
                )
            }

            visible.forEachIndexed { idx, pt ->
                val x = if (visible.size == 1) size.width / 2f else idx * stepX
                val yInc = size.height - ((pt.income / maxVal).toFloat() * size.height)
                val ySpd = size.height - ((pt.spend / maxVal).toFloat() * size.height)
                if (idx == 0) {
                    incomePath.moveTo(x, yInc)
                    spendPath.moveTo(x, ySpd)
                } else {
                    incomePath.lineTo(x, yInc)
                    spendPath.lineTo(x, ySpd)
                }
                drawCircle(Emerald500, radius = 3.5.dp.toPx(), center = Offset(x, yInc))
                drawCircle(Rose500, radius = 3.5.dp.toPx(), center = Offset(x, ySpd))
            }
            if (visible.size > 1) {
                drawPath(incomePath, Emerald500, style = Stroke(width = 2.5.dp.toPx(), cap = StrokeCap.Round))
                drawPath(spendPath, Rose500, style = Stroke(width = 2.5.dp.toPx(), cap = StrokeCap.Round))
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            labelIndices.forEach { idx ->
                Text(
                    visible[idx].month,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    softWrap = false,
                )
            }
        }
        Spacer(Modifier.height(6.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            LegendDot(Emerald500, "Income / Credits")
            LegendDot(Rose500, "Spend / Debits")
        }
    }
}

@Composable
private fun LegendDot(color: Color, label: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(modifier = Modifier.size(8.dp).clip(CircleShape).background(color))
        Spacer(Modifier.width(6.dp))
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
fun CreditCardTile(cycle: CreditCardCycle) {
    val gradient = when {
        cycle.bankName.contains("HSBC", true) -> listOf(Color(0xFF18181B), Color(0xFF7F1D1D))
        cycle.bankName.contains("HDFC", true) -> listOf(Color(0xFF0F172A), Color(0xFF1E3A8A), Color(0xFF881337))
        cycle.bankName.contains("ICICI", true) -> listOf(Color(0xFF78350F), Color(0xFF0F172A))
        cycle.bankName.contains("SBI", true) -> listOf(Color(0xFF082F49), Color(0xFF1E3A8A))
        else -> listOf(Color(0xFF1E293B), Color(0xFF020617))
    }
    val util = cycle.utilizationPct.coerceIn(0.0, 100.0)
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(Brush.linearGradient(gradient))
            .padding(18.dp)
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column {
                    Text(
                        humanizeCode(cycle.bankName).uppercase(),
                        color = Color.White.copy(alpha = 0.7f),
                        fontSize = 10.sp,
                        letterSpacing = 1.5.sp,
                    )
                    Text(
                        cycle.cardName,
                        color = Color.White,
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    )
                }
                androidx.compose.material3.Icon(
                    Icons.Default.CreditCard,
                    contentDescription = null,
                    tint = Color.White.copy(alpha = 0.7f),
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Bottom,
            ) {
                Column {
                    Text("Statement Due", color = Color.White.copy(alpha = 0.65f), fontSize = 11.sp)
                    Text(
                        formatINR(cycle.statementDue),
                        color = Color.White,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold,
                        fontSize = 18.sp,
                    )
                }
                Column(horizontalAlignment = Alignment.End) {
                    Text(
                        "Limit ${formatCompactINR(cycle.creditLimit)}",
                        color = Color.White.copy(alpha = 0.75f),
                        fontSize = 11.sp,
                    )
                    Text(
                        "${"%.1f".format(util)}% used",
                        color = if (util > 30.0) Amber500 else Emerald500,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 12.sp,
                    )
                }
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(6.dp)
                    .clip(RoundedCornerShape(99.dp))
                    .background(Color.White.copy(alpha = 0.16f))
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth((util / 100.0).toFloat().coerceAtLeast(0.03f))
                        .height(6.dp)
                        .clip(RoundedCornerShape(99.dp))
                        .background(if (util > 30.0) Amber500 else Emerald500)
                )
            }
        }
    }
}
