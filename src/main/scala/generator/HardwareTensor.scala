package generator

import chisel3._
import memory._
import stream.TensorBeat

sealed trait HardwareTensor {
  def shape: Seq[Int]
  def bitWidth: Int
  def lanes: Int
}

case class StreamTensor(data: TensorBeat, shape: Seq[Int], bitWidth: Int, lanes: Int, valid: Bool, ready: Bool) extends HardwareTensor

case class MemoryTensor(read: TensorReadPort, shape: Seq[Int], bitWidth: Int, lanes: Int) extends HardwareTensor
