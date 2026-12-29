package mihon.domain.library.model.search

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.parallel.Execution
import org.junit.jupiter.api.parallel.ExecutionMode

/**
 * SY-specific file
 */
// SY -->
@Execution(ExecutionMode.CONCURRENT)
class LibrarySearchParserTest {

    @Test
    fun `id prefix is an id comparison`() {
        QueryNode.from("id:12") shouldBe ComparisonQueryNode(ComparisonField.ID, "12", Comparator.EQ, false)
    }

    @Test
    fun `unknown keys are namespaces`() {
        QueryNode.from("-female:\"big breasts\"") shouldBe NamespaceQueryNode("female", "big breasts", true)
    }

    @Test
    fun `known keys stay fields`() {
        QueryNode.from("artist:foo") shouldBe FieldQueryNode(MangaField.ARTIST, "foo", false)
    }

    @Test
    fun `a key without a value is a namespace`() {
        QueryNode.from("female: -artist:") shouldBe AndNode(
            listOf(
                NamespaceQueryNode("female", "", false),
                FieldQueryNode(MangaField.ARTIST, "", true),
            ),
        )
    }

    @Test
    fun `a trailing dollar is an exact tag`() {
        QueryNode.from("female:glasses$") shouldBe NamespaceQueryNode("female", "glasses", false, exact = true)
        QueryNode.from("artist:\"some name$\"") shouldBe FieldQueryNode(MangaField.ARTIST, "some name", false, exact = true)
        QueryNode.from("glasses$") shouldBe GeneralQueryNode("glasses", false)
    }

    @Test
    fun `quoted empty fields stay fields`() {
        QueryNode.from("artist:\"\"") shouldBe FieldQueryNode(MangaField.ARTIST, "", false)
    }

    // F8-01: pasted deep nesting must fail with a catchable exception,
    // never StackOverflowError.
    @Test
    fun `deeply nested parentheses are rejected instead of overflowing the stack`() {
        val query = "(".repeat(5_000) + "x" + ")".repeat(5_000)
        assertThrows<IllegalArgumentException> { QueryNode.from(query) }
    }

    @Test
    fun `negated deep nesting is rejected too`() {
        val query = "-(".repeat(1_000) + "x" + ")".repeat(1_000)
        assertThrows<IllegalArgumentException> { QueryNode.from(query) }
    }

    @Test
    fun `nesting at the limit still parses and one past it is rejected`() {
        val atLimit = "(".repeat(LibrarySearchParser.MAX_DEPTH) + "x" + ")".repeat(LibrarySearchParser.MAX_DEPTH)
        QueryNode.from(atLimit) shouldBe GeneralQueryNode("x", false)
        val pastLimit = "(".repeat(LibrarySearchParser.MAX_DEPTH + 1) + "x" +
            ")".repeat(LibrarySearchParser.MAX_DEPTH + 1)
        assertThrows<IllegalArgumentException> { QueryNode.from(pastLimit) }
    }

    @Test
    fun `over-long query is rejected`() {
        assertThrows<IllegalArgumentException> {
            QueryNode.from("x".repeat(LibrarySearchParser.MAX_QUERY_LENGTH + 1))
        }
    }

    @Test
    fun `ordinary nested query still parses`() {
        QueryNode.from("((a || b) && -c)") shouldBe AndNode(
            listOf(
                OrNode(listOf(GeneralQueryNode("a", false), GeneralQueryNode("b", false))),
                GeneralQueryNode("c", true),
            ),
        )
    }

    @Test
    fun `namespaces combine with other terms`() {
        QueryNode.from("parody:touhou || title") shouldBe OrNode(
            listOf(
                NamespaceQueryNode("parody", "touhou", false),
                GeneralQueryNode("title", false),
            ),
        )
    }

    @Test
    fun `empty or branch does not match everything`() {
        QueryNode.from("action ||") shouldBe GeneralQueryNode("action", false)
        QueryNode.from("|| action") shouldBe GeneralQueryNode("action", false)
        QueryNode.from("action || ()") shouldBe GeneralQueryNode("action", false)
    }

    @Test
    fun `stray closing paren keeps the rest`() {
        QueryNode.from(")action") shouldBe GeneralQueryNode("action", false)
        QueryNode.from("action) drama") shouldBe AndNode(
            listOf(GeneralQueryNode("action", false), GeneralQueryNode("drama", false)),
        )
    }

    @Test
    fun `operators work glued and spaced`() {
        QueryNode.from("foo||bar") shouldBe OrNode(
            listOf(GeneralQueryNode("foo", false), GeneralQueryNode("bar", false)),
        )
        QueryNode.from("action OR drama") shouldBe OrNode(
            listOf(GeneralQueryNode("action", false), GeneralQueryNode("drama", false)),
        )
        QueryNode.from("- action") shouldBe GeneralQueryNode("action", true)
        QueryNode.from("genre: action") shouldBe FieldQueryNode(MangaField.GENRE, "action", false)
        QueryNode.from("unread>= 5") shouldBe ComparisonQueryNode(ComparisonField.UNREAD, "5", Comparator.GTE, false)
    }

    @Test
    fun `known empty fields and exact id`() {
        QueryNode.from("title:") shouldBe FieldQueryNode(MangaField.TITLE, "", false)
        QueryNode.from("genre:action$") shouldBe FieldQueryNode(MangaField.GENRE, "action", false, exact = true)
        QueryNode.from("id:12$") shouldBe ComparisonQueryNode(ComparisonField.ID, "12", Comparator.EQ, false)
        QueryNode.from("a:foo$") shouldBe NamespaceQueryNode("artist", "foo", false, exact = true)
        QueryNode.from("status:ongoing") shouldBe FieldQueryNode(MangaField.STATUS, "ongoing", false)
    }

    @Test
    fun `invalid comparison never matches`() {
        QueryNode.from("unread>abc") shouldBe InvalidQueryNode
        QueryNode.from("-unread>abc") shouldBe InvalidQueryNode
        QueryNode.from("added>31-12-2024") shouldBe InvalidQueryNode
        QueryNode.from("fetch_interval>3") shouldBe
            ComparisonQueryNode(ComparisonField.FETCH_INTERVAL, "3", Comparator.GT, false)
    }

    @Test
    fun `escapes dedup and empty negation`() {
        QueryNode.from("\"a\\\"b\"") shouldBe GeneralQueryNode("a\"b", false)
        QueryNode.from("action action") shouldBe GeneralQueryNode("action", false)
        QueryNode.from("-\"\"") shouldBe EmptyQueryNode
    }
}
// SY <--
