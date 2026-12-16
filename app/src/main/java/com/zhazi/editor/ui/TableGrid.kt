package com.zhazi.editor.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.zhazi.editor.docx.RprOps
import com.zhazi.editor.docx.RunRef
import com.zhazi.editor.docx.TableCell
import com.zhazi.editor.docx.TableRef
import com.zhazi.editor.docx.VMerge

/**
 * 表格只读渲染：单元格文字沿用该 run 的颜色/字号/加粗等显式格式，
 * 但整张表不可选中、不可编辑——保存时不会写入表格内的任何字节。
 *
 * 已知取舍（v1）：
 * - 纵向合并只做"续接格留空"，不做真实跨行高度
 * - 不复刻边框样式/单元格内边距/行高，统一细灰线
 * - 超过 [MAX_ROWS] 行只渲染前若干行，避免大表拖垮列表
 */
private val TableLine = Color(0xFF333333)
private val TableCellBg = Color(0xFF232323)
private val TableFg = Color(0xFFC8C8C8)
private val TableFgOnHighlight = Color(0xFF111111)

private const val MAX_ROWS = 200
private const val BASE_SIZE_SP = 14f

@Composable
fun TableGrid(table: TableRef, modifier: Modifier = Modifier) {
    if (table.isEmpty) {
        Text(
            "［空表格］",
            color = ProtectedFg,
            fontSize = 13.sp,
            modifier = modifier.padding(4.dp),
        )
        return
    }
    val colCount = table.colCount
    val weights = remember(table) { table.rowWeights(colCount) }

    BoxWithConstraints(modifier.fillMaxWidth()) {
        // 每列保底 64dp，列多时横向滚动而不是把字压成一列一个字
        val inner = maxOf(maxWidth, 64.dp * colCount)
        Box(Modifier.horizontalScroll(rememberScrollState())) {
            Column(
                Modifier
                    .width(inner)
                    .background(TableLine)
                    .padding(start = 1.dp, top = 1.dp)
            ) {
                val shown = minOf(table.rowCount, MAX_ROWS)
                for (r in 0 until shown) {
                    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
                        table.rows[r].forEachIndexed { ci, cell ->
                            Box(
                                Modifier
                                    .weight(weights[r][ci])
                                    .fillMaxHeight()
                                    .padding(end = 1.dp, bottom = 1.dp)
                                    .background(TableCellBg)
                                    .padding(horizontal = 8.dp, vertical = 6.dp)
                                    .heightIn(min = 16.dp)
                            ) {
                                // 纵向合并的续接格留空，内容只在起始格显示一次
                                if (cell.vMerge != VMerge.CONTINUE) TableCellContent(cell)
                            }
                        }
                    }
                }
                if (table.rowCount > shown) {
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .padding(end = 1.dp, bottom = 1.dp)
                            .background(TableCellBg)
                            .padding(horizontal = 8.dp, vertical = 8.dp)
                    ) {
                        Text(
                            "表格共 ${table.rowCount} 行，仅显示前 $shown 行",
                            color = ProtectedFg,
                            fontSize = 12.sp,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun TableCellContent(cell: TableCell) {
    if (cell.text.isEmpty()) return
    val annotated = remember(cell) { cell.annotated() }
    Text(annotated, color = TableFg, fontSize = BASE_SIZE_SP.sp, lineHeight = 21.sp)
}

// ---- 单元格文本 ----

private fun TableCell.annotated(): AnnotatedString = buildAnnotatedString {
    blocks.forEachIndexed { i, block ->
        if (i > 0) append("\n")
        for (run in block.runs) {
            withStyle(run.spanStyle()) {
                append(run.text.replace("\t", "⇥").replace("\n", "↵"))
            }
        }
    }
}

private fun RunRef.spanStyle(): SpanStyle {
    val fmt = rprXml?.let { RprOps.readFmt(RprOps.parseChildren(it)) } ?: return SpanStyle()
    val highlight = highlightBg(fmt.highlight)
    val deco = listOfNotNull(
        if (fmt.underline == true) TextDecoration.Underline else null,
        if (fmt.strike == true) TextDecoration.LineThrough else null,
    )
    val base = safeColor(fmt.colorHex)
        ?: if (highlight != Color.Unspecified) TableFgOnHighlight else TableFg
    val effBg = if (highlight != Color.Unspecified) highlight else TableCellBg
    return SpanStyle(
        color = ensureContrast(effBg, base),
        fontSize = (fmt.sizeHp?.let { (it / 2f).coerceIn(9f, 26f) } ?: BASE_SIZE_SP).sp,
        fontWeight = if (fmt.bold == true) FontWeight.Bold else FontWeight.Normal,
        fontStyle = if (fmt.italic == true) FontStyle.Italic else FontStyle.Normal,
        textDecoration = if (deco.isEmpty()) null else TextDecoration.combine(deco),
        background = highlight,
    )
}

private fun highlightBg(name: String?): Color {
    if (name == null || name == "none") return Color.Unspecified
    val v = HIGHLIGHT_HEX[name.lowercase()] ?: return Color.Unspecified
    return Color(0xFF000000L or v)
}

// ---- 列宽 ----

/** 每行的单元格权重：跨列单元格取所跨列宽之和 */
private fun TableRef.rowWeights(colCount: Int): List<List<Float>> {
    val widths = columnFractions(colCount)
    return rows.map { row ->
        var start = 0
        row.map { cell ->
            val span = cell.gridSpan.coerceIn(1, maxOf(1, colCount - start))
            var w = 0f
            for (k in start until minOf(start + span, colCount)) w += widths[k]
            start += span
            if (w > 0f) w else 1f / colCount
        }
    }
}

/** 归一化到"平均 1"的相对宽度；缺失或异常时等宽 */
private fun TableRef.columnFractions(colCount: Int): FloatArray {
    val raw = colWidthsTwips
        ?.takeIf { it.size >= colCount }
        ?.subList(0, colCount)
        ?.map { it.toFloat().coerceAtLeast(1f) }
    if (raw == null) return FloatArray(colCount) { 1f }
    val sum = raw.sum()
    if (sum <= 0f) return FloatArray(colCount) { 1f }
    return FloatArray(colCount) { (raw[it] / sum * colCount).coerceAtLeast(0.01f) }
}
