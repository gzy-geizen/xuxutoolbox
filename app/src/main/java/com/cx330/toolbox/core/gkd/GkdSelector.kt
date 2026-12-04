package com.cx330.toolbox.core.gkd

import com.cx330.toolbox.core.snapshot.NodeSnapshot
import java.util.concurrent.ConcurrentHashMap
import java.util.regex.Pattern

/** 选择器语法/语义错误。规则加载时捕获并丢弃该规则。 */
class GkdSelectorException(message: String) : Exception(message)

// ---------------------------------------------------------------------------
// AST
// ---------------------------------------------------------------------------

sealed interface GkdPredicate {
    data class And(val items: List<GkdPredicate>) : GkdPredicate
    data class Or(val items: List<GkdPredicate>) : GkdPredicate
    data class Not(val item: GkdPredicate) : GkdPredicate
    data class Compare(
        val left: GkdValuePath,
        val op: GkdCompareOp,
        val right: GkdValue,
    ) : GkdPredicate
}

/** 属性路径，例如 text / text.length / parent.childCount / index。 */
data class GkdValuePath(
    val segments: List<String>,
    val transform: GkdTransform? = null,
)

sealed interface GkdTransform {
    data class Minus(val n: Int) : GkdTransform
    data class Plus(val n: Int) : GkdTransform
}

sealed interface GkdValue {
    data class Str(val value: String) : GkdValue
    data class Num(val value: Double) : GkdValue
    data class Bool(val value: Boolean) : GkdValue
    data object Null : GkdValue
    data class Ref(val path: GkdValuePath) : GkdValue
}

enum class GkdCompareOp {
    EQ, NE,
    CONTAINS, NOT_CONTAINS,
    STARTS, NOT_STARTS,
    ENDS, NOT_ENDS,
    REGEX, NOT_REGEX,
    LT, GT, LE, GE,
}

data class GkdNodePart(
    /** 选择器里的 @ 标记：命中后点击这个节点。 */
    val at: Boolean,
    /** 类名；null 表示任意，'*' 也表示任意。 */
    val className: String?,
    val predicates: List<GkdPredicate>,
)

enum class GkdRelationType { ANCESTOR, CHILD, DESCENDANT, BEFORE_SIBLING, AFTER_SIBLING }

sealed interface GkdOffset {
    data class Tuple(val offsets: Set<Int>) : GkdOffset
    data class Poly(val a: Int, val b: Int) : GkdOffset {
        fun checkOffset(offset: Int): Boolean {
            if (a == 0) return offset + 1 == b
            val y = offset + 1 - b
            // 与 GKD 的 an+b 语义保持一致（n>=1，顺序按公式）
            return y % a == 0 && y / a >= 1
        }

        val maxOffset: Int?
            get() = when {
                a > 0 -> null
                a == 0 -> b - 1
                else -> a + b - 1
            }
    }
}

data class GkdRelation(val type: GkdRelationType, val offset: GkdOffset) {
    fun checkOffset(offset: Int): Boolean = when (val o = this.offset) {
        is GkdOffset.Tuple -> offset in o.offsets
        is GkdOffset.Poly -> o.checkOffset(offset)
    }
}

/** 一条选择器链：节点 -关系- 节点 -关系- 节点。 */
data class GkdChain(val parts: List<GkdNodePart>, val relations: List<GkdRelation>)

/** 一条完整选择器，可能是多个链的「或」。 */
data class GkdSelector(val alternatives: List<GkdChain>)

// ---------------------------------------------------------------------------
// 解析器
// ---------------------------------------------------------------------------

object GkdSelectorParser {

    fun parse(source: String): GkdSelector {
        val p = Parser(source)
        val alternatives = p.readTopLevel()
        p.expectEnd()
        if (alternatives.isEmpty()) throw GkdSelectorException("empty selector")
        return GkdSelector(alternatives)
    }

    private class Parser(val src: String) {
        var pos = 0

        fun readTopLevel(): List<GkdChain> = readAny()

        private fun readAny(): List<GkdChain> {
            val list = ArrayList<GkdChain>()
            list += readUnit()
            while (true) {
                skipWs()
                if (peek("||")) {
                    pos += 2
                    list += readUnit()
                } else {
                    break
                }
            }
            return list
        }

