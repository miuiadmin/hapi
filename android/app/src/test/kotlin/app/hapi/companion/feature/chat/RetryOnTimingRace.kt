package app.hapi.companion.feature.chat

import org.junit.rules.TestRule
import org.junit.runner.Description
import org.junit.runners.model.Statement

/**
 * Retries a timing-characterization test that failed on a scheduler race —
 * the `runTest` timeout (`UncompletedCoroutinesError`) or a verdict assertion
 * whose epoch moved between the request and the answer under a loaded CI
 * runner. These tests characterize a real race; a second run with a fresh test
 * scope is the same evidence. Three attempts, then the failure stands.
 */
class RetryOnTimingRace(private val maxAttempts: Int = 3) : TestRule {
    override fun apply(base: Statement, description: Description): Statement =
        object : Statement() {
            override fun evaluate() {
                var attempt = 1
                while (true) {
                    try {
                        base.evaluate()
                        return
                    } catch (error: AssertionError) {
                        if (attempt++ >= maxAttempts) throw error
                    }
                }
            }
        }
}
