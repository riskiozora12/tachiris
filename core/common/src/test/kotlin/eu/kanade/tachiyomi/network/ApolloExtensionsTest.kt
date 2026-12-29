package eu.kanade.tachiyomi.network

import com.apollographql.apollo.api.ApolloResponse
import com.apollographql.apollo.api.Error
import com.apollographql.apollo.api.Operation
import com.apollographql.apollo.exception.ApolloException
import com.apollographql.apollo.exception.ApolloNetworkException
import io.kotest.matchers.shouldBe
import io.mockk.mockk
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.util.UUID

class ApolloExtensionsTest {

    private fun response(
        data: Operation.Data?,
        errors: List<Error>? = null,
        exception: ApolloException? = null,
    ): ApolloResponse<Operation.Data> {
        // ApolloResponse accessors cannot be stubbed reliably (inline
        // getters), so build a real response around a relaxed operation.
        val operation = mockk<Operation<Operation.Data>>(relaxed = true)
        return ApolloResponse.Builder(operation, UUID.randomUUID())
            .data(data)
            .errors(errors)
            .exception(exception)
            .build()
    }

    @Test
    fun `graphql error falls back to default by default`() {
        val result = response(
            data = null,
            errors = listOf(Error.Builder("boom").build()),
        ).dataOrElse(errorLog = "test", default = { "fallback" }) { "data" }

        result shouldBe "fallback"
    }

    @Test
    fun `graphql error throws when failOnError is set`() {
        // P12-401: a bind lookup must not read a GraphQL error as
        // "not in library", which would reset the existing entry.
        assertThrows<Exception> {
            response(
                data = null,
                errors = listOf(Error.Builder("boom").build()),
            ).dataOrElse(errorLog = "test", default = { "fallback" }, failOnError = true) { "data" }
        }
    }

    @Test
    fun `missing data without errors throws when failOnError is set`() {
        assertThrows<Exception> {
            response(data = null)
                .dataOrElse(errorLog = "test", default = { "fallback" }, failOnError = true) { "data" }
        }
    }

    @Test
    fun `data is transformed when failOnError is set`() {
        val result = response(data = mockk())
            .dataOrElse(errorLog = "test", default = { "fallback" }, failOnError = true) { "data" }

        result shouldBe "data"
    }

    @Test
    fun `non http exception throws when failOnError is set`() {
        assertThrows<ApolloNetworkException> {
            response(data = null, exception = ApolloNetworkException("broken", null))
                .dataOrElse(errorLog = "test", default = { "fallback" }, failOnError = true) { "data" }
        }
    }
}
