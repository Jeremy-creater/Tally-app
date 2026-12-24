package app.tally.core.ocr

/**
 * CTC 解码。识别模型每个时间步给出一个类别：0 是空白符，1..N 是字典里的第几个字，N+1 是空格。
 * 连续相同的类别算一个字；中间隔着空白符的相同字才算两个。
 */
class CtcDecoder(private val dictionary: List<String>) {
    /** 哪些时间步产出了字。 */
    fun keptSteps(indices: IntArray): List<Int> =
        indices.indices.filter { indices[it] != 0 && (it == 0 || indices[it] != indices[it - 1]) }

    fun decode(indices: IntArray): String = buildString {
        for (step in keptSteps(indices)) append(dictionary.getOrElse(indices[step] - 1) { " " })
    }
}
