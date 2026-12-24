package app.tally.core.backup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 恢复不成功时给用户看的中文提示：每种原因一句大白话。 */
class BackupMessagesTest {
    @Test
    fun `each decode failure has its own message`() {
        assertEquals("文件已损坏，没法恢复", BackupMessages.decode(BackupDecodeResult.Corrupt))
        assertEquals("这不是 Tally 备份文件", BackupMessages.decode(BackupDecodeResult.NotTallyBackup))
        assertEquals("这个备份来自更新版本的 Tally，请先升级", BackupMessages.decode(BackupDecodeResult.NewerVersion(2)))
        assertEquals("不支持这个备份格式（版本 0）", BackupMessages.decode(BackupDecodeResult.UnsupportedVersion(0)))
        assertNull(BackupMessages.decode(BackupDecodeResult.Ok(BackupSamples.golden)))
    }

    @Test
    fun `an inconsistent backup reads as damaged and says nothing was changed`() {
        val issues = listOf(
            BackupIssue.DanglingCategory(1), BackupIssue.DanglingTag(2), BackupIssue.DanglingEntry(3),
            BackupIssue.DuplicateId(RowKind.ENTRY, 4), BackupIssue.InvalidAmount(5), BackupIssue.InconsistentAmount(6),
            BackupIssue.DuplicateTagName("x"), BackupIssue.DuplicateEntryTag(1, 2),
        )
        for (i in issues) {
            val m = BackupMessages.invalid(i)
            assertTrue(m, m.contains("文件已损坏"))
            assertTrue(m, m.contains("现有数据没有改动"))
        }
    }
}