        private fun readUnit(): List<GkdChain> {
            skipWs()
            if (peek("(")) {
                pos++
                val inner = readAny()
                skipWs()
                if (!peek(")")) throw err("expect )")
                pos++
                return inner
            }
            return listOf(readChain())
        }

        private fun readChain(): GkdChain {
            val parts = ArrayList<GkdNodePart>()
            val relations = ArrayList<GkdRelation>()
            parts += readNodePart()
            while (true) {
                skipWs()
                val rel = readRelationOrNull() ?: break
                relations += rel
                parts += readNodePart()
            }
            return GkdChain(parts, relations)
        }

        private fun readRelationOrNull(): GkdRelation? {
            skipWs()
            val type = when {
                peek("<<") -> { pos += 2; GkdRelationType.DESCENDANT }
                peek("->") -> throw err("unsupported relation ->")
                peek(">") -> { pos += 1; GkdRelationType.ANCESTOR }
                peek("<") -> { pos += 1; GkdRelationType.CHILD }
                peek("+") -> { pos += 1; GkdRelationType.BEFORE_SIBLING }
                peek("-") -> { pos += 1; GkdRelationType.AFTER_SIBLING }
                else -> return null
            }
            val offset = readOffset()
            return GkdRelation(type, offset)
        }

        private fun readOffset(): GkdOffset {
            skipWs()
            if (peek("(")) {
                val start = pos
                pos++
                skipWs()
                // 元组：(1,2) 或 (1,2,3)
                val tuple = readTupleOrNull()
                if (tuple != null) return tuple
                pos = start
                pos++ // (
                return readPoly()
            }
            if (pos < src.length && src[pos].isDigit()) {
                val n = readInt()
                return GkdOffset.Poly(0, n)
            }
            if (pos < src.length && src[pos] == 'n') {
                pos++
                return GkdOffset.Poly(1, 0)
            }
            return GkdOffset.Poly(0, 1)
        }

        private fun readTupleOrNull(): GkdOffset.Tuple? {
            val save = pos
            val nums = ArrayList<Int>()
            skipWs()
            if (pos >= src.length || !src[pos].isDigit()) return null
            nums += readInt()
            skipWs()
            while (pos < src.length && src[pos] == ',') {
                pos++
                skipWs()
                if (pos >= src.length || !src[pos].isDigit()) { pos = save; return null }
                nums += readInt()
                skipWs()
            }
            if (pos >= src.length || src[pos] != ')') { pos = save; return null }
            pos++
            val offsets = nums.map { it - 1 }.toSet()
            return GkdOffset.Tuple(offsets)
        }

        private fun readPoly(): GkdOffset.Poly {
            var a = 0
            var b = 0
            var first = true
            while (true) {
                skipWs()
                if (!first) {
                    if (peek("+")) { pos++ }
                    else if (peek("-")) { pos++ }
                    else break
                }
                skipWs()
                var sign = 1
                if (peek("-")) { sign = -1; pos++ } else if (peek("+")) { pos++ }
                skipWs()
                var num = 0
                var hasNum = false
                while (pos < src.length && src[pos].isDigit()) { num = num * 10 + (src[pos] - '0'); pos++; hasNum = true }
                skipWs()
                if (pos < src.length && src[pos] == 'n') {
                    pos++
                    a += sign * (if (hasNum) num else 1)
                } else {
                    b += sign * (if (hasNum) num else 1)
                }
                first = false
                skipWs()
                if (pos < src.length && (src[pos] == '+' || src[pos] == '-')) continue
                break
            }
            skipWs()
            if (pos >= src.length || src[pos] != ')') throw err("expect ) in offset")
            pos++
            return GkdOffset.Poly(a, b)
        }

