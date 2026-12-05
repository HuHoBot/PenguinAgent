package agent.ai

/** Small bounded arithmetic parser for the Agent calculator; never evaluates JVM/JavaScript code. */
object SafeArithmetic {
    fun evaluate(expression: String): Double = SafeArithmeticEngine.evaluate(expression)
}
