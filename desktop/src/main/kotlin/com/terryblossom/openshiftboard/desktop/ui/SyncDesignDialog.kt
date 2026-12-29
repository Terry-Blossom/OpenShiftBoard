package com.terryblossom.openshiftboard.desktop.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

@Composable
fun SyncDesignDialog(onDismiss: () -> Unit) {
    val document = remember {
        runCatching {
            object {}.javaClass.getResourceAsStream("/shiftboard-sync.md")
                ?.bufferedReader(Charsets.UTF_8)
                ?.use { it.readText() }
                ?: error("shiftboard-sync.md が見つかりません")
        }.getOrElse { error ->
            "同期設計ドキュメントを読み込めませんでした。\n${error.message ?: ""}"
        }
    }
    val blocks = remember(document) { parseMarkdownBlocks(document) }

    ModalOverlay(
        title = "同期設計",
        onDismiss = onDismiss,
        maxWidth = 820.dp,
        maxHeight = 800.dp,
    ) {
        Text(
            text = "docs/shiftboard-sync.md",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.primary,
            fontWeight = FontWeight.Bold,
        )
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                blocks.forEach { block -> MarkdownBlock(block) }
            }
        }
    }
}

private sealed interface MdBlock {
    data class Heading(val level: Int, val text: String) : MdBlock
    data class Paragraph(val text: String) : MdBlock
    data class Bullet(val text: String) : MdBlock
    data class Code(val text: String) : MdBlock
}

private fun parseMarkdownBlocks(markdown: String): List<MdBlock> {
    val blocks = mutableListOf<MdBlock>()
    val code = StringBuilder()
    var inCode = false
    for (raw in markdown.lines()) {
        val line = raw.trimEnd()
        if (line.trim().startsWith("```")) {
            if (inCode) {
                blocks.add(MdBlock.Code(code.toString().trimEnd()))
                code.setLength(0)
                inCode = false
            } else {
                inCode = true
            }
            continue
        }
        if (inCode) {
            if (code.isNotEmpty()) code.append('\n')
            code.append(line)
            continue
        }
        when {
            line.startsWith("### ") -> blocks.add(MdBlock.Heading(3, line.removePrefix("### ").trim()))
            line.startsWith("## ") -> blocks.add(MdBlock.Heading(2, line.removePrefix("## ").trim()))
            line.startsWith("# ") -> blocks.add(MdBlock.Heading(1, line.removePrefix("# ").trim()))
            line.startsWith("- ") || line.startsWith("* ") -> blocks.add(MdBlock.Bullet(line.drop(2).trim()))
            line.isBlank() -> Unit
            else -> blocks.add(MdBlock.Paragraph(line.trim()))
        }
    }
    if (inCode && code.isNotEmpty()) {
        blocks.add(MdBlock.Code(code.toString().trimEnd()))
    }
    return blocks
}

@Composable
private fun MarkdownBlock(block: MdBlock) {
    when (block) {
        is MdBlock.Heading -> {
            val style = when (block.level) {
                1 -> MaterialTheme.typography.headlineSmall
                2 -> MaterialTheme.typography.titleLarge
                else -> MaterialTheme.typography.titleMedium
            }
            Text(
                text = block.text,
                style = style,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(top = if (block.level <= 2) 8.dp else 4.dp),
            )
        }

        is MdBlock.Paragraph -> {
            Text(
                text = block.text.replace("**", ""),
                style = MaterialTheme.typography.bodyMedium,
            )
        }

        is MdBlock.Bullet -> {
            Row {
                Text("・", style = MaterialTheme.typography.bodyMedium)
                Spacer(Modifier.width(4.dp))
                Text(
                    text = block.text.replace("**", ""),
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }

        is MdBlock.Code -> {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
            ) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant,
                ) {
                    Text(
                        text = block.text,
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                        modifier = Modifier.padding(10.dp),
                    )
                }
            }
        }
    }
}