        private fun readNodePart(): GkdNodePart {
            skipWs()
            var at = false
            if (peek("@")) { at = true; pos++ }
            var className: String? = null
            skipWs()
            if (peek("*")) {
                className = "*"
                pos++
            } else if (pos < src.length && isIdentStart(src[pos])) {
                className = readIdent()
            }
            val preds = ArrayList<GkdPredicate>()
            while (true) {
                skipWs()
                if (pos < src.length && src[pos] == '[') {
                    pos++
                    preds += readPredicateOr()
                    skipWs()
                    if (pos >= src.length || src[pos] != ']') throw err("expect ]")
                    pos++
                } else {
                    break
                }
            }
            if (className == null && preds.isEmpty() && !at) {
                throw err("empty node part")
            }
            return GkdNodePart(at = at, className = className, predicates = preds)
        }

        private fun readPredicateOr(): GkdPredicate {
            val items = ArrayList<GkdPredicate>()
            items += readPredicateAnd()
            while (true) {
                skipWs()
                if (peek("||")) {
                    pos += 2
                    items += readPredicateAnd()
                } else break
            }
            return if (items.size == 1) items[0] else GkdPredicate.Or(items)
        }

        private fun readPredicateAnd(): GkdPredicate {
            val items = ArrayList<GkdPredicate>()
            items += readPredicateUnary()
            while (true) {
                skipWs()
                if (peek("&&")) {
                    pos += 2
                    items += readPredicateUnary()
                } else break
            }
            return if (items.size == 1) items[0] else GkdPredicate.And(items)
        }

        private fun readPredicateUnary(): GkdPredicate {
            skipWs()
            if (peek("!")) {
                pos++
                return GkdPredicate.Not(readPredicateUnary())
            }
            if (peek("(")) {
                pos++
                val inner = readPredicateOr()
                skipWs()
                if (pos >= src.length || src[pos] != ')') throw err("expect )")
                pos++
                return inner
            }
            return readCompare()
        }

        private fun readCompare(): GkdPredicate {
            skipWs()
            val left = readPath()
            skipWs()
            val op = readCompareOp()
            skipWs()
            val right = readValue()
            return GkdPredicate.Compare(left, op, right)
        }

        private fun readCompareOp(): GkdCompareOp {
            val ops = listOf(
                "!*=" to GkdCompareOp.NOT_CONTAINS,
                "!^=" to GkdCompareOp.NOT_STARTS,
                "!$=" to GkdCompareOp.NOT_ENDS,
                "!~=" to GkdCompareOp.NOT_REGEX,
                "!=" to GkdCompareOp.NE,
                "*=" to GkdCompareOp.CONTAINS,
                "^=" to GkdCompareOp.STARTS,
                "$=" to GkdCompareOp.ENDS,
                "~=" to GkdCompareOp.REGEX,
                "<=" to GkdCompareOp.LE,
                ">=" to GkdCompareOp.GE,
                "=" to GkdCompareOp.EQ,
                "<" to GkdCompareOp.LT,
                ">" to GkdCompareOp.GT,
            )
            for ((token, op) in ops) {
                if (peek(token)) { pos += token.length; return op }
            }
            throw err("expect compare operator")
        }

        private fun readValue(): GkdValue {
            skipWs()
            if (pos >= src.length) throw err("expect value")
            val c = src[pos]
            if (c == '"' || c == '\'') {
                return GkdValue.Str(readString(c))
            }
            if (c == '-' || c.isDigit()) {
                val start = pos
                if (c == '-') pos++
                var digits = 0
                while (pos < src.length && src[pos].isDigit()) { pos++; digits++ }
                if (pos < src.length && src[pos] == '.') {
                    pos++
                    while (pos < src.length && src[pos].isDigit()) { pos++; digits++ }
                }
                if (digits == 0) { pos = start; throw err("bad number") }
                return GkdValue.Num(src.substring(start, pos).toDouble())
            }
            if (isIdentStart(c)) {
                val save = pos
                val ident = readIdent()
                when (ident) {
                    "true" -> return GkdValue.Bool(true)
                    "false" -> return GkdValue.Bool(false)
                    "null" -> return GkdValue.Null
                }
                pos = save
                return GkdValue.Ref(readPath())
            }
            throw err("bad value")
        }

