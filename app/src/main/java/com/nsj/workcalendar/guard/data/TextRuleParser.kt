package com.nsj.workcalendar.guard.data

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit

object TextRuleParser {

    // 支持：
    // 1) 中文日期：[YYYY年]M月D[日|号]
    // 2) 带4位年份的点号日期：YYYY.M.D[日|号]
    // 3) 带日/号后缀的点号日期：M.D[日|号]（避免将 1.5、2.5、7.5 等小数误判为日期）
    // 4) 斜杠日期：[YYYY/]M/D[日|号]
    // 5) 连字符日期：[YYYY-]M-D[日|号]
    private const val DATE_CORE =
        "(?:(?:\\d{4}年)?\\d{1,2}月\\d{1,2}[日号]?" +
            "|\\d{4}\\.\\d{1,2}\\.\\d{1,2}[日号]?" +
            "|\\d{1,2}\\.\\d{1,2}[日号]" +
            "|(?:\\d{4}/)?\\d{1,2}/\\d{1,2}[日号]?" +
            "|(?:\\d{4}-)?\\d{1,2}-\\d{1,2}[日号]?)"

    private const val BOUNDARY_BEFORE = "(?<!\\d)(?<!\\d\\.)"
    private const val BOUNDARY_AFTER = "(?!\\d)(?!\\.\\d)"
    private const val DAY_ONLY_END = "(\\d{1,2})[日号]?(?![\\d/\\-月年]|\\.\\d)"

    private val swapRegex = Regex(
        "$BOUNDARY_BEFORE($DATE_CORE)\\s*(?:->|→|=>|调至|换)\\s*($DATE_CORE)$BOUNDARY_AFTER"
    )
    private val rangeRegex = Regex(
        "$BOUNDARY_BEFORE($DATE_CORE)\\s*[-~～至到]\\s*(?:($DATE_CORE)$BOUNDARY_AFTER|$DAY_ONLY_END)"
    )
    private val singleDateRegex = Regex("$BOUNDARY_BEFORE($DATE_CORE)$BOUNDARY_AFTER")
    private val rangeConnectorSpacesRegex = Regex("[ \\t]*([-~～至到])[ \\t]*")

    private val zhDateRegex = Regex("^(?:(\\d{4})年)?(\\d{1,2})月(\\d{1,2})[日号]?$")
    private val dotYearDateRegex = Regex("^(\\d{4})\\.(\\d{1,2})\\.(\\d{1,2})[日号]?$")
    private val dotSuffixDateRegex = Regex("^(\\d{1,2})\\.(\\d{1,2})[日号]$")
    private val slashDateRegex = Regex("^(?:(\\d{4})/)?(\\d{1,2})/(\\d{1,2})[日号]?$")
    private val hyphenDateRegex = Regex("^(?:(\\d{4})-)?(\\d{1,2})-(\\d{1,2})[日号]?$")

    private val sentenceSplitRegex = Regex("[。]")
    private val majorSegmentSplitRegex = Regex("[；;]")
    private val subClauseSplitRegex = Regex("[，,]")

    private val keywordRegex = Regex(
        "(不再|没有|无需|不用|不必|取消|不|免|非|未|没|无)\\s*(?:调休|安排|进行|实行)?\\s*(补班|调班|上班|顺延休日|顺延|休日|放假|休假|调休)" +
            "|(补班|调班|上班|顺延休日|顺延|休日|放假|休假)"
    )
    private val negatedSwapRegex = Regex(
        "(不再|没有|无需|不用|不必|取消|不|免|非|未|没|无)\\s*(?:调休|调班|补班|放假)"
    )

    private data class ParsedDatePart(
        val explicitYear: Int?,
        val month: Int,
        val day: Int
    )

    private enum class ActionKind {
        NONE,
        PAID_LEAVE,
        NEGATED,
        WORK,
        REST_NORMAL,
        REST_POSTPONED;

        fun isPositiveInheritable(): Boolean =
            this == WORK || this == REST_NORMAL || this == REST_POSTPONED

