package com.tvguardian.app.model

import org.json.JSONArray
import org.json.JSONObject

enum class QuizType(val code: String, val label: String) {
    TF("tf", "是非題"),
    MC("mc", "選擇題");

    companion object {
        fun fromCode(code: String?): QuizType = when (code?.trim()?.lowercase()) {
            "tf", "是非", "是非題", "truefalse", "bool", "ox" -> TF
            else -> MC
        }
    }
}

data class QuizQuestion(
    val type: QuizType,
    val question: String,
    val options: List<String>, // For TF: ["正確（○）", "錯誤（✕）"]; For MC: 2..4 options
    val answerIndex: Int,      // 0-based index into options
    val explanation: String = ""
) {
    fun correctAnswerLabel(): String {
        val opt = options.getOrNull(answerIndex) ?: ""
        return if (type == QuizType.TF) {
            if (answerIndex == 0) "○ 正確" else "✕ 錯誤"
        } else {
            val letter = ('A' + answerIndex)
            "$letter. $opt"
        }
    }

    fun toJson(): JSONObject = JSONObject().apply {
        put("type", type.code)
        put("q", question)
        put("options", JSONArray().apply { options.forEach { put(it) } })
        put("ansIndex", answerIndex)
        if (explanation.isNotBlank()) put("exp", explanation)
    }

    companion object {
        val TF_OPTIONS = listOf("正確（○）", "錯誤（✕）")

        fun fromJson(obj: JSONObject): QuizQuestion? {
            val q = obj.optString("q", obj.optString("question", "")).trim()
            if (q.isEmpty()) return null

            val typeRaw = obj.optString("type", "")
            val optArr = obj.optJSONArray("options")
            val isTf = typeRaw.lowercase() in listOf("tf", "是非", "是非題", "ox", "bool") ||
                (optArr == null && typeRaw.isBlank())

            return if (isTf) {
                val idx = if (obj.has("ansIndex")) {
                    val v = obj.optInt("ansIndex", -1)
                    if (v == 0 || v == 1) v else return null
                } else {
                    val ansRaw = obj.opt("a") ?: obj.opt("answer") ?: obj.opt("ans")
                    parseTfAnswer(ansRaw?.toString() ?: "") ?: return null
                }
                QuizQuestion(
                    type = QuizType.TF,
                    question = q,
                    options = TF_OPTIONS,
                    answerIndex = idx,
                    explanation = obj.optString("exp", obj.optString("explanation", "")).trim()
                )
            } else {
                val opts = mutableListOf<String>()
                if (optArr != null) {
                    for (i in 0 until optArr.length()) {
                        val s = optArr.optString(i, "").trim()
                        if (s.isNotEmpty()) opts.add(s)
                    }
                }
                if (opts.size < 2) return null
                val trimmedOpts = opts.take(4)
                val idx = if (obj.has("ansIndex")) {
                    val v = obj.optInt("ansIndex", -1)
                    if (v in trimmedOpts.indices) v else return null
                } else {
                    val ansRaw = obj.opt("a") ?: obj.opt("answer") ?: obj.opt("ans")
                    parseMcAnswer(ansRaw?.toString() ?: "", trimmedOpts.size) ?: return null
                }
                QuizQuestion(
                    type = QuizType.MC,
                    question = q,
                    options = trimmedOpts,
                    answerIndex = idx,
                    explanation = obj.optString("exp", obj.optString("explanation", "")).trim()
                )
            }
        }

        fun parseTfAnswer(raw: String): Int? {
            val s = raw.trim().lowercase()
            return when (s) {
                "o", "○", "⭕", "對", "是", "正確", "t", "true", "yes", "y", "0", "1" -> {
                    // Note: in JSON ans=0 is True, ans=1 is False; for text "O"/"X" handle explicitly
                    if (s == "1") 1 else 0
                }
                "x", "✕", "✖", "❌", "錯", "非", "錯誤", "f", "false", "no", "n" -> 1
                else -> null
            }
        }

        fun parseMcAnswer(raw: String, optionCount: Int): Int? {
            val s = raw.trim().uppercase()
            if (s.isEmpty()) return null
            if (s.length == 1 && s[0] in 'A'..'D') {
                val idx = s[0] - 'A'
                return if (idx in 0 until optionCount) idx else null
            }
            val num = s.toIntOrNull()
            if (num != null) {
                // Support both 1-based (1..4) in text/CSV and 0-based (0..3) in JSON
                if (num in 1..optionCount) return num - 1
                if (num == 0) return 0
            }
            return null
        }
    }
}

object QuizBankParser {

    data class ParseResult(
        val questions: List<QuizQuestion>,
        val skippedLines: Int
    )

