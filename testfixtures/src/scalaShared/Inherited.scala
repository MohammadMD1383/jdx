package dev.jdx.scalafix

/** Generic traits seen through concrete, renamed and nested type arguments (issue #352). */
trait Container[F[_], A] {
  def all: F[A]
  def put(a: A, n: Int = 1): F[A] = all
  def convert[B](f: A => B): F[B]
  def pair[X](x: X, a: A): (A, X) = (a, x)
  def widen[B >: A](b: => B): B = b
  def tag: String = "container"
}

trait Keyed[K, V] extends Container[Option, (K, V)] {
  def lookup(key: K): V
  val origin: Option[K] = None
}

abstract class Ints extends Container[List, Int] {
  def own: Int = 1
}

/** `X` here must not be captured by `pair[X]`. */
abstract class Named[X] extends Keyed[String, List[X]]

abstract class Leaf extends Named[Double]

/** Two traits implement `tag`-like members; linearisation, not distance, picks the owner. */
trait Low { def pick(low: Int): Int = low }
trait High extends Low { override def pick(high: Int): Int = high + 1 }
trait Side extends Low
class Picked extends High with Side
