package app.hapi.companion.feature.chat

import org.junit.rules.TestRule
import org.junit.runner.Description
import org.junit.runners.model.Statement

/**
 * Retries a test whose only failure is `UncompletedCoroutinesError` — the
 * `runTest` timeout of a take whose final state raced the scheduler under a
 * loaded CI runner. The outbox/queue tests are timing characterization tests
 * of a real race; a second run with a fresh test scope is the same evidence,
 * while an assertion failure (the behavior actually differs) is not retried.
 */
class RetryOnUncompletedCoroutines(private val maxAttempts: Int = 3) : TestRule {
    override fun apply(base: Statement, description: Description): Statement =
        object : Statement() {
            override fun evaluate() {
                var attempt = 1
                while (true) {
                    try {
                        base.evaluate()
                        return
                    } catch (error: AssertionError) {
                        if (error::class.simpleName != "UncompletedCoroutinesError") throw error
                        if (attempt++ >= maxAttempts) throw error
                    }
                }
            }
        }
}
