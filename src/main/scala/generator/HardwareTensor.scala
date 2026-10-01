package generator

import interfaces.{TensorReadPort, TensorStreamPort, TraversalStreamPort}

sealed trait HardwareTensor {
  def shape: Seq[Int]
  def bitWidth: Int
  def lanes: Int
}

case class StreamTensor(port: TensorStreamPort, shape: Seq[Int], bitWidth: Int, lanes: Int) extends HardwareTensor

/** Legacy descriptor; generated execution now uses TraversalTensor. */
case class MemoryTensor(read: TensorReadPort, shape: Seq[Int], bitWidth: Int, lanes: Int) extends HardwareTensor

case class TraversalTensor(port: TraversalStreamPort, shape: Seq[Int], bitWidth: Int, lanes: Int) extends HardwareTensor
