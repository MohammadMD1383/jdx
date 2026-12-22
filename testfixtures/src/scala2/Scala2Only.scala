package dev.jdx.scalafix

import scala.language.existentials
import scala.language.higherKinds

/** Shapes only Scala 2 writes: implicit classes, existentials, procedure syntax. */
object Scala2Only {
  implicit class RichShape(private val shape: Shape) extends AnyVal {
    def doubled: Shape = shape.scale(2.0)
  }
  implicit def intToCircle(n: Int): Circle = Circle(n.toDouble)
  def exists(x: List[T] forSome { type T <: Shape }): Int = x.size
  def compound(x: Shape with Serializable): Int = 1
}

class Holder[@specialized(Int) T](val held: T) {
  def get: T = held
}
