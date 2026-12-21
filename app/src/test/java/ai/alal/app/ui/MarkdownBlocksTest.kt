package ai.alal.app.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class MarkdownBlocksTest {
    @Test fun emptyTextHasNoBlocks() = assertEquals(emptyList<String>(), MarkdownBlocks.split(""))

    @Test fun paragraphsSplitOnBlankLines() =
        assertEquals(listOf("One\ntwo", "Three"), MarkdownBlocks.split("One\ntwo\n\n\nThree\n"))

    @Test fun codeFenceWithBlankLinesStaysWhole() {
        val md = "Intro\n\n```kotlin\nval a = 1\n\nval b = 2\n```\n\nOutro"
        assertEquals(listOf("Intro", "```kotlin\nval a = 1\n\nval b = 2\n```", "Outro"), MarkdownBlocks.split(md))
    }

    @Test fun unclosedFenceWhileStreamingKeepsTheRest() {
        val md = "Text\n\n```\nline\n\nmore"
        assertEquals(listOf("Text", "```\nline\n\nmore"), MarkdownBlocks.split(md))
    }

    @Test fun tildeFenceIsNotClosedByBackticks() {
        val md = "~~~\na\n```\n\nb\n~~~\n\nend"
        assertEquals(listOf("~~~\na\n```\n\nb\n~~~", "end"), MarkdownBlocks.split(md))
    }

    @Test fun indentedContinuationStaysWithItsListItem() {
        val md = "- item\n\n  more of the item\n\nNext"
        assertEquals(listOf("- item\n\n  more of the item", "Next"), MarkdownBlocks.split(md))
    }

    @Test fun earlierBlocksAreStableAsTextGrows() {
        val a = MarkdownBlocks.split("First para.\n\nSecond pa")
        val b = MarkdownBlocks.split("First para.\n\nSecond para grows.\n\nThird")
        assertEquals(a[0], b[0])
        assertEquals(3, b.size)
    }

    @Test fun joinedBlocksKeepAllText() {
        val md = "# Title\n\nPara one.\n\n1. a\n2. b\n\n| x | y |\n|---|---|\n| 1 | 2 |"
        assertEquals(md.replace("\n\n", "\n"), MarkdownBlocks.split(md).joinToString("\n"))
    }
}
