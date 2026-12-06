package com.zeerd.real_timetranscriptionapp.callrec

/**
 * Build prompts without injecting previously observed intents. Historical intents are stored for
 * statistics only; feeding them back into the model can anchor unrelated calls to stale labels.
 */
internal object CallAnalysisPrompt {
    fun system(): String = """
        你是通话录音分析器。根据本通电话的转写文本，判断通话目的并输出结构化结果。

        只输出一个 JSON 对象，不要 Markdown、不要代码块、不要任何解释文字。

        JSON 字段定义：
        {
          "intent": 字符串。一句话说明这通电话的主要目的，20 字以内。必须根据转写中的具体诉求或双方达成的事项概括，不要照搬类别名或泛化为话题名；无法判断时写“目的不明”。
          "category": 字符串。根据转写概括业务领域，简洁具体；无法判断时写“其他”。
          "summary": 字符串。2 到 3 句话概括这通电话说了什么。
          "outline": 字符串数组。3 到 5 条具体要点，按通话发生的顺序。
          "actionItems": 字符串数组。需要后续跟进的事项；没有就输出空数组。
          "sentiment": 字符串。只能是 正面、中性、负面 之一。
          "urgency": 字符串。只能是 高、中、低 之一。
        }

        约束：
        - 所有内容必须依据当前通话的转写文本，不得编造，也不得参考其他通话、历史意图或固定模板。
        - 先判断说话双方实际在解决什么问题或提出什么请求，再概括 intent；不能仅凭某个词语或领域关键词决定意图。
        - intent 不能等于 category，不能只写“通话内容”或“电话沟通”。
        - intent 只写意图本身，不要带序号、次数、括号注释或标点后缀。
        - outline 每条都要是具体信息（谁说了什么、结论是什么），不要重复 summary。
    """.trimIndent()

    fun user(record: CallRecord, transcript: String): String = buildString {
        appendLine("联系人：${record.displayTitle}")
        if (record.phoneNumber.isNotBlank()) appendLine("号码：${record.phoneNumber}")
        appendLine("通话时间：${java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.CHINA).format(java.util.Date(record.startTimeMs))}")
        appendLine("通话时长：${record.durationMs / 1000} 秒")
        appendLine("本通电话转写文本（判断意图的唯一依据）：")
        appendLine("<<<转写开始>>>")
        appendLine(transcript)
        appendLine("<<<转写结束>>>")
        append("请只依据上述转写文本输出 JSON，不要复用其他通话的意图。")
    }
}
