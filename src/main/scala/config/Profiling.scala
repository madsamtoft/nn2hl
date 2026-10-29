package config

import scala.util.DynamicVariable

/** Optional elaboration-time diagnostics, independent of verification assertions.
  * Enable with -Dnn2hl.profile=true for the entire top-level elaboration.
  */
object Profiling {
  private val setting = new DynamicVariable[Boolean](sys.props.getOrElse("nn2hl.profile", "false").toBoolean)
  def enabled: Boolean = setting.value
  def withEnabled[T](enabled: Boolean)(body: => T): T = setting.withValue(enabled)(body)
  def apply(body: => Unit): Unit = if (enabled) body
}
