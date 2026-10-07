package config

import scala.util.DynamicVariable

/** Elaboration-only verification hardware; absent from normal generated designs.
 * Enable in the elaborating JVM with -Dnn2hl.verify=true, or scope a test's
 * elaboration with Verification.withEnabled(true) { ... }.
 * Keep this setting fixed for the entire top-level elaboration.
 */
object Verification {
  private val setting = new DynamicVariable[Boolean](sys.props.getOrElse("nn2hl.verify", "false").toBoolean)
  def enabled: Boolean = setting.value
  def withEnabled[T](enabled: Boolean)(body: => T): T = setting.withValue(enabled)(body)
  def apply(body: => Unit): Unit = if (enabled) body
}