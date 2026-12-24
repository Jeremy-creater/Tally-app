package app.tally.data

import app.tally.core.entry.CategoryRef
import app.tally.data.entity.CategoryEntity

/** 数据库里的分类 → 纯逻辑用的分类信息。 */
fun CategoryEntity.toRef(): CategoryRef = CategoryRef(id = id, parentId = parentId, type = type, hidden = hidden)
