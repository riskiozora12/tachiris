package mihon.domain.library.model.search

import tachiyomi.core.common.util.system.RustWave3

object LibrarySearchLexer {

    private val regex = Regex(
        """
            # Operators
            (?<LParen> \( )|
            (?<RParen> \) )|
            (?<NOT> -(?![\s,]) )|
            (?<OR> \|\| )|
            (?<AND> && )|

            # Comparison fields
            (?<CompField> [a-zA-Z_][a-zA-Z0-9_]* )
            (?<Comparator> >=|<=|>|<|= )
            (?: " (?<CompValQuoted> (?:\\.|[^"\\])* ) " | ' (?<CompValSingleQuoted> (?:\\.|[^'\\])* ) ' | (?<CompVal> [^\s,()]+ ))|

            # Key-Value fields
            (?<Field> [a-zA-Z_][a-zA-Z0-9_]* ) :
            (?: " (?<FieldValQuoted> (?:\\.|[^"\\])* ) " | ' (?<FieldValSingleQuoted> (?:\\.|[^'\\])* ) ' | (?<FieldVal> [^\s,()]+ ))|

            # General catch-all
            (?: " (?<GeneralQuoted> (?:\\.|[^"\\])* ) " | ' (?<GeneralSingleQuoted> (?:\\.|[^'\\])* ) ' | (?<General> [^\s,()]+ ))|

            # Seperator
            (?<Separator> [\s,]+ )
        """.trimIndent(),
        RegexOption.COMMENTS,
    )

    sealed interface Token {
        data object LParen : Token
        data object RParen : Token
        data object And : Token
        data object Or : Token
        data object Not : Token
        data class CompField(val field: String, val comparator: String, val value: String) : Token
        data class Field(val field: String, val value: String) : Token
        data class General(val value: String) : Token
    }

    fun tokenize(input: String): List<Token> {
        // SY -->
        RustWave3.tokenizeSearchEncoded(input)?.let { encoded ->
            if (encoded.isEmpty()) return emptyList()
            fun unesc(s: String): String {
                val out = StringBuilder()
                var i = 0
                while (i < s.length) {
                    if (s[i] == '\\' && i + 1 < s.length) {
                        when {
                            s[i + 1] == 'n' -> {
                                out.append('\n')
                                i += 2
                            }
                            s[i + 1] == '\\' -> {
                                out.append('\\')
                                i += 2
                            }
                            s.startsWith("\\u0001", i) -> {
                                out.append('\u0001')
                                i += 6
                            }
                            else -> {
                                out.append(s[i])
                                i++
                            }
                        }
                    } else {
                        out.append(s[i])
                        i++
                    }
                }
                return out.toString()
            }
            return encoded.split("\n").map { line ->
                val parts = line.split("\u0001").map(::unesc)
                when (parts[0]) {
                    "LParen" -> Token.LParen
                    "RParen" -> Token.RParen
                    "And" -> Token.And
                    "Or" -> Token.Or
                    "Not" -> Token.Not
                    "CompField" -> Token.CompField(parts[1], parts[2], parts.getOrElse(3) { "" })
                    "Field" -> Token.Field(parts[1], parts.getOrElse(2) { "" })
                    else -> Token.General(parts.getOrElse(1) { "" })
                }
            }
        }
        // SY <--
        val tokens = mutableListOf<Token>()
        val matches = regex.findAll(normalize(input))

        for (match in matches) {
            val groups = match.groups
            when {
                groups["Separator"] != null -> continue
                groups["AND"] != null -> tokens.add(Token.And)
                groups["OR"] != null -> tokens.add(Token.Or)
                groups["NOT"] != null -> tokens.add(Token.Not)
                groups["LParen"] != null -> tokens.add(Token.LParen)
                groups["RParen"] != null -> tokens.add(Token.RParen)

                groups["CompField"] != null -> {
                    tokens.add(
                        Token.CompField(
                            field = groups["CompField"]!!.value,
                            comparator = groups["Comparator"]!!.value,
                            value = unescape(
                                groups["CompValQuoted"]?.value
                                    ?: groups["CompValSingleQuoted"]?.value
                                    ?: groups["CompVal"]!!.value,
                            ),
                        ),
                    )
                }

                groups["Field"] != null -> {
                    tokens.add(
                        Token.Field(
                            field = groups["Field"]!!.value,
                            value = unescape(
                                groups["FieldValQuoted"]?.value
                                    ?: groups["FieldValSingleQuoted"]?.value
                                    ?: groups["FieldVal"]!!.value,
                            ),
                        ),
                    )
                }

                else -> {
                    val value = unescape(
                        groups["GeneralQuoted"]?.value
                            ?: groups["GeneralSingleQuoted"]?.value
                            ?: groups["General"]!!.value,
                    )
                    tokens.add(Token.General(value))
                }
            }
        }

        return tokens
    }

