package generator

import chisel3._
import memory._
import stream.TensorTransfer

sealed trait HardwareTensor {
  def shape: Seq[Int]
  def bitWidth: Int
  def lanes: Int
}

case class HardwareStreamTensor(data: TensorTransfer, shape: Seq[Int], bitWidth: Int, lanes: Int, valid: Bool, ready: Bool) extends HardwareTensor

case class HardwareMemoryTensor(read: TensorMemoryReadIO, shape: Seq[Int], bitWidth: Int, lanes: Int) extends HardwareTensor