    fun parse(rawInput: String): ParseResult {
        val trimmed = rawInput.trim().removePrefix("\uFEFF")
        if (trimmed.isEmpty()) return ParseResult(emptyList(), 0)

        // 1. Try JSON array or object with "questions" array
        if (trimmed.startsWith("[") || trimmed.startsWith("{")) {
            val jsonParsed = tryParseJson(trimmed)
            if (jsonParsed != null) return jsonParsed
        }

        // 2. Line-by-line parser supporting pipe (|), tab (\t), or CSV (,)
        val results = mutableListOf<QuizQuestion>()
        var skipped = 0
        val lines = trimmed.lines()

        for (rawLine in lines) {
            val line = rawLine.trim()
            if (line.isEmpty() || line.startsWith("#") || line.startsWith("//")) continue

            // Skip header row
            val lower = line.lowercase()
            if (lower.startsWith("類型") || lower.startsWith("type,") || lower.startsWith("type|") || lower.startsWith("題型")) {
                continue
            }

            val cols = splitColumns(line)
            val parsed = parseColumns(cols)
            if (parsed != null) {
                results.add(parsed)
            } else {
                skipped++
            }
        }
        return ParseResult(results, skipped)
    }

    private fun tryParseJson(text: String): ParseResult? {
        return try {
            val arr = if (text.startsWith("[")) {
                JSONArray(text)
            } else {
                val obj = JSONObject(text)
                obj.optJSONArray("questions") ?: return null
            }
            val list = mutableListOf<QuizQuestion>()
            var skipped = 0
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i)
                val q = if (item != null) QuizQuestion.fromJson(item) else null
                if (q != null) list.add(q) else skipped++
            }
            ParseResult(list, skipped)
        } catch (_: Exception) {
            null
        }
    }

    private fun splitColumns(line: String): List<String> {
        if (line.contains("|") || line.contains("｜")) {
            return line.replace("｜", "|").split("|").map { it.trim() }
        }
        if (line.contains("\t")) {
            return line.split("\t").map { it.trim() }
        }
        // RFC-style CSV split supporting quoted commas
        val out = mutableListOf<String>()
        val sb = StringBuilder()
        var inQuotes = false
        var i = 0
        while (i < line.length) {
            val ch = line[i]
            when {
                ch == '"' -> {
                    if (inQuotes && i + 1 < line.length && line[i + 1] == '"') {
                        sb.append('"')
                        i++
                    } else {
                        inQuotes = !inQuotes
                    }
                }
                (ch == ',' || ch == '，') && !inQuotes -> {
                    out.add(sb.toString().trim())
                    sb.clear()
                }
                else -> sb.append(ch)
            }
            i++
        }
        out.add(sb.toString().trim())
        return out
    }

    private fun parseColumns(cols: List<String>): QuizQuestion? {
        if (cols.size < 2) return null
        val first = cols[0].trim().lowercase()

        // Shorthand TF: "O | 題目" or "X | 題目"
        if (first in listOf("o", "○", "⭕", "對", "x", "✕", "❌", "錯") && cols.size >= 2) {
            val ansIdx = parseTextTf(first) ?: return null
            val q = cols[1].trim()
            if (q.isEmpty()) return null
            val exp = cols.getOrNull(2)?.trim() ?: ""
            return QuizQuestion(QuizType.TF, q, QuizQuestion.TF_OPTIONS, ansIdx, exp)
        }

        // Explicit TF: "是非 | 題目 | O" or CSV "是非,題目,,,,,O"
        if (first in listOf("是非", "是非題", "tf", "ox", "判斷", "判斷題")) {
            val q = cols.getOrNull(1)?.trim() ?: return null
            if (q.isEmpty()) return null
            val rest = cols.drop(2).filter { it.isNotBlank() }
            if (rest.isEmpty()) return null
            val ansIdx = parseTextTf(rest[0]) ?: return null
            val exp = rest.getOrNull(1) ?: ""
            return QuizQuestion(QuizType.TF, q, QuizQuestion.TF_OPTIONS, ansIdx, exp)
        }

        // Explicit MC: "選擇 | 題目 | 選項A | 選項B | 選項C | 選項D | B" (supports 2..4 options + optional explanation)
        if (first in listOf("選擇", "選擇題", "mc", "單選", "單選題")) {
            val q = cols.getOrNull(1)?.trim() ?: return null
            if (q.isEmpty()) return null
            val tail = cols.drop(2).filter { it.isNotBlank() }
            if (tail.size < 3) return null // at least 2 options + 1 answer

            // Check if last col is answer or second-to-last col is answer (with explanation at end)
            val ansAtLast = parseTextMc(tail.last(), (tail.size - 1).coerceAtMost(4))
            if (ansAtLast != null && tail.size - 1 in 2..4) {
                return QuizQuestion(QuizType.MC, q, tail.dropLast(1), ansAtLast)
            }
            if (tail.size >= 4) {
                val ansBeforeExp = parseTextMc(tail[tail.size - 2], (tail.size - 2).coerceAtMost(4))
                if (ansBeforeExp != null && tail.size - 2 in 2..4) {
                    return QuizQuestion(
                        QuizType.MC,
                        q,
                        tail.dropLast(2),
                        ansBeforeExp,
                        tail.last()
                    )
                }
            }
            return null
        }

        // Implicit TF (2 cols): "題目 | O"
        if (cols.size == 2) {
            val ansIdx = parseTextTf(cols[1]) ?: return null
            if (cols[0].isBlank()) return null
            return QuizQuestion(QuizType.TF, cols[0], QuizQuestion.TF_OPTIONS, ansIdx)
        }

        // Implicit MC (4..6 cols without leading "選擇"): "題目 | A | B | C | D | B"
        if (cols.size in 4..6) {
            val q = cols[0].trim()
            val opts = cols.subList(1, cols.size - 1).filter { it.isNotBlank() }
            val ansIdx = parseTextMc(cols.last(), opts.size) ?: return null
            if (q.isNotEmpty() && opts.size in 2..4) {
                return QuizQuestion(QuizType.MC, q, opts, ansIdx)
            }
        }

        return null
    }

    private fun parseTextTf(raw: String): Int? = when (raw.trim().lowercase()) {
        "o", "○", "⭕", "對", "是", "正確", "t", "true", "yes", "y" -> 0
        "x", "✕", "✖", "❌", "錯", "非", "錯誤", "f", "false", "no", "n" -> 1
        else -> null
    }

    private fun parseTextMc(raw: String, optionCount: Int): Int? {
        val s = raw.trim().uppercase()
        if (s.length == 1 && s[0] in 'A'..'D') {
            val idx = s[0] - 'A'
            return if (idx in 0 until optionCount) idx else null
        }
        val num = s.toIntOrNull()
        if (num != null && num in 1..optionCount) {
            return num - 1
        }
        return null
    }
}