        fun isBlockingNonPositive(): Boolean =
            this == NEGATED || this == PAID_LEAVE
    }

    private enum class KeywordType {
        WORK,
        REST_NORMAL,
        REST_POSTPONED,
        NEGATED_WORK,
        NEGATED_REST,
        NEGATED_ANY
    }

    private data class DateGroupToken(
        val startIndex: Int,
        val dates: List<LocalDate>
    )

    private data class KeywordToken(
        val startIndex: Int,
        val type: KeywordType
    )

    private data class InterleavedResult(
        val firstAction: ActionKind,
        val lastAction: ActionKind,
        val startsWithKeyword: Boolean
    )

    private interface SemanticNode {
        val leadingAction: ActionKind
        val trailingAction: ActionKind
        val leadingActsAsTrailingKeyword: Boolean
        val trailingActsAsLeadingKeyword: Boolean
        val hasOwnSemantics: Boolean
    }

    private data class SubClauseParseResult(
        val dates: List<LocalDate>,
        val action: ActionKind,
        override val leadingAction: ActionKind = action,
        override val trailingAction: ActionKind = action,
        override val leadingActsAsTrailingKeyword: Boolean = false,
        override val trailingActsAsLeadingKeyword: Boolean = false,
        val handledDirectly: Boolean = false,
        override val hasOwnSemantics: Boolean = false
    ) : SemanticNode

    private data class MajorSegmentParseResult(
        val unresolvedDates: List<LocalDate>,
        override val leadingAction: ActionKind,
        override val trailingAction: ActionKind,
        override val leadingActsAsTrailingKeyword: Boolean,
        override val trailingActsAsLeadingKeyword: Boolean,
        override val hasOwnSemantics: Boolean
    ) : SemanticNode

    fun parse(
        year: Int,
        title: String,
        rawRules: String,
        statutoryInput: String
    ): Pair<YearCalendar, String> {
        val overrides = LinkedHashMap<String, DayOverride>()
        val fmt = DateTimeFormatter.ISO_LOCAL_DATE

        // 1. 解析逐行调休、补班、顺延/额外休息日（按子句独立判定类型，并支持无关键词续写日期继承）
        rawRules.lines()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .forEach { line ->
                parseRuleLine(year, line, overrides, fmt)
            }

        // 2. 解析法定节假日（最高优先级，覆盖其他标记）
        val normalizedStatutory = rangeConnectorSpacesRegex.replace(statutoryInput) { it.groupValues[1] }
        normalizedStatutory
            .split(',', '，', ';', '；', '、', '。', '\n', '\r', ' ', '\t')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .forEach { token ->
                val rm = rangeRegex.matchEntire(token)
                if (rm != null) {
                    val startRaw = rm.groupValues[1]
                    val endFullRaw = rm.groupValues[2]
                    val endDayOnlyRaw = rm.groupValues[3]
                    expandRange(year, startRaw, endFullRaw, endDayOnlyRaw).forEach { dt ->
                        if (dt.year == year) {
                            overrides[dt.format(fmt)] = DayOverride(DayType.STATUTORY_HOLIDAY, "国家法定休假")
                        }
                    }
                } else {
                    val sm = singleDateRegex.matchEntire(token)
                    if (sm != null) {
                        resolveSingleDate(year, sm.groupValues[1])?.let { dt ->
                            if (dt.year == year) {
                                overrides[dt.format(fmt)] = DayOverride(DayType.STATUTORY_HOLIDAY, "国家法定休假")
                            }
                        }
                    }
                }
            }

        val finalTitle = title.ifBlank { "${year}年工作日历" }
        val cal = YearCalendar(year, finalTitle, overrides)

        // 3. 统计全年工作日/休息日
        var workDays = 0
        var restDays = 0
        var statCount = 0
        var compCount = 0
        var cursor = LocalDate.of(year, 1, 1)
        val endOfYear = LocalDate.of(year, 12, 31)
        while (!cursor.isAfter(endOfYear)) {
            val ov = overrides[cursor.format(fmt)]
            val type = ov?.type ?: if (cursor.dayOfWeek == DayOfWeek.SATURDAY || cursor.dayOfWeek == DayOfWeek.SUNDAY) {
                DayType.REST_DAY
            } else {
                DayType.WORKDAY
            }
            if (type.isWorkingDay) workDays++ else restDays++
            when (type) {
                DayType.STATUTORY_HOLIDAY -> statCount++
                DayType.COMPENSATORY_WORK -> compCount++
                else -> Unit
            }
            cursor = cursor.plusDays(1)
        }

        val summary = buildString {
            append("日历：").append(finalTitle).append("\n")
            append("统计：工作日 ").append(workDays).append(" 天 · 休息日 ").append(restDays).append(" 天\n")
            append("明细：法定假 ").append(statCount).append(" 天 / 调休补班 ").append(compCount)
                .append(" 天（共解析 ").append(overrides.size).append(" 条特殊日期）")
        }

        return cal to summary
    }

