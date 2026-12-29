package mihon.domain.library.model.search

class LibrarySearchParser(private val tokens: List<LibrarySearchLexer.Token>) {

    // SY -->
    companion object {
        // F8-01: nesting beyond this is a pasted fuzz query, not a real search.
        // Parser and evaluator recurse per level, so unbounded depth is a
        // StackOverflowError crash. 64 levels is far beyond hand-written queries.
        const val MAX_DEPTH = 64
        const val MAX_QUERY_LENGTH = 8192
    }

    // SY <--
    private var index = 0

    private fun peek(): LibrarySearchLexer.Token? = tokens.getOrNull(index)
    private fun advance(): LibrarySearchLexer.Token? = tokens.getOrNull(index++)

    fun parse(): QueryNode {
        if (tokens.isEmpty()) return AndNode(emptyList())
        val nodes = mutableListOf<QueryNode>()
        while (index < tokens.size) {
            // Stray closing parens must not swallow the rest of the query.
            if (peek() is LibrarySearchLexer.Token.RParen) {
                advance()
                continue
            }
            nodes.add(parseOr(0))
        }
        val filtered = nodes.filter { it !is EmptyQueryNode }.distinct().take(MAX_TERMS)
        return when (filtered.size) {
            0 -> EmptyQueryNode
            1 -> filtered.first()
            else -> AndNode(filtered)
        }
    }

    private fun parseOr(depth: Int): QueryNode {
        val nodes = mutableListOf<QueryNode>()
        nodes.add(parseAnd(depth))
        while (peek() is LibrarySearchLexer.Token.Or) {
            advance()
            nodes.add(parseAnd(depth))
        }
        val filtered = nodes.filter { it !is EmptyQueryNode }.distinct().take(MAX_TERMS)
        return when (filtered.size) {
            0 -> EmptyQueryNode
            1 -> filtered.first()
            else -> OrNode(filtered)
        }
    }

    private fun parseAnd(depth: Int): QueryNode {
        val nodes = mutableListOf<QueryNode>()

        while (index < tokens.size && peek() !is LibrarySearchLexer.Token.Or &&
            peek() !is LibrarySearchLexer.Token.RParen
        ) {
            if (peek() is LibrarySearchLexer.Token.And) {
                advance()
            }
            nodes.add(parseTerm(depth))
        }

        val filteredNodes = nodes.filter { it !is EmptyQueryNode }.distinct().take(MAX_TERMS)
        if (filteredNodes.isEmpty()) return EmptyQueryNode
        return if (filteredNodes.size == 1) filteredNodes.first() else AndNode(filteredNodes)
    }

    private fun parseTerm(depth: Int): QueryNode {
        var negated = false

        while (peek() is LibrarySearchLexer.Token.Not) {
            advance()
            negated = !negated
        }

        if (peek() is LibrarySearchLexer.Token.LParen) {
            // SY -->
            if (depth >= MAX_DEPTH) {
                throw IllegalArgumentException("Library search query nested deeper than $MAX_DEPTH levels")
            }
            // SY <--
            advance()

            val subTree = parseOr(depth + 1)

            if (peek() is LibrarySearchLexer.Token.RParen) {
                advance()
            }

            if (negated) {
                return NotNode(subTree)
            }
            return subTree
        }

        return when (val nextToken = advance()) {
            is LibrarySearchLexer.Token.General ->
                if (nextToken.value.isEmpty()) {
                    EmptyQueryNode
                } else {
                    /* SY --> */ toSyQueryNode(nextToken, negated) ?: /* SY <-- */
                        GeneralQueryNode(nextToken.value, negated)
                }
            is LibrarySearchLexer.Token.Field -> {
                val exact = nextToken.value.length > 1 && nextToken.value.endsWith('$')
                val value = if (exact) nextToken.value.dropLast(1) else nextToken.value
                when {
                    nextToken.field.equals("id", ignoreCase = true) ->
                        if (value.toLongOrNull() == null) {
                            InvalidQueryNode
                        } else {
                            ComparisonQueryNode(ComparisonField.ID, value, Comparator.EQ, negated)
                        }
                    MangaField.fromString(nextToken.field) != null ->
                        FieldQueryNode(MangaField.fromString(nextToken.field)!!, value, negated, exact)
                    // SY -->
                    else -> toExactNamespaceQueryNode(nextToken, negated)
                        ?: toSyQueryNode(nextToken, negated)
                    // SY <--
                }
            }
            is LibrarySearchLexer.Token.CompField -> {
                ComparisonField.fromString(nextToken.field)?.let { field ->
                    val valid = when (field) {
                        ComparisonField.DATE_ADDED, ComparisonField.NEXT_UPDATE ->
                            runCatching { java.time.LocalDate.parse(nextToken.value) }.isSuccess
                        else -> nextToken.value.toLongOrNull() != null
                    }
                    if (valid) {
                        ComparisonQueryNode(field, nextToken.value, Comparator.fromString(nextToken.comparator)!!, negated)
                    } else {
                        InvalidQueryNode
                    }
                } ?: GeneralQueryNode("${nextToken.field}${nextToken.comparator}${nextToken.value}", negated)
            }
            else -> EmptyQueryNode
        }
    }

    // SY -->

    /**
     * Keeps the `id:` prefix working and treats any other unknown key as a metadata tag namespace.
     */
    private fun toSyQueryNode(token: LibrarySearchLexer.Token.Field, negated: Boolean): QueryNode {
        return if (token.field.equals("id", ignoreCase = true)) {
            ComparisonQueryNode(ComparisonField.ID, token.value, Comparator.EQ, negated)
        } else {
            NamespaceQueryNode(token.field, token.value, negated)
        }
    }

    /**
     * `female:` matches any tag in the namespace, and a trailing `$` was SY's exact tag marker, which only ever
     * marked tags, so on text it's dropped.
     */
    private fun toSyQueryNode(token: LibrarySearchLexer.Token.General, negated: Boolean): QueryNode? {
        emptyNamespaceRegex.matchEntire(token.value)?.let {
            val key = it.groupValues[1]
            return when {
                key.equals("id", ignoreCase = true) -> InvalidQueryNode
                MangaField.fromString(key) != null -> FieldQueryNode(MangaField.fromString(key)!!, "", negated)
                else -> NamespaceQueryNode(key, "", negated)
            }
        }
        if (token.value.length > 1 && token.value.endsWith('$')) {
            return GeneralQueryNode(token.value.dropLast(1), negated)
        }
        return null
    }

    /**
     * `female:glasses$` only matches tags named exactly "glasses", including on keys that are also fields.
     */
    private fun toExactNamespaceQueryNode(token: LibrarySearchLexer.Token.Field, negated: Boolean): QueryNode? {
        if (token.value.length <= 1 || !token.value.endsWith('$')) return null
        val namespace = namespaceAliases[token.field.lowercase()] ?: token.field
        return NamespaceQueryNode(namespace, token.value.dropLast(1), negated, exact = true)
    }
    // SY <--
}

private const val MAX_TERMS = 64

private val namespaceAliases = mapOf(
    "a" to "artist", "c" to "character", "char" to "character", "f" to "female",
    "g" to "group", "creator" to "group", "circle" to "group", "l" to "language",
    "lang" to "language", "m" to "male", "p" to "parody", "series" to "parody", "r" to "reclass",
)

// SY -->
private val emptyNamespaceRegex = Regex("([a-zA-Z_][a-zA-Z0-9_]*):")
// SY <--