object StarterQuizBank {
    fun createDefaultQuestions(): List<QuizQuestion> = listOf(
        QuizQuestion(QuizType.TF, "太陽每天都是從東邊升起、西邊落下。", QuizQuestion.TF_OPTIONS, 0),
        QuizQuestion(QuizType.TF, "鯨魚生活在海裡，所以牠屬於魚類。", QuizQuestion.TF_OPTIONS, 1, "鯨魚是用肺呼吸的哺乳類動物喔！"),
        QuizQuestion(QuizType.TF, "植物行光合作用時會吸收二氧化碳並釋放氧氣。", QuizQuestion.TF_OPTIONS, 0),
        QuizQuestion(QuizType.TF, "一年之中每個月都有 30 天或 31 天。", QuizQuestion.TF_OPTIONS, 1, "二月只有 28 天或 29 天！"),
        QuizQuestion(QuizType.TF, "水的沸點在一般大氣壓下是攝氏 100 度。", QuizQuestion.TF_OPTIONS, 0),
        QuizQuestion(QuizType.TF, "三角形三個內角加起來等於 180 度。", QuizQuestion.TF_OPTIONS, 0),
        QuizQuestion(QuizType.TF, "磁鐵的相同磁極（例如 N 極和 N 極）會互相吸引。", QuizQuestion.TF_OPTIONS, 1, "同極相斥、異極相吸！"),
        QuizQuestion(QuizType.TF, "聲音可以在完全真空的外太空中自由傳播。", QuizQuestion.TF_OPTIONS, 1, "聲音需要介質（如空氣）才能傳播。"),
        QuizQuestion(QuizType.MC, "臺灣最高峰是哪一座山？", listOf("阿里山", "玉山", "雪山", "合歡山"), 1),
        QuizQuestion(QuizType.MC, "7 × 8 等於多少？", listOf("54", "56", "58", "64"), 1),
        QuizQuestion(QuizType.MC, "英文單字「Library」的中文意思是？", listOf("實驗室", "體育館", "圖書館", "博物館"), 2),
        QuizQuestion(QuizType.MC, "下列哪一個不是昆蟲的特徵？", listOf("有六隻腳", "身體分頭胸腹三部分", "有八隻腳", "通常有觸角"), 2),
        QuizQuestion(QuizType.MC, "1 小時有幾分鐘？", listOf("30 分鐘", "60 分鐘", "90 分鐘", "100 分鐘"), 1),
        QuizQuestion(QuizType.MC, "地球繞著太陽公轉一圈大約需要多久？", listOf("一天", "一個月", "一年", "十年"), 2),
        QuizQuestion(QuizType.MC, "下列哪一個數字是「質數」？", listOf("9", "12", "13", "15"), 2)
    )
}
