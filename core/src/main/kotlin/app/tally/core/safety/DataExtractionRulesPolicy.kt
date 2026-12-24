package app.tally.core.safety

/** 规则文件无法解析：一律当作不合格。 */
class RulesParseException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** 某个场景（云备份或换机迁移）没有整体排除某个数据区。 */
data class MissingExclusion(val section: String, val domain: String) {
    val message: String get() = "data_extraction_rules 的 <$section> 没有整体排除数据区 $domain"
}

/**
 * 检查 data_extraction_rules.xml：云备份和换机迁移都必须整体排除全部五个数据区。
 * “整体排除”= `<exclude domain="X"/>` 不写 path，或 path="."；只排除某个文件不算。
 */
object DataExtractionRulesPolicy {
    val SECTIONS = listOf("cloud-backup", "device-transfer")
    val DOMAINS = listOf("root", "file", "database", "sharedpref", "external")

    fun check(rulesXml: String): List<MissingExclusion> {
        val root = try {
            SafeXml.parse(rulesXml).documentElement
        } catch (e: Exception) {
            throw RulesParseException("规则文件无法解析：${e.message}", e)
        }
        if (root.localName != "data-extraction-rules") {
            throw RulesParseException("根元素不是 <data-extraction-rules>，而是 <${root.localName}>")
        }
        val sections = SafeXml.childElements(root)
        return SECTIONS.flatMap { section ->
            val excluded = sections.asSequence()
                .filter { it.localName == section }
                .flatMap { SafeXml.childElements(it).asSequence() }
                .filter { it.localName == "exclude" && (!it.hasAttribute("path") || it.getAttribute("path") == ".") }
                .map { it.getAttribute("domain") }
                .toSet()
            DOMAINS.filterNot { it in excluded }.map { MissingExclusion(section, it) }
        }
    }
}
