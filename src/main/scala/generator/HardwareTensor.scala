package generator

import interfaces.{TensorReadPort, TensorStreamPort}

sealed trait HardwareTensor {
  def shape: Seq[Int]
  def bitWidth: Int
  def lanes: Int
}

case class StreamTensor(port: TensorStreamPort, shape: Seq[Int], bitWidth: Int, lanes: Int) extends HardwareTensor

case class MemoryTensor(read: TensorReadPort, shape: Seq[Int], bitWidth: Int, lanes: Int) extends HardwareTensor