        private fun readPath(): GkdValuePath {
            val segments = ArrayList<String>()
            segments += readIdent()
            var transform: GkdTransform? = null
            while (true) {
                skipWs()
                if (pos < src.length && src[pos] == '.') {
                    val save = pos
                    pos++
                    skipWs()
                    if (pos < src.length && isIdentStart(src[pos])) {
                        val name = readIdent()
                        if ((name == "minus" || name == "plus") && pos < src.length && src[pos] == '(') {
                            pos++
                            skipWs()
                            val n = readInt()
                            skipWs()
                            if (pos >= src.length || src[pos] != ')') throw err("expect ) after $name")
                            pos++
                            transform = if (name == "minus") GkdTransform.Minus(n) else GkdTransform.Plus(n)
                        } else {
                            segments += name
                        }
                    } else {
                        pos = save
                        break
                    }
                } else {
                    break
                }
            }
            return GkdValuePath(segments, transform)
        }

        private fun readString(quote: Char): String {
            pos++
            val sb = StringBuilder()
            while (pos < src.length) {
                val c = src[pos]
                if (c == quote) { pos++; return sb.toString() }
                if (c == '\\') {
                    pos++
                    if (pos >= src.length) break
                    when (val e = src[pos]) {
                        'n' -> sb.append('\n')
                        't' -> sb.append('\t')
                        'r' -> sb.append('\r')
                        'b' -> sb.append('\b')
                        'f' -> sb.append('\u000C')
                        'u' -> {
                            if (pos + 4 < src.length) {
                                val hex = src.substring(pos + 1, pos + 5)
                                sb.append(hex.toInt(16).toChar())
                                pos += 4
                            }
                        }
                        else -> sb.append(e)
                    }
                    pos++
                } else {
                    sb.append(c)
                    pos++
                }
            }
            throw err("unterminated string")
        }

        private fun readIdent(): String {
            val start = pos
            while (pos < src.length && (src[pos].isLetterOrDigit() || src[pos] == '_')) pos++
            if (start == pos) throw err("expect identifier")
            return src.substring(start, pos)
        }

        private fun readInt(): Int {
            val start = pos
            while (pos < src.length && src[pos].isDigit()) pos++
            if (start == pos) throw err("expect integer")
            return src.substring(start, pos).toInt()
        }

        private fun isIdentStart(c: Char): Boolean = c.isLetter() || c == '_'

        fun skipWs() {
            while (pos < src.length && src[pos].isWhitespace()) pos++
        }

        fun peek(s: String): Boolean = src.startsWith(s, pos)

        fun expectEnd() {
            skipWs()
            if (pos != src.length) throw err("unexpected trailing: " + src.substring(pos).take(20))
        }

        fun err(msg: String): GkdSelectorException =
            GkdSelectorException("$msg at $pos in: " + src.take(120))
    }
}

// ---------------------------------------------------------------------------
// 匹配器
// ---------------------------------------------------------------------------

/** 给选择器匹配用的快照索引：节点数组 + 父子/子节点关系。 */
class GkdSnapshotIndex(val root: NodeSnapshot) {
    val nodes = ArrayList<NodeSnapshot>()
    val parent = ArrayList<Int>()
    val childIndex = ArrayList<Int>()
    val children = ArrayList<MutableList<Int>>()

    init {
        add(root, -1, 0)
    }

    private fun add(node: NodeSnapshot, parentIdx: Int, indexInParent: Int) {
        val idx = nodes.size
        nodes += node
        parent += parentIdx
        childIndex += indexInParent
        children.add(ArrayList())
        if (parentIdx >= 0) children[parentIdx].add(idx)
        node.children.forEachIndexed { i, child -> add(child, idx, i) }
    }

    fun childCount(idx: Int): Int {
        val declared = nodes[idx].childCount
        return if (declared >= 0) declared else children[idx].size
    }
}

object GkdSelectorMatcher {

    private val regexCache = ConcurrentHashMap<String, Pattern>()

    /** 返回命中的操作节点；没有命中返回 null。 */
    fun match(selector: GkdSelector, index: GkdSnapshotIndex): NodeSnapshot? {
        for (chain in selector.alternatives) {
            val matched = IntArray(chain.parts.size) { -1 }
            for (start in index.nodes.indices) {
                if (!matchesPart(index, start, chain.parts[chain.parts.lastIndex])) continue
                val target = search(index, chain, chain.parts.lastIndex, start, matched)
                if (target != null) return index.nodes[target]
            }
        }
        return null
    }