    private fun parseRuleLine(
        year: Int,
        line: String,
        overrides: MutableMap<String, DayOverride>,
        fmt: DateTimeFormatter
    ) {
        sentenceSplitRegex.split(line)
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .forEach { sentence ->
                val rawSegments = majorSegmentSplitRegex.split(sentence)
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }

                val parsedSegments = rawSegments.map { majorSegment ->
                    val parsedClauses = subClauseSplitRegex.split(majorSegment)
                        .map { it.trim() }
                        .filter { it.isNotEmpty() }
                        .map { parseSubClause(year, it, overrides, fmt) }

                    val hasAnySemantic = parsedClauses.any { it.hasOwnSemantics }
                    if (hasAnySemantic) {
                        // 同一分号分段内优先按逗号级独立判定与邻近继承
                        parsedClauses.forEachIndexed { idx, clause ->
                            if (clause.handledDirectly) return@forEachIndexed
                            val resolvedAction = if (clause.action != ActionKind.NONE) {
                                clause.action
                            } else {
                                resolveInheritedAction(parsedClauses, idx)
                            }
                            applyAction(year, resolvedAction, clause.dates, overrides, fmt)
                        }
                        val firstSemantic = parsedClauses.first { it.hasOwnSemantics }
                        val lastSemantic = parsedClauses.last { it.hasOwnSemantics }
                        MajorSegmentParseResult(
                            unresolvedDates = emptyList(),
                            leadingAction = firstSemantic.leadingAction,
                            trailingAction = lastSemantic.trailingAction,
                            leadingActsAsTrailingKeyword = firstSemantic.leadingActsAsTrailingKeyword,
                            trailingActsAsLeadingKeyword = lastSemantic.trailingActsAsLeadingKeyword,
                            hasOwnSemantics = true
                        )
                    } else {
                        // 整个分号分段均为纯日期时，跨分号继承同行相邻非否定/非带薪规则
                        MajorSegmentParseResult(
                            unresolvedDates = parsedClauses.flatMap { it.dates },
                            leadingAction = ActionKind.NONE,
                            trailingAction = ActionKind.NONE,
                            leadingActsAsTrailingKeyword = false,
                            trailingActsAsLeadingKeyword = false,
                            hasOwnSemantics = false
                        )
                    }
                }

                parsedSegments.forEachIndexed { idx, segment ->
                    if (!segment.hasOwnSemantics && segment.unresolvedDates.isNotEmpty()) {
                        val inherited = resolveInheritedAction(parsedSegments, idx)
                        applyAction(year, inherited, segment.unresolvedDates, overrides, fmt)
                    }
                }
            }
    }

    private fun parseSubClause(
        year: Int,
        subClause: String,
        overrides: MutableMap<String, DayOverride>,
        fmt: DateTimeFormatter
    ): SubClauseParseResult {
        val swapMatches = swapRegex.findAll(subClause).toList()
        if (swapMatches.isNotEmpty()) {
            if (negatedSwapRegex.containsMatchIn(subClause)) {
                return SubClauseParseResult(
                    dates = emptyList(),
                    action = ActionKind.NEGATED,
                    handledDirectly = true,
                    hasOwnSemantics = true
                )
            }
            swapMatches.forEach { m ->
                val pair = resolveSwapDates(year, m.groupValues[1], m.groupValues[2])
                if (pair != null) {
                    val (workDate, restDate) = pair
                    val workStr = String.format("%02d/%02d", workDate.monthValue, workDate.dayOfMonth)
                    val restStr = String.format("%02d/%02d", restDate.monthValue, restDate.dayOfMonth)
                    if (workDate.year == year) {
                        overrides[workDate.format(fmt)] = DayOverride(
                            DayType.COMPENSATORY_WORK,
                            "调休补班(调至$restStr)"
                        )
                    }
                    if (restDate.year == year) {
                        overrides[restDate.format(fmt)] = DayOverride(
                            DayType.REST_DAY,
                            "调休放假(${workStr}补班)"
                        )
                    }
                }
            }
            return SubClauseParseResult(
                dates = emptyList(),
                action = ActionKind.NONE,
                handledDirectly = true,
                hasOwnSemantics = true
            )
        }

        if (subClause.contains("带薪")) {
            // 带薪休假文本行/子句按需求保持普通工作日，避免误跳过闹钟
            val dateTokens = extractDateTokens(year, subClause)
            val paidIdx = subClause.indexOf("带薪")
            val kwOnly = dateTokens.isEmpty()
            val hasLeadingKw = kwOnly || paidIdx < dateTokens.first().startIndex
            val hasTrailingKw = kwOnly || paidIdx > dateTokens.last().startIndex
            return SubClauseParseResult(
                dates = dateTokens.flatMap { it.dates },
                action = ActionKind.PAID_LEAVE,
                leadingActsAsTrailingKeyword = hasTrailingKw,
                trailingActsAsLeadingKeyword = hasLeadingKw,
                handledDirectly = true,
                hasOwnSemantics = true
            )
        }

        val dateTokens = extractDateTokens(year, subClause)
        val keywordTokens = extractKeywordTokens(subClause)
        val allDates = dateTokens.flatMap { it.dates }

        if (keywordTokens.isEmpty()) {
            return SubClauseParseResult(
                dates = allDates,
                action = ActionKind.NONE,
                handledDirectly = false,
                hasOwnSemantics = false
            )
        }

        // 检查同一子句内是否存在无标点混排的多组“日期+关键词”（如 "10/1 放假 10/10 补班"）
        if (hasInterleavedKeywordRuns(dateTokens, keywordTokens)) {
            val res = applyInterleavedTokens(year, dateTokens, keywordTokens, overrides, fmt)
            return SubClauseParseResult(
                dates = allDates,
                action = ActionKind.NONE,
                leadingAction = res.firstAction,
                trailingAction = res.lastAction,
                leadingActsAsTrailingKeyword = !res.startsWithKeyword,
                trailingActsAsLeadingKeyword = res.startsWithKeyword,
                handledDirectly = true,
                hasOwnSemantics = true
            )
        }

        val action = resolveActionFromKeywords(keywordTokens.map { it.type })
        val kwOnly = dateTokens.isEmpty()
        val hasLeadingKw = kwOnly || keywordTokens.first().startIndex < dateTokens.first().startIndex
        val hasTrailingKw = kwOnly || keywordTokens.last().startIndex > dateTokens.last().startIndex

        return SubClauseParseResult(
            dates = allDates,
            action = action,
            leadingActsAsTrailingKeyword = hasTrailingKw,
            trailingActsAsLeadingKeyword = hasLeadingKw,
            handledDirectly = false,
            hasOwnSemantics = true
        )
    }

    private fun hasInterleavedKeywordRuns(
        dateTokens: List<DateGroupToken>,
        keywordTokens: List<KeywordToken>
    ): Boolean {
        if (dateTokens.isEmpty() || keywordTokens.size < 2) return false
        var runs = 0
        var lastWasKeyword = false
        val combined = buildCombinedOrder(dateTokens, keywordTokens)
        for (item in combined) {
            val isKw = item is KeywordToken
            if (isKw && !lastWasKeyword) {
                runs++
            }
            lastWasKeyword = isKw
        }
        return runs >= 2
    }

    private fun applyInterleavedTokens(
        year: Int,
        dateTokens: List<DateGroupToken>,
        keywordTokens: List<KeywordToken>,
        overrides: MutableMap<String, DayOverride>,
        fmt: DateTimeFormatter
    ): InterleavedResult {
        val combined = buildCombinedOrder(dateTokens, keywordTokens)
        if (combined.isEmpty()) {
            return InterleavedResult(ActionKind.NONE, ActionKind.NONE, startsWithKeyword = false)
        }

        var firstAction: ActionKind? = null
        var lastAction = ActionKind.NONE
        val startsWithKeyword = combined.first() is KeywordToken

        if (startsWithKeyword) {
            // 前缀式：放假 10/1 10/2 补班 10/10
            var idx = 0
            var currentAction = ActionKind.NONE
            while (idx < combined.size) {
                if (combined[idx] is KeywordToken) {
                    val kwRun = ArrayList<KeywordType>()
                    while (idx < combined.size && combined[idx] is KeywordToken) {
                        kwRun.add((combined[idx] as KeywordToken).type)
                        idx++
                    }
                    currentAction = resolveActionFromKeywords(kwRun)
                    if (firstAction == null) firstAction = currentAction
                    lastAction = currentAction
                } else {
                    val token = combined[idx] as DateGroupToken
                    applyAction(year, currentAction, token.dates, overrides, fmt)
                    idx++
                }
            }
        } else {
            // 后缀式：10/1 放假 10/10 补班
            var idx = 0
            val pendingDates = ArrayList<LocalDate>()
            while (idx < combined.size) {
                if (combined[idx] is DateGroupToken) {
                    pendingDates.addAll((combined[idx] as DateGroupToken).dates)
                    idx++
                } else {
                    val kwRun = ArrayList<KeywordType>()
                    while (idx < combined.size && combined[idx] is KeywordToken) {
                        kwRun.add((combined[idx] as KeywordToken).type)
                        idx++
                    }
                    lastAction = resolveActionFromKeywords(kwRun)
                    if (firstAction == null) firstAction = lastAction
                    applyAction(year, lastAction, pendingDates, overrides, fmt)
                    pendingDates.clear()
                }
            }
            if (pendingDates.isNotEmpty()) {
                applyAction(year, lastAction, pendingDates, overrides, fmt)
            }
        }

        return InterleavedResult(
            firstAction = firstAction ?: ActionKind.NONE,
            lastAction = lastAction,
            startsWithKeyword = startsWithKeyword
        )
    }

    private fun buildCombinedOrder(
        dateTokens: List<DateGroupToken>,
        keywordTokens: List<KeywordToken>
    ): List<Any> {
        val list = ArrayList<Pair<Int, Any>>(dateTokens.size + keywordTokens.size)
        dateTokens.forEach { list.add(it.startIndex to it) }
        keywordTokens.forEach { list.add(it.startIndex to it) }
        list.sortBy { it.first }
        return list.map { it.second }
    }

    private fun resolveInheritedAction(
        nodes: List<SemanticNode>,
        index: Int
    ): ActionKind {
        var leftNode: SemanticNode? = null
        for (i in index - 1 downTo 0) {
            if (nodes[i].hasOwnSemantics) {
                leftNode = nodes[i]
                break
            }
        }
        var rightNode: SemanticNode? = null
        for (i in index + 1 until nodes.size) {
            if (nodes[i].hasOwnSemantics) {
                rightNode = nodes[i]
                break
            }
        }

        val leftAction = leftNode?.trailingAction?.takeIf { it.isPositiveInheritable() }
        val leftClaimsRight = leftNode?.trailingActsAsLeadingKeyword == true
        val leftBlocksRight = leftNode != null &&
            leftNode.trailingAction.isBlockingNonPositive() &&
            leftNode.trailingActsAsLeadingKeyword

        val rightAction = rightNode?.leadingAction?.takeIf { it.isPositiveInheritable() }
        val rightClaimsLeft = rightNode?.leadingActsAsTrailingKeyword == true
        val rightBlocksLeft = rightNode != null &&
            rightNode.leadingAction.isBlockingNonPositive() &&
            rightNode.leadingActsAsTrailingKeyword

        return when {
            leftAction != null && rightAction != null -> when {
                leftClaimsRight -> leftAction
                rightClaimsLeft -> rightAction
                else -> leftAction
            }
            leftAction != null -> {
                if (rightBlocksLeft && !leftClaimsRight) ActionKind.NONE else leftAction
            }
            rightAction != null -> {
                when {
                    leftBlocksRight -> ActionKind.NONE
                    leftNode != null && !rightClaimsLeft -> ActionKind.NONE
                    else -> rightAction
                }
            }
            else -> ActionKind.NONE
        }
    }

    private fun applyAction(
        year: Int,
        action: ActionKind,
        dates: List<LocalDate>,
        overrides: MutableMap<String, DayOverride>,
        fmt: DateTimeFormatter
    ) {
        when (action) {
            ActionKind.WORK -> {
                // 严格按公司日历规则解析独立补班日，不自动叠加全国安排补班
                dates.forEach { dt ->
                    if (dt.year == year) {
                        overrides[dt.format(fmt)] = DayOverride(DayType.COMPENSATORY_WORK, "公司安排补班")
                    }
                }
            }
            ActionKind.REST_POSTPONED -> {
                dates.forEach { dt ->
                    if (dt.year == year) {
                        overrides[dt.format(fmt)] = DayOverride(DayType.REST_DAY, "节假日顺延休日")
                    }
                }
            }
            ActionKind.REST_NORMAL -> {
                dates.forEach { dt ->
                    if (dt.year == year) {
                        overrides[dt.format(fmt)] = DayOverride(DayType.REST_DAY, "额外休息日")
                    }
                }
            }
            ActionKind.NONE, ActionKind.PAID_LEAVE, ActionKind.NEGATED -> Unit
        }
    }

    private fun extractKeywordTokens(text: String): List<KeywordToken> {
        return keywordRegex.findAll(text).map { m ->
            val negatedWord = m.groupValues[2]
            val positiveWord = m.groupValues[3]
            val type = if (negatedWord.isNotEmpty()) {
                when (negatedWord) {
                    "补班", "调班", "上班" -> KeywordType.NEGATED_WORK
                    "调休" -> KeywordType.NEGATED_ANY
                    else -> KeywordType.NEGATED_REST
                }
            } else {
                when (positiveWord) {
                    "补班", "调班", "上班" -> KeywordType.WORK
                    "顺延休日", "顺延" -> KeywordType.REST_POSTPONED
                    else -> KeywordType.REST_NORMAL
                }
            }
            KeywordToken(m.range.first, type)
        }.toList()
    }

    private fun resolveActionFromKeywords(keywords: List<KeywordType>): ActionKind {
        if (keywords.isEmpty()) return ActionKind.NONE
        val hasWork = keywords.any { it == KeywordType.WORK }
        val hasNegWork = keywords.any { it == KeywordType.NEGATED_WORK }
        val hasRest = keywords.any { it == KeywordType.REST_NORMAL || it == KeywordType.REST_POSTPONED }
        val hasNegRest = keywords.any { it == KeywordType.NEGATED_REST }

        val effectiveWork = hasWork && !hasNegWork
        val effectiveRest = hasRest && !hasNegRest

        return when {
            effectiveWork && !effectiveRest -> ActionKind.WORK
            effectiveRest && !effectiveWork -> {
                if (keywords.any { it == KeywordType.REST_POSTPONED }) {
                    ActionKind.REST_POSTPONED
                } else {
                    ActionKind.REST_NORMAL
                }
            }
            else -> ActionKind.NEGATED
        }
    }

    private fun extractDateTokens(year: Int, text: String): List<DateGroupToken> {
        val tokens = ArrayList<DateGroupToken>()
        val occupiedRanges = ArrayList<IntRange>()

        rangeRegex.findAll(text).forEach { rm ->
            val endFullRaw = rm.groupValues[2]
            val expanded = expandRange(
                defaultYear = year,
                startRaw = rm.groupValues[1],
                endFullRaw = endFullRaw,
                endDayOnlyRaw = rm.groupValues[3]
            )
            if (expanded.isNotEmpty()) {
                occupiedRanges.add(rm.range)
                tokens.add(DateGroupToken(rm.range.first, expanded))
            } else if (endFullRaw.isNotEmpty()) {
                // 倒序或含非法日期的完整双日期区间直接消费，避免退化成两个孤立单日
                occupiedRanges.add(rm.range)
            }
        }

        singleDateRegex.findAll(text).forEach { sm ->
            val overlaps = occupiedRanges.any { r ->
                sm.range.first <= r.last && sm.range.last >= r.first
            }
            if (!overlaps) {
                resolveSingleDate(year, sm.groupValues[1])?.let { dt ->
                    tokens.add(DateGroupToken(sm.range.first, listOf(dt)))
                }
            }
        }

        tokens.sortBy { it.startIndex }
        return tokens
    }

    private fun parseSingleDatePart(raw: String): ParsedDatePart? {
        zhDateRegex.matchEntire(raw)?.let { m ->
            val y = m.groupValues[1].toIntOrNull()
            val month = m.groupValues[2].toIntOrNull() ?: return null
            val day = m.groupValues[3].toIntOrNull() ?: return null
            return ParsedDatePart(y, month, day)
        }
        dotYearDateRegex.matchEntire(raw)?.let { m ->
            val y = m.groupValues[1].toIntOrNull() ?: return null
            val month = m.groupValues[2].toIntOrNull() ?: return null
            val day = m.groupValues[3].toIntOrNull() ?: return null
            return ParsedDatePart(y, month, day)
        }
        dotSuffixDateRegex.matchEntire(raw)?.let { m ->
            val month = m.groupValues[1].toIntOrNull() ?: return null
            val day = m.groupValues[2].toIntOrNull() ?: return null
            return ParsedDatePart(null, month, day)
        }
        slashDateRegex.matchEntire(raw)?.let { m ->
            val y = m.groupValues[1].toIntOrNull()
            val month = m.groupValues[2].toIntOrNull() ?: return null
            val day = m.groupValues[3].toIntOrNull() ?: return null
            return ParsedDatePart(y, month, day)
        }
        hyphenDateRegex.matchEntire(raw)?.let { m ->
            val y = m.groupValues[1].toIntOrNull()
            val month = m.groupValues[2].toIntOrNull() ?: return null
            val day = m.groupValues[3].toIntOrNull() ?: return null
            return ParsedDatePart(y, month, day)
        }
        return null
    }

    private fun resolveSingleDate(defaultYear: Int, raw: String): LocalDate? {
        val part = parseSingleDatePart(raw) ?: return null
        val y = part.explicitYear ?: defaultYear
        return safeDate(y, part.month, part.day)
    }

    private fun expandRange(
        defaultYear: Int,
        startRaw: String,
        endFullRaw: String,
        endDayOnlyRaw: String
    ): List<LocalDate> {
        val startPart = parseSingleDatePart(startRaw) ?: return emptyList()
        val start: LocalDate
        val end: LocalDate

        if (endDayOnlyRaw.isNotEmpty()) {
            val endDay = endDayOnlyRaw.toIntOrNull() ?: return emptyList()
            val sYear = startPart.explicitYear ?: defaultYear
            start = safeDate(sYear, startPart.month, startPart.day) ?: return emptyList()
            end = safeDate(sYear, startPart.month, endDay) ?: return emptyList()
        } else {
            val endPart = parseSingleDatePart(endFullRaw) ?: return emptyList()
            val sYear: Int
            val eYear: Int
            when {
                startPart.explicitYear != null && endPart.explicitYear != null -> {
                    sYear = startPart.explicitYear
                    eYear = endPart.explicitYear
                }
                startPart.explicitYear != null -> {
                    sYear = startPart.explicitYear
                    eYear = if (endPart.month < startPart.month) sYear + 1 else sYear
                }
                endPart.explicitYear != null -> {
                    eYear = endPart.explicitYear
                    sYear = if (startPart.month > endPart.month) eYear - 1 else eYear
                }
                else -> {
                    sYear = defaultYear
                    eYear = if (endPart.month < startPart.month) sYear + 1 else sYear
                }
            }
            start = safeDate(sYear, startPart.month, startPart.day) ?: return emptyList()
            end = safeDate(eYear, endPart.month, endPart.day) ?: return emptyList()
        }

        if (end.isBefore(start)) return emptyList()
        if (ChronoUnit.DAYS.between(start, end) > 400L) return emptyList()

        val result = ArrayList<LocalDate>()
        var cur = start
        while (!cur.isAfter(end)) {
            result.add(cur)
            cur = cur.plusDays(1)
        }
        return result
    }

    private fun resolveSwapDates(
        defaultYear: Int,
        raw1: String,
        raw2: String
    ): Pair<LocalDate, LocalDate>? {
        val p1 = parseSingleDatePart(raw1) ?: return null
        val p2 = parseSingleDatePart(raw2) ?: return null

        return when {
            p1.explicitYear != null && p2.explicitYear != null -> {
                val d1 = safeDate(p1.explicitYear, p1.month, p1.day) ?: return null
                val d2 = safeDate(p2.explicitYear, p2.month, p2.day) ?: return null
                d1 to d2
            }
            p1.explicitYear != null -> {
                val sYear = p1.explicitYear
                val d1 = safeDate(sYear, p1.month, p1.day) ?: return null
                val eYear = if (isForwardNewYearSwap(p1, p2, sYear, sYear + 1)) sYear + 1 else sYear
                val d2 = safeDate(eYear, p2.month, p2.day) ?: return null
                d1 to d2
            }
            p2.explicitYear != null -> {
                val eYear = p2.explicitYear
                val d2 = safeDate(eYear, p2.month, p2.day) ?: return null
                val sYear = if (isForwardNewYearSwap(p1, p2, eYear - 1, eYear)) eYear - 1 else eYear
                val d1 = safeDate(sYear, p1.month, p1.day) ?: return null
                d1 to d2
            }
            else -> {
                val sYear = defaultYear
                val d1 = safeDate(sYear, p1.month, p1.day) ?: return null
                val eYear = if (isForwardNewYearSwap(p1, p2, sYear, sYear + 1)) sYear + 1 else sYear
                val d2 = safeDate(eYear, p2.month, p2.day) ?: return null
                d1 to d2
            }
        }
    }

    private fun isForwardNewYearSwap(
        p1: ParsedDatePart,
        p2: ParsedDatePart,
        decYear: Int,
        janYear: Int
    ): Boolean {
        if (p1.month != 12 || p2.month != 1) return false
        val d1 = safeDate(decYear, p1.month, p1.day) ?: return false
        val d2 = safeDate(janYear, p2.month, p2.day) ?: return false
        val diff = ChronoUnit.DAYS.between(d1, d2)
        return diff in 1L..60L
    }

    private fun safeDate(year: Int, month: Int, day: Int): LocalDate? =
        try {
            LocalDate.of(year, month, day)
        } catch (_: Exception) {
            null
        }
}