    private fun unescape(value: String): String =
        // SY -->
        RustWave3.unescapeSearchValue(value)
            ?: // SY <--
            value.replace("\\\"", "\"").replace("\\'", "'").replace("\\,", ",").replace("\\\\", "\\")

    /**
     * Quote-aware spacing normalization so operators work glued or spaced:
     * `foo||bar`, `action OR drama`, `- action`, `genre: action`, `unread>= 5`.
     */
    private fun normalize(input: String): String {
        // SY -->
        RustWave3.normalizeSearchQuery(input)?.let { return it }
        // SY <--
        val out = StringBuilder()
        var quote: Char? = null
        var i = 0
        while (i < input.length) {
            val c = input[i]
            if (quote != null) {
                out.append(c)
                if (c == '\\' && i + 1 < input.length) {
                    out.append(input[++i])
                } else if (c == quote) {
                    quote = null
                }
                i++
                continue
            }
            when {
                c == '"' || c == '\'' -> {
                    quote = c
                    out.append(c)
                    i++
                }
                c == '\\' && i + 1 < input.length -> {
                    out.append(c)
                    out.append(input[i + 1])
                    i += 2
                }
                input.startsWith("||", i) || input.startsWith("&&", i) -> {
                    out.append(' ').append(input.substring(i, i + 2)).append(' ')
                    i += 2
                }
                // word operators OR / AND / NOT as standalone words
                (c == 'O' || c == 'A' || c == 'N') && isWordAt(input, i, "OR") -> {
                    out.append(" || ")
                    i += 2
                }
                (c == 'A') && isWordAt(input, i, "AND") -> {
                    out.append(" && ")
                    i += 3
                }
                (c == 'N') && isWordAt(input, i, "NOT") -> {
                    out.append(" -")
                    i += 3
                }
                // `- term` negation with a space
                c == '-' && (out.isEmpty() || out.last() in " \t(,") &&
                    i + 1 < input.length && input[i + 1] == ' ' -> {
                    out.append('-')
                    i += 2
                }
                // `field: value` and `field>= value`: drop spaces after : or comparator
                c == ':' && i + 1 < input.length && input[i + 1] == ' ' &&
                    out.isNotEmpty() && (out.last().isLetterOrDigit() || out.last() == '_') &&
                    // `female: -artist:` is an empty namespace plus a negated
                    // field, not a namespace whose value is "-artist:".
                    !Regex("-?[a-zA-Z_][a-zA-Z0-9_]*:").matches(
                        input.substring(i + 1).trimStart().substringBefore(' '),
                    ) -> {
                    out.append(':')
                    i++
                    while (i < input.length && input[i] == ' ') i++
                }
                (c == '>' || c == '<' || c == '=') -> {
                    out.append(c)
                    i++
                    if (i < input.length && input[i] == '=') {
                        out.append('=')
                        i++
                    }
                    var j = i
                    while (j < input.length && input[j] == ' ') j++
                    if (j > i && j < input.length && (input[j].isDigit() || input[j] == '"' || input[j] == '\'')) i = j
                }
                else -> {
                    out.append(c)
                    i++
                }
            }
        }
        return out.toString()
    }

    private fun isWordAt(input: String, i: Int, word: String): Boolean {
        // SY -->
        RustWave3.isWordAtSearch(input, i, word)?.let { return it }
        // SY <--
        if (!input.startsWith(word, i)) return false
        val before = if (i == 0) ' ' else input[i - 1]
        val after = input.getOrNull(i + word.length) ?: ' '
        return !before.isLetterOrDigit() && before != '_' && !after.isLetterOrDigit() && after != '_'
    }
}