    private fun search(
        index: GkdSnapshotIndex,
        chain: GkdChain,
        partIdx: Int,
        nodeIdx: Int,
        matched: IntArray,
    ): Int? {
        matched[partIdx] = nodeIdx
        if (partIdx == 0) {
            val atIdx = chain.parts.indexOfLast { it.at }
            val targetIdx = if (atIdx >= 0) matched[atIdx] else matched[chain.parts.lastIndex]
            return if (targetIdx >= 0) targetIdx else null
        }
        val relation = chain.relations[partIdx - 1]
        for (candidate in traverse(index, relation, nodeIdx)) {
            if (!matchesPart(index, candidate, chain.parts[partIdx - 1])) continue
            val result = search(index, chain, partIdx - 1, candidate, matched)
            if (result != null) return result
        }
        return null
    }

    private fun traverse(index: GkdSnapshotIndex, relation: GkdRelation, nodeIdx: Int): Sequence<Int> = sequence {
        when (relation.type) {
            GkdRelationType.ANCESTOR -> {
                var cur = index.parent[nodeIdx]
                var offset = 0
                while (cur >= 0) {
                    if (relation.checkOffset(offset)) yield(cur)
                    cur = index.parent[cur]
                    offset++
                }
            }
            GkdRelationType.CHILD -> {
                var offset = 0
                for (child in index.children[nodeIdx]) {
                    if (relation.checkOffset(offset)) yield(child)
                    offset++
                }
            }
            GkdRelationType.DESCENDANT -> {
                var offset = 0
                val stack = ArrayDeque<Int>()
                for (child in index.children[nodeIdx].asReversed()) stack.addLast(child)
                while (stack.isNotEmpty()) {
                    val cur = stack.removeLast()
                    if (relation.checkOffset(offset)) yield(cur)
                    offset++
                    for (child in index.children[cur].asReversed()) stack.addLast(child)
                }
            }
            GkdRelationType.BEFORE_SIBLING -> {
                val parentIdx = index.parent[nodeIdx]
                if (parentIdx >= 0) {
                    val siblings = index.children[parentIdx]
                    val myPos = siblings.indexOf(nodeIdx)
                    if (myPos > 0) {
                        var offset = 0
                        for (i in myPos - 1 downTo 0) {
                            if (relation.checkOffset(offset)) yield(siblings[i])
                            offset++
                        }
                    }
                }
            }
            GkdRelationType.AFTER_SIBLING -> {
                val parentIdx = index.parent[nodeIdx]
                if (parentIdx >= 0) {
                    val siblings = index.children[parentIdx]
                    val myPos = siblings.indexOf(nodeIdx)
                    if (myPos >= 0) {
                        var offset = 0
                        for (i in myPos + 1 until siblings.size) {
                            if (relation.checkOffset(offset)) yield(siblings[i])
                            offset++
                        }
                    }
                }
            }
        }
    }

    fun matchesPart(index: GkdSnapshotIndex, nodeIdx: Int, part: GkdNodePart): Boolean {
        val node = index.nodes[nodeIdx]
        if (part.className != null && part.className != "*") {
            val simple = node.className?.substringAfterLast('.')
            if (simple != part.className) return false
        }
        for (predicate in part.predicates) {
            if (!matchesPredicate(index, nodeIdx, predicate)) return false
        }
        return true
    }

    private fun matchesPredicate(index: GkdSnapshotIndex, nodeIdx: Int, predicate: GkdPredicate): Boolean =
        when (predicate) {
            is GkdPredicate.And -> predicate.items.all { matchesPredicate(index, nodeIdx, it) }
            is GkdPredicate.Or -> predicate.items.any { matchesPredicate(index, nodeIdx, it) }
            is GkdPredicate.Not -> !matchesPredicate(index, nodeIdx, predicate.item)
            is GkdPredicate.Compare -> {
                val left = resolve(index, nodeIdx, predicate.left)
                val right = when (val r = predicate.right) {
                    is GkdValue.Ref -> resolve(index, nodeIdx, r.path)
                    is GkdValue.Str -> r.value
                    is GkdValue.Num -> r.value
                    is GkdValue.Bool -> r.value
                    is GkdValue.Null -> null
                }
                compare(left, predicate.op, right)
            }
        }

