package app.tally.core.tag

/** 标签改名的结果：整理后的新名字；和现在的名字一样（不用改）；全是空白；和别的标签重名。 */
sealed interface TagRenameResult {
    data class Ok(val name: String) : TagRenameResult
    data object Unchanged : TagRenameResult
    data object Blank : TagRenameResult
    data object Duplicate : TagRenameResult
}

object TagRules {
    /** 把标签 [current] 改成 [newRaw]：先按 [TagName.normalize] 整理，再和 [existing] 里的其他标签比。 */
    fun validateRename(current: String, newRaw: String, existing: Collection<String>): TagRenameResult {
        val name = when (val n = TagName.normalize(newRaw)) {
            is TagNameResult.Ok -> n.name
            TagNameResult.Blank -> return TagRenameResult.Blank
        }
        return when {
            name == current -> TagRenameResult.Unchanged
            name in existing -> TagRenameResult.Duplicate
            else -> TagRenameResult.Ok(name)
        }
    }
}