    private fun resolve(index: GkdSnapshotIndex, startIdx: Int, path: GkdValuePath): Any? {
        var nodeIdx = startIdx
        var value: Any? = null
        var initialized = false
        for ((i, segment) in path.segments.withIndex()) {
            when {
                segment == "parent" -> {
                    nodeIdx = index.parent[nodeIdx]
                    if (nodeIdx < 0) return null
                }
                segment == "length" && initialized -> {
                    value = (value as? String)?.length
                }
                else -> {
                    value = readProperty(index, nodeIdx, segment)
                    initialized = true
                }
            }
            if (value == null && i != path.segments.lastIndex && segment != "parent") {
                // text 为 null 时允许继续（text.length -> null）
            }
        }
        return applyTransform(value, path.transform)
    }

    private fun applyTransform(value: Any?, transform: GkdTransform?): Any? {
        if (transform == null) return value
        val n = (value as? Number)?.toInt() ?: return null
        return when (transform) {
            is GkdTransform.Minus -> n - transform.n
            is GkdTransform.Plus -> n + transform.n
        }
    }

    private fun readProperty(index: GkdSnapshotIndex, nodeIdx: Int, name: String): Any? {
        val node = index.nodes[nodeIdx]
        return when (name) {
            "text" -> node.text
            "desc" -> node.contentDescription
            "id" -> node.viewId
            "vid" -> node.viewId?.substringAfterLast('/')
            "name", "className" -> node.className?.substringAfterLast('.')
            "clickable" -> node.clickable
            "visibleToUser" -> node.visibleToUser
            "enabled" -> node.enabled
            "childCount" -> index.childCount(nodeIdx)
            "index" -> node.indexInParent
            "width" -> node.bounds.width
            "height" -> node.bounds.height
            "left" -> node.bounds.left
            "top" -> node.bounds.top
            "right" -> node.bounds.right
            "bottom" -> node.bounds.bottom
            "depth" -> node.depth
            else -> null
        }
    }

    private fun compare(left: Any?, op: GkdCompareOp, right: Any?): Boolean {
        if (left == null || right == null) {
            return when (op) {
                GkdCompareOp.EQ -> left == null && right == null
                GkdCompareOp.NE -> (left == null) != (right == null)
                else -> false
            }
        }
        if (left is Number && right is Number) {
            val a = left.toDouble()
            val b = right.toDouble()
            return when (op) {
                GkdCompareOp.EQ -> a == b
                GkdCompareOp.NE -> a != b
                GkdCompareOp.LT -> a < b
                GkdCompareOp.GT -> a > b
                GkdCompareOp.LE -> a <= b
                GkdCompareOp.GE -> a >= b
                else -> false
            }
        }
        if (left is Boolean || right is Boolean) {
            val a = left as? Boolean
            val b = right as? Boolean
            return when (op) {
                GkdCompareOp.EQ -> a == b
                GkdCompareOp.NE -> a != b
                else -> false
            }
        }
        val a = left.toString()
        val b = right.toString()
        return when (op) {
            GkdCompareOp.EQ -> a == b
            GkdCompareOp.NE -> a != b
            GkdCompareOp.CONTAINS -> a.contains(b)
            GkdCompareOp.NOT_CONTAINS -> !a.contains(b)
            GkdCompareOp.STARTS -> a.startsWith(b)
            GkdCompareOp.NOT_STARTS -> !a.startsWith(b)
            GkdCompareOp.ENDS -> a.endsWith(b)
            GkdCompareOp.NOT_ENDS -> !a.endsWith(b)
            GkdCompareOp.REGEX -> regex(b).matcher(a).matches()
            GkdCompareOp.NOT_REGEX -> !regex(b).matcher(a).matches()
            GkdCompareOp.LT -> a < b
            GkdCompareOp.GT -> a > b
            GkdCompareOp.LE -> a <= b
            GkdCompareOp.GE -> a >= b
        }
    }

    private fun regex(pattern: String): Pattern =
        regexCache.getOrPut(pattern) { Pattern.compile(pattern) }
}